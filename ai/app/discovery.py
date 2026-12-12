"""Only published posts returned by an allowlisted official publisher. Never dereference a model-generated URL."""

import json
import os
import re
import ssl
from datetime import date
from urllib.parse import urljoin, urlsplit

import httpx
from bs4 import BeautifulSoup

from .engine import BANKS, extract, words
from .similarity import compare, signature

WP_HOSTS = ("redcross.org.vn", "quyhyvong.com")
PORTAL_HOSTS = ("mattran.org.vn", "m.mattran.org.vn", "baochinhphu.vn")
HOSTS = WP_HOSTS + PORTAL_HOSTS
_TRUTHY_FLAGS = frozenset({"1", "true", "yes", "on"})
_DIGITS_SEQUENCE_RE = re.compile(r"(?:\d[\s.\-]*){4,}")


def _is_offline() -> bool:
    for key in ("DG_OFFLINE", "HF_HUB_OFFLINE", "TRANSFORMERS_OFFLINE"):
        if os.getenv(key, "").strip().lower() in _TRUTHY_FLAGS:
            return True
    return False


def _contains_account_digits(value: str) -> bool:
    return bool(value and _DIGITS_SEQUENCE_RE.search(value))


def fetch_posts(host, params):
    if _is_offline():
        return []
    if host not in WP_HOSTS:
        raise ValueError("Publisher not supported")
    opts = dict(per_page=4, _fields="id,link,title,content,date,status,type", **params)
    with (
        httpx.Client(
            timeout=3, trust_env=False, verify=ssl.create_default_context()
        ) as client,
        client.stream(
            "GET", f"https://{host}/wp-json/wp/v2/posts", params=opts
        ) as reply,
    ):
        reply.raise_for_status()
        if "application/json" not in reply.headers.get("content-type", ""):
            raise ValueError("Expected publisher JSON")
        data = bytearray()
        for chunk in reply.iter_bytes():
            data.extend(chunk)
            if len(data) > 2_000_000:
                raise ValueError("Source too large")
        return json.loads(data)


def _fetch_html(url, expected_hosts):
    if _is_offline():
        return ""
    parts = urlsplit(url)
    if parts.scheme != "https" or parts.netloc not in expected_hosts:
        raise ValueError("URL outside official allowlist")
    with (
        httpx.Client(
            timeout=4,
            trust_env=False,
            follow_redirects=False,
            verify=ssl.create_default_context(),
        ) as client,
        client.stream("GET", url) as reply,
    ):
        reply.raise_for_status()
        if "text/html" not in reply.headers.get("content-type", ""):
            raise ValueError("Expected HTML page")
        data = bytearray()
        for chunk in reply.iter_bytes():
            data.extend(chunk)
            if len(data) > 2_000_000:
                raise ValueError("Page too large")
        return data.decode("utf-8", errors="ignore")


def search_portal_articles(host, query):
    """Best-effort allowlisted search on official national portals (mattran/baochinhphu)."""
    if _is_offline():
        return []
    if host not in PORTAL_HOSTS:
        return []
    if _contains_account_digits(query or ""):
        return []
    search_url = (
        f"https://{host}/tim-kiem.htm"
        if host == "baochinhphu.vn"
        else f"https://{host}/tim-kiem.html"
    )
    param_key = "keywords" if host == "baochinhphu.vn" else "keyword"
    full_search = str(httpx.URL(search_url, params={param_key: query}))
    html = _fetch_html(full_search, PORTAL_HOSTS)
    soup = BeautifulSoup(html, "html.parser")
    links = []
    for a in soup.select("a[href]"):
        href = urljoin(f"https://{host}/", a["href"])
        parts = urlsplit(href)
        if (
            parts.scheme == "https"
            and parts.netloc in PORTAL_HOSTS
            and re.search(r"\.(?:html?|htm)$", parts.path)
            and href not in links
        ):
            links.append(href)
        if len(links) >= 3:
            break

    docs = []
    for link in links:
        try:
            page_html = _fetch_html(link, PORTAL_HOSTS)
        except (httpx.HTTPError, OSError, ValueError):
            continue
        page = BeautifulSoup(page_html, "html.parser")
        for el in page.select("script,style,form,footer,aside,nav"):
            el.decompose()
        body_text = page.get_text(" ", strip=True)[:12000]
        keys = signature(body_text)
        title = (page.title.get_text(" ", strip=True) if page.title else "")[:220]
        if not title or len(keys) < 10:
            continue
        docs.append(
            {
                "url": link,
                "title": title,
                "published": date.today().isoformat(),
                "checked": date.today().isoformat(),
                "signature": keys,
                "publisher": urlsplit(link).netloc,
                "body_text": body_text,
                "extracted_accounts": extract(body_text),
            }
        )
    return docs


def document(host, post):
    if (
        post["type"] != "post"
        or post["status"] != "publish"
        or post["content"].get("protected")
    ):
        return None
    url = post["link"]
    if not re.fullmatch("https://" + re.escape(host) + r"/[a-z0-9_/-]+\.html", url):
        return None
    published = date.fromisoformat(post["date"][:10])
    content = BeautifulSoup(post["content"]["rendered"], "html.parser")
    for el in content.select("script,style,form,footer,aside"):
        el.decompose()
    body_text = content.get_text(" ", strip=True)[:12000]
    keys = signature(body_text)
    title = BeautifulSoup(post["title"]["rendered"], "html.parser").get_text(
        " ", strip=True
    )
    if not title or len(keys) < 10 or published > date.today():
        return None
    return {
        "url": url,
        "title": title[:220],
        "published": published.isoformat(),
        "checked": date.today().isoformat(),
        "signature": keys,
        "publisher": host,
        "body_text": body_text,
        "extracted_accounts": extract(body_text),
    }


def _to_canonical_bin_pairs(accounts):
    out = []
    for bank, number in accounts or []:
        if not number:
            continue
        b_bin = BANKS[bank][0] if bank in BANKS else ""
        if b_bin:
            out.append((b_bin, bank, str(number)))
    return out


def match_official_accounts(docs, user_accounts):
    """Deterministically verify if an official allowlisted document lists ALL user (bank_bin, stk) pairs."""
    if not docs or not user_accounts:
        return None, []
    user_pairs = _to_canonical_bin_pairs(user_accounts)
    if len(user_pairs) != len(user_accounts):
        return None, []
    needed = {(b_bin, stk) for b_bin, _, stk in user_pairs}
    for doc in docs:
        doc_accounts = doc.get("extracted_accounts")
        if doc_accounts is None and doc.get("body_text"):
            doc_accounts = extract(doc["body_text"])
        doc_pairs = _to_canonical_bin_pairs(doc_accounts)
        doc_set = {(b_bin, stk) for b_bin, _, stk in doc_pairs}
        if needed.issubset(doc_set):
            matched = [(bank, stk) for _, bank, stk in user_pairs]
            return doc, matched
    return None, []


def discover(text, ai, extra_queries=None):
    """Discover and verify posts only on official allowlisted publishers (never send raw STKs)."""
    if _is_offline():
        return [], False
    if ai.get("status") != "OK":
        return [], False
    requests = []
    for item in ai.get("links", [])[:2]:
        parts = urlsplit(item["url"])
        if parts.netloc in WP_HOSTS and re.fullmatch(r"/[a-z0-9-]+\.html", parts.path):
            requests.append((parts.netloc, {"slug": parts.path[1:-5]}, item["url"]))
    term = ai.get("search_phrase", "").strip()
    grounded_term = (
        term
        if (
            3 <= len(term) <= 64
            and len(term.split()) <= 7
            and all(c.isalpha() or c == " " for c in term)
            and not _contains_account_digits(term)
            and words(term) in words(text)
        )
        else ""
    )
    if grounded_term:
        requests.extend((host, {"search": grounded_term}, None) for host in WP_HOSTS)

    for q in extra_queries or []:
        clean_q = (q or "").strip()
        if (
            4 <= len(clean_q) <= 64
            and not _contains_account_digits(clean_q)
        ):
            requests.extend((host, {"search": clean_q}, clean_q) for host in WP_HOSTS)

    selected = {}
    failed = False
    query = signature(text)
    for host, params, expected in requests:
        try:
            for post in fetch_posts(host, params):
                doc = document(host, post)
                if not doc:
                    continue
                if expected and expected.startswith("https://"):
                    if doc["url"] != expected:
                        continue
                    selected[doc["url"]] = doc
                elif (compare(query, doc["signature"]) or 0) >= 45:
                    selected[doc["url"]] = doc
        except (
            httpx.HTTPError,
            OSError,
            ValueError,
            KeyError,
            TypeError,
            AttributeError,
        ):
            failed = True

    if not selected and grounded_term:
        for portal_host in ("baochinhphu.vn", "m.mattran.org.vn"):
            try:
                for doc in search_portal_articles(portal_host, grounded_term):
                    selected[doc["url"]] = doc
            except (httpx.HTTPError, OSError, ValueError):
                failed = True

    return list(selected.values()), failed
