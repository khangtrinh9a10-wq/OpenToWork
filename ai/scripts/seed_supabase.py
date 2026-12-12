"""Idempotent seeder syncing curated official Vietnamese charity data into Supabase per CONTRACT.md."""

import json
import os
import sys
from pathlib import Path

import psycopg
from dotenv import dotenv_values

AI_DIR = Path(__file__).resolve().parents[1]
if str(AI_DIR) not in sys.path:
    sys.path.insert(0, str(AI_DIR))

from app.engine import BANKS, fold

CAMPAIGN_CODE_MAP = {
    "yagi": ("CAMP_2026_001", "ACTIVE"),
    "cuba": ("CAMP_2026_002", "CLOSED"),
    "nha": ("CAMP_2026_003", "ACTIVE"),
    "hope": ("CAMP_2026_004", "ACTIVE"),
    "quake": ("CAMP_2026_005", "CLOSED"),
    "vietnam_quake": ("CAMP_2026_006", "CLOSED"),
    "vaccine": ("CAMP_2026_007", "CLOSED"),
    "saigon": ("CAMP_2026_008", "ACTIVE"),
    "unicef": ("CAMP_2026_009", "ACTIVE"),
    "bualoi": ("CAMP_2026_010", "ACTIVE"),
    "poor": ("CAMP_2026_011", "ACTIVE"),
    "nfvc": ("CAMP_2026_012", "ACTIVE"),
    "tamlongviet": ("CAMP_2026_013", "ACTIVE"),
    "mttq_hcm": ("CAMP_2026_014", "ACTIVE"),
}


def resolve_database_url() -> str:
    if os.getenv("DATABASE_URL"):
        return os.environ["DATABASE_URL"].strip()
    merged = {}
    for env_path in (AI_DIR.parent / ".env", AI_DIR / ".env"):
        if env_path.exists():
            merged.update(dotenv_values(env_path, interpolate=False))
    return (merged.get("DATABASE_URL") or "").strip()


def build_seed_rows(curated: list[dict]) -> tuple[list[dict], list[dict]]:
    """Build contract-compliant rows for verified_campaigns and official_whitelists."""
    campaigns_out: list[dict] = []
    whitelists_out: list[dict] = []
    seen_pairs: set[tuple[str, str]] = set()

    for idx, item in enumerate(curated, 1):
        cid = item["id"]
        code, status = CAMPAIGN_CODE_MAP.get(cid, (f"CAMP_2026_{idx:03d}", "ACTIVE"))
        org_id = str(item.get("organization_id") or cid).upper()[:64]
        org_name = str(item.get("org") or item["title"])[:255]
        holder = fold(org_name).upper()[:255]
        source_url = str(item["source"])

        verified_accounts = []
        for bank_name, raw_stk in item.get("accounts") or []:
            bank_info = BANKS.get(bank_name)
            if not bank_info:
                continue
            bank_bin = bank_info[0]
            stk = str(raw_stk)
            verified_accounts.append(
                {
                    "bank_bin": bank_bin,
                    "bank_name": bank_name,
                    "normalized_stk": stk,
                    "account_holder": holder,
                }
            )
            if (bank_bin, stk) not in seen_pairs:
                seen_pairs.add((bank_bin, stk))
                whitelists_out.append(
                    {
                        "organization_id": org_id,
                        "organization_name": org_name,
                        "bank_bin": bank_bin,
                        "bank_name": bank_name,
                        "normalized_stk": stk,
                        "account_holder": holder,
                        "source_url": source_url,
                    }
                )

        anchor_terms = " ".join(
            term for group in item.get("anchors") or [] for term in group
        )
        raw_content = f"{item['title']} {org_name} {anchor_terms} {item.get('note', '')}"
        norm_content = " ".join(fold(raw_content).split())
        campaigns_out.append(
            {
                "campaign_code": code,
                "title": str(item["title"])[:500],
                "normalized_content": norm_content,
                "source_name": org_name[:150],
                "source_url": source_url,
                "verified_accounts": verified_accounts,
                "status": status,
            }
        )

    return campaigns_out, whitelists_out


def main() -> None:
    url = resolve_database_url()
    if not url:
        raise SystemExit("DATABASE_URL is not configured in .env or environment.")

    curated_path = AI_DIR / "data" / "curated" / "campaigns.json"
    curated = json.loads(curated_path.read_text(encoding="utf-8"))
    campaigns_out, whitelists_out = build_seed_rows(curated)

    with psycopg.connect(url, connect_timeout=8) as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT count(*) FROM public.verified_campaigns;")
            before_camps = cur.fetchone()[0]
            cur.execute("SELECT count(*) FROM public.official_whitelists;")
            before_wl = cur.fetchone()[0]

            for row in whitelists_out:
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
                        row["organization_id"],
                        row["organization_name"],
                        row["bank_bin"],
                        row["bank_name"],
                        row["normalized_stk"],
                        row["account_holder"],
                        row["source_url"],
                    ),
                )

            for camp in campaigns_out:
                cur.execute(
                    """
                    INSERT INTO public.verified_campaigns (
                        campaign_code, title, normalized_content, source_name,
                        source_url, verified_accounts, image_phashes, image_dhashes, status
                    )
                    VALUES (%s, %s, %s, %s, %s, %s::jsonb, '[]'::jsonb, '[]'::jsonb, %s)
                    ON CONFLICT (campaign_code) DO NOTHING;
                    """,
                    (
                        camp["campaign_code"],
                        camp["title"],
                        camp["normalized_content"],
                        camp["source_name"],
                        camp["source_url"],
                        json.dumps(camp["verified_accounts"], ensure_ascii=False),
                        camp["status"],
                    ),
                )

            cur.execute("SELECT count(*) FROM public.verified_campaigns;")
            after_camps = cur.fetchone()[0]
            cur.execute("SELECT count(*) FROM public.official_whitelists;")
            after_wl = cur.fetchone()[0]
        conn.commit()

    print(
        f"Supabase seeded cleanly: verified_campaigns {before_camps} -> {after_camps}, "
        f"official_whitelists {before_wl} -> {after_wl}"
    )


if __name__ == "__main__":
    main()
