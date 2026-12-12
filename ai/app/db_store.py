"""Read-mostly Supabase PostgreSQL store with guarded inserts for verified official discoveries."""

import hashlib
import json
import os
import time

import psycopg
from dotenv import dotenv_values

from .engine import BANKS, BY_BIN, ROOT, in_test_harness

ALLOWED_OFFICIAL_HOSTS = frozenset(
    {
        "redcross.org.vn",
        "quyhyvong.com",
        "mattran.org.vn",
        "m.mattran.org.vn",
        "baochinhphu.vn",
    }
)
CACHE_TTL_SECONDS = 60.0
_CACHE: dict[str, object] = {"ts": 0.0, "data": None}


def clear_cache() -> None:
    """Invalidate the in-memory snapshot cache."""
    _CACHE["ts"] = 0.0
    _CACHE["data"] = None


def get_database_url() -> str:
    """Return DATABASE_URL from env or root .env, staying offline in unit tests by default."""
    if "DATABASE_URL" in os.environ:
        return os.environ["DATABASE_URL"].strip()
    if in_test_harness():
        return ""
    merged = {}
    for env_path in (ROOT.parent / ".env", ROOT / ".env"):
        if env_path.exists():
            merged.update(dotenv_values(env_path, interpolate=False))
    return (merged.get("DATABASE_URL") or "").strip()


def _connect(url: str):
    return psycopg.connect(
        url,
        connect_timeout=3,
        options="-c statement_timeout=3000",
    )


def canonical_bank(bank_bin: str | None, bank_name: str | None) -> str:
    """Map DB bank labels (e.g. 'MB Bank') to canonical engine bank names via BIN."""
    if bank_bin and bank_bin in BY_BIN:
        return BY_BIN[bank_bin]
    return (bank_name or "").strip()


def load_snapshot(*, force: bool = False) -> dict | None:
    """Load active whitelists and verified campaigns read-only from Supabase."""
    url = get_database_url()
    if not url:
        return None
    now = time.monotonic()
    if (
        not force
        and _CACHE["data"] is not None
        and (now - float(_CACHE["ts"])) < CACHE_TTL_SECONDS
    ):
        return _CACHE["data"]  # type: ignore[return-value]

    try:
        with _connect(url) as conn, conn.cursor() as cur:
            cur.execute(
                """
                SELECT organization_id, organization_name, bank_bin, bank_name,
                       normalized_stk, account_holder, source_url, verified_at
                FROM public.official_whitelists
                WHERE is_active = true
                ORDER BY id;
                """
            )
            wl_rows = cur.fetchall()

            cur.execute(
                """
                SELECT id, campaign_code, title, normalized_content, source_name,
                       source_url, verified_accounts, image_phashes, image_dhashes,
                       verified_at, status
                FROM public.verified_campaigns
                WHERE status IN ('ACTIVE', 'CLOSED')
                ORDER BY id;
                """
            )
            camp_rows = cur.fetchall()
    except (psycopg.Error, OSError, ValueError):
        return None

    whitelist_pairs: dict[tuple[str, str], dict] = {}
    whitelist_by_stk: dict[str, list[dict]] = {}
    for org_id, org_name, bank_bin, bank_name, stk, holder, src, verified_at in wl_rows:
        canon = canonical_bank(bank_bin, bank_name)
        entry = {
            "organization_id": org_id,
            "organization_name": org_name,
            "bank_bin": str(bank_bin),
            "bank_name": canon or bank_name,
            "normalized_stk": str(stk),
            "account_holder": holder,
            "source_url": src,
            "verified_at": verified_at.date().isoformat() if verified_at else None,
        }
        whitelist_pairs[(str(bank_bin), str(stk))] = entry
        whitelist_by_stk.setdefault(str(stk), []).append(entry)

    campaigns: list[dict] = []
    for (
        db_id,
        code,
        title,
        norm_content,
        src_name,
        src_url,
        verified_accounts,
        phashes,
        dhashes,
        verified_at,
        status,
    ) in camp_rows:
        accounts = []
        account_bins = []
        for item in verified_accounts or []:
            b_bin = str(item.get("bank_bin") or "")
            b_name = canonical_bank(b_bin, item.get("bank_name"))
            stk = str(item.get("normalized_stk") or "")
            if b_name and stk:
                pair = [b_name, stk]
                if pair not in accounts:
                    accounts.append(pair)
                if b_bin:
                    account_bins.append((b_bin, stk))
        campaigns.append(
            {
                "id": code or f"db_{db_id}",
                "db_id": db_id,
                "campaign_code": code,
                "organization_id": code,
                "title": title,
                "org": src_name,
                "source": src_url,
                "published": None,
                "checked": verified_at.date().isoformat() if verified_at else None,
                "status": status,
                "anchors": [],
                "accounts": accounts,
                "account_bins": account_bins,
                "normalized_content": norm_content or "",
                "image_phashes": list(phashes or []),
                "image_dhashes": list(dhashes or []),
            }
        )

    snapshot = {
        "campaigns": campaigns,
        "whitelist_pairs": whitelist_pairs,
        "whitelist_by_stk": whitelist_by_stk,
    }
    _CACHE["ts"] = now
    _CACHE["data"] = snapshot
    return snapshot


def persist_official_discovery(doc: dict, matched_pairs: list[tuple[str, str]]) -> bool:
    """Persist a newly discovered allowlisted HTTPS official campaign + accounts into Supabase."""
    url = get_database_url()
    if not url:
        return False
    source_url = (doc.get("url") or "").strip()
    publisher = (doc.get("publisher") or "").strip().lower()
    if not source_url.startswith("https://") or publisher not in ALLOWED_OFFICIAL_HOSTS:
        return False

    verified_accounts = []
    for bank_name, stk in matched_pairs:
        bank_info = BANKS.get(bank_name)
        if not bank_info or not stk:
            continue
        bank_bin = bank_info[0]
        verified_accounts.append(
            {
                "bank_bin": bank_bin,
                "bank_name": bank_name,
                "account_holder": (doc.get("account_holder") or "").strip()[:120],
                "normalized_stk": str(stk),
            }
        )
    if not verified_accounts:
        return False

    code_hash = hashlib.sha256(source_url.encode("utf-8")).hexdigest()[:12].upper()
    campaign_code = f"AUTO_{code_hash}"
    title = (doc.get("title") or publisher)[:240]
    normalized_content = (doc.get("body_text") or title)[:12000]
    org_id = publisher.replace(".", "_").upper()

    try:
        with _connect(url) as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO public.verified_campaigns (
                        campaign_code, title, normalized_content, source_name,
                        source_url, verified_accounts, image_phashes, image_dhashes, status
                    )
                    VALUES (%s, %s, %s, %s, %s, %s::jsonb, '[]'::jsonb, '[]'::jsonb, 'ACTIVE')
                    ON CONFLICT (campaign_code) DO NOTHING;
                    """,
                    (
                        campaign_code,
                        title,
                        normalized_content,
                        publisher,
                        source_url,
                        json.dumps(verified_accounts, ensure_ascii=False),
                    ),
                )
                for acc in verified_accounts:
                    cur.execute(
                        """
                        INSERT INTO public.official_whitelists (
                            organization_id, organization_name, bank_bin, bank_name,
                            normalized_stk, account_holder, source_url, is_active
                        )
                        VALUES (%s, %s, %s, %s, %s, %s, %s, true)
                        ON CONFLICT (bank_bin, normalized_stk) DO NOTHING;
                        """,
                        (
                            org_id,
                            publisher,
                            acc["bank_bin"],
                            acc["bank_name"],
                            acc["normalized_stk"],
                            acc["account_holder"],
                            source_url,
                        ),
                    )
            conn.commit()
    except (psycopg.Error, OSError, ValueError):
        return False

    clear_cache()
    return True
