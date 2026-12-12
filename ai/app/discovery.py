"""Only published posts returned by a trusted publisher. Never dereference a model-generated URL."""

import json
import re
import ssl
from datetime import date
from urllib.parse import urlsplit

import httpx
from bs4 import BeautifulSoup

from .engine import words
from .similarity import compare, signature

HOSTS = ("redcross.org.vn", "quyhyvong.com")


def fetch_posts(host, params):
    if host not in HOSTS:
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
    keys = signature(content.get_text(" ", strip=True)[:12000])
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
    }


def discover(text, ai):
    """Constrain the search phrase to a short, literal fragment present in the redacted post."""
    if ai.get("status") != "OK":
        return [], False
    requests = []
    for item in ai.get("links", [])[:2]:
        parts = urlsplit(item["url"])
        if parts.netloc in HOSTS and re.fullmatch(r"/[a-z0-9-]+\.html", parts.path):
            requests.append((parts.netloc, {"slug": parts.path[1:-5]}, item["url"]))
    term = ai.get("search_phrase", "").strip()
    if (
        3 <= len(term) <= 64
        and len(term.split()) <= 7
        and all(c.isalpha() or c == " " for c in term)
        and words(term) in words(text)
    ):
        requests.extend((host, {"search": term}, None) for host in HOSTS)
    selected = {}
    failed = False
    query = signature(text)
    for host, params, expected in requests:
        try:
            for post in fetch_posts(host, params):
                doc = document(host, post)
                if not doc or (expected and doc["url"] != expected):
                    continue
                # A search may return unrelated news. Index only a close body match or the
                # explicit AI selection re-fetched from the official publisher by slug.
                if expected or (compare(query, doc["signature"]) or 0) >= 45:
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
    return list(selected.values()), failed
