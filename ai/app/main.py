"""Internal inference service. The caller owns URL fetching and the final decision."""

import itertools
import sqlite3
from contextlib import asynccontextmanager
from time import perf_counter
from typing import Annotated

from fastapi import FastAPI, File, Form, HTTPException, Response, UploadFile

from . import article_store, db_store, embeddings, image_hash, ocr
from .assistant import assist
from .discovery import discover, match_official_accounts
from .engine import (
    BANKS,
    CAMPAIGNS,
    analyze,
    decode_image,
    extract,
    in_test_harness,
    open_image,
    parse_qr,
    words,
)
from .ocr import recognize_with_fallback
from .similarity import closest, references, signature


@asynccontextmanager
async def _lifespan(_app: FastAPI):
    if not in_test_harness():
        ocr.warmup_ocr()
    yield


app = FastAPI(title="DonateGuard AI", version="0.7", lifespan=_lifespan)
MAX_IMAGE = 5 * 1024 * 1024
Text = Annotated[str, Form(max_length=12000)]
Images = Annotated[list[UploadFile] | None, File()]
Payload = Annotated[str, Form(max_length=4096)]


@app.get("/health")
def health():
    return {"status": "ok"}


@app.get("/ready")
def ready():
    status = ocr.runtime_status()
    return {
        "status": "ready" if status["ready"] else "degraded",
        "ocr": status,
    }


def account(pair):
    bank, number = pair
    return {
        "bank_bin": BANKS[bank][0] if bank else None,
        "bank_name": bank or None,
        "normalized_stk": number,
    }


def read_inputs(text, images, raw, need_ocr):
    if len(images) > 3:
        raise HTTPException(413, "Chỉ nhận tối đa 3 ảnh.")
    if not (text.strip() or images or raw.strip()):
        raise HTTPException(400, "Cần văn bản, ảnh hoặc dữ liệu QR.")
    pairs, warnings, ocr_lines, img_hashes = [], [], [], []
    if raw.strip():
        pair, warning = parse_qr(raw.strip().encode("utf-8"))
        if warning:
            warnings.append(warning)
        if pair:
            pairs.append(pair)
    for i, upload in enumerate(images, 1):
        blob = upload.file.read(MAX_IMAGE + 1)
        if len(blob) > MAX_IMAGE:
            raise HTTPException(413, "Ảnh vượt 5 MiB.")
        try:
            with open_image(blob) as im:
                accounts, issues = decode_image(im)
                hashes = image_hash.compute_hashes_from_image(im)
                if hashes:
                    img_hashes.append(
                        {
                            "file_index": i - 1,
                            "phash_hex": hashes["phash"],
                            "dhash_hex": hashes["dhash"],
                            "phash": hashes["phash"],
                            "dhash": hashes["dhash"],
                        }
                    )
                if need_ocr:
                    result = recognize_with_fallback(
                        blob, image=im, require_account=True
                    )
                    if result is None:
                        warnings.append(f"Ảnh {i}: OCR chưa sẵn sàng.")
                    elif result:
                        ocr_lines.append(result)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from exc
        pairs.extend(p for p in accounts if p not in pairs)
        warnings.extend(f"Ảnh {i}: {w}" for w in issues)
    ocr_text = "\n".join(ocr_lines)[:12000]
    return (
        "\n".join(filter(None, [text.strip(), ocr_text])),
        ocr_text,
        pairs,
        warnings,
        img_hashes,
    )


@app.post("/v1/extract")
def extract_features(
    response: Response,
    text: Text = "",
    images: Images = None,
    qr_raw_payload: Payload = "",
    need_ocr: bool = Form(False),
):
    response.headers["Cache-Control"] = "no-store"
    content, ocr, pairs, warnings, img_hashes = read_inputs(
        text, images or [], qr_raw_payload, need_ocr or not text.strip()
    )
    normalized = words(content).strip()
    tokens = normalized.split()
    return {
        "text_stks": [account(pair) for pair in extract(content)],
        "qr_results": [
            dict(account(pair), crc_valid=True, service_code="QRIBFTTA")
            for pair in pairs
        ],
        "ocr_extracted_text": ocr or None,
        "normalized_text": normalized,
        "word_2grams": [" ".join(pair) for pair in itertools.pairwise(tokens)],
        "image_hashes": img_hashes,
        "warnings": warnings,
    }


def advise(text, enabled, extra_queries=None):
    ai = assist("UNVERIFIED", text, "", enabled)
    docs, failed = (
        discover(text, ai, extra_queries=extra_queries)
        if extra_queries
        else discover(text, ai)
    )
    ai.pop("search_phrase", None)
    try:
        _, saved = article_store.sync(docs) if docs else ([], [])
    except (sqlite3.Error, OSError, ValueError):
        failed = True
        saved = []
    return (
        {
            "ai_status": ai["status"],
            "ai": ai,
            "saved_articles": saved,
            "source_error": failed,
        },
        docs,
    )


def _merge_catalog_and_refs(seed, db_snapshot):
    catalog = [dict(c) for c in CAMPAIGNS]
    refs = [dict(r) for r in seed]
    if not db_snapshot:
        return catalog, refs

    by_source = {c.get("source"): c for c in catalog if c.get("source")}
    for db_camp in db_snapshot["campaigns"]:
        existing = by_source.get(db_camp.get("source"))
        if existing:
            existing["image_phashes"] = db_camp.get("image_phashes") or []
            existing["image_dhashes"] = db_camp.get("image_dhashes") or []
            existing["normalized_content"] = db_camp.get("normalized_content") or ""
            existing["db_status"] = db_camp.get("status")
        else:
            catalog.append(db_camp)
            norm_body = (db_camp.get("normalized_content") or "").strip()
            if norm_body:
                refs.append(
                    {
                        "url": db_camp["source"],
                        "title": db_camp["title"],
                        "campaign_id": db_camp["id"],
                        "checked": db_camp.get("checked"),
                        "signature": signature(norm_body),
                        "normalized_content": norm_body,
                    }
                )

    content_by_id = {
        c["id"]: c.get("normalized_content") or c.get("title", "") for c in catalog
    }
    for ref in refs:
        if not ref.get("normalized_content"):
            cid = ref.get("campaign_id")
            if content_by_id.get(cid):
                ref["normalized_content"] = content_by_id[cid]
    return catalog, refs


def _check_official_whitelists(accounts, db_snapshot):
    if not db_snapshot or not accounts:
        return None
    wl_pairs = db_snapshot.get("whitelist_pairs") or {}
    wl_by_stk = db_snapshot.get("whitelist_by_stk") or {}
    resolved = []
    for bank, stk in accounts:
        b_bin = BANKS[bank][0] if bank in BANKS else ""
        if b_bin and (b_bin, stk) in wl_pairs:
            resolved.append(wl_pairs[(b_bin, stk)])
        elif stk in wl_by_stk:
            return {"status": "DIFFERENT", "bank_mismatch": True, "entries": wl_by_stk[stk]}
        else:
            return None
    if resolved and len(resolved) == len(accounts):
        return {"status": "MATCH", "bank_mismatch": False, "entries": resolved}
    return None


@app.post("/v1/analyze-ai")
def analyze_ai(
    response: Response,
    redacted_text: Text = "",
    images: Images = None,
    need_ocr: bool = Form(False),
    use_ai: bool = Form(False),
):
    response.headers["Cache-Control"] = "no-store"
    text, ocr, _, warnings, _ = read_inputs(redacted_text, images or [], "", need_ocr)
    advice_res, _ = advise(text, use_ai)
    return {
        **advice_res,
        "ocr_extracted_text": ocr or None,
        "warnings": warnings,
    }


@app.post("/v1/check")
def check(
    response: Response,
    text: Text = "",
    image: Annotated[UploadFile | None, File()] = None,
    qr_raw_payload: Payload = "",
    use_ai: bool = Form(False),
):
    """Single-call integration check against Supabase + bundled reference snapshot."""
    response.headers["Cache-Control"] = "no-store"
    started = perf_counter()
    content, ocr, pairs, warnings, img_hashes = read_inputs(
        text, [image] if image else [], qr_raw_payload, not text.strip()
    )
    db_snapshot = db_store.load_snapshot()
    catalog, all_refs = _merge_catalog_and_refs(references(), db_snapshot)

    query_vec = embeddings.embed_query(content) if embeddings.is_enabled() else None
    candidate = closest(content, all_refs, query_vec=query_vec)
    similar_id = None
    if candidate:
        threshold = 84 if candidate.get("method") == "multilingual_e5_small_v1" else 85
        if candidate["percent"] >= threshold:
            similar_id = candidate["campaign_id"]

    result = analyze(
        content,
        scanned=(pairs, warnings),
        records=catalog,
        similar_id=similar_id,
    )
    if ocr:
        result["ocr_text"] = ocr

    img_match = image_hash.match_campaign_images(img_hashes, catalog)
    result["image_match"] = img_match
    if img_match and not result["campaign"]:
        result["warnings"].append(
            f"Ảnh gần giống chiến dịch đã lưu ({img_match['campaign_title']}). Hãy kiểm tra đúng tài khoản."
        )

    all_accounts = result["text_accounts"] + result["qr_accounts"]
    if result["status"] == "UNVERIFIED" and all_accounts and db_snapshot:
        wl_check = _check_official_whitelists(all_accounts, db_snapshot)
        if wl_check and wl_check["status"] == "MATCH":
            first = wl_check["entries"][0]
            result["status"] = "MATCH"
            result["campaign"] = {
                "id": first["organization_id"],
                "organization_id": first["organization_id"],
                "title": first["organization_name"],
                "org": first["organization_name"],
                "source": first["source_url"],
                "accounts": [[e["bank_name"], e["normalized_stk"]] for e in wl_check["entries"]],
            }
        elif wl_check and wl_check["status"] == "DIFFERENT":
            result["status"] = "DIFFERENT"
            result["bank_mismatch"] = True
            result["warnings"].append(
                "Cùng số tài khoản nhưng khác mã ngân hàng (BIN) với danh sách chính thức. Tạm dừng chuyển tiền để xác minh."
            )

    result["qr_status"] = (
        "NOT_READ"
        if not pairs
        else "CONFLICT"
        if result["status"] == "CONFLICT"
        else "NO_CAMPAIGN"
        if not result["campaign"]
        else "NOT_LISTED"
        if any(list(p) not in result["campaign"]["accounts"] for p in pairs)
        else "LISTED"
    )

    if result["status"] == "UNVERIFIED":
        extra_queries = (
            [str(stk) for _, stk in all_accounts[:2]]
            if use_ai and all_accounts
            else None
        )
        advice_res, docs = advise(content, use_ai, extra_queries=extra_queries)
        result.update(advice_res)

        if use_ai and all_accounts and result["qr_status"] != "CONFLICT":
            matched_doc, matched_pairs = match_official_accounts(docs, all_accounts)
            if matched_doc and matched_pairs:
                persisted = db_store.persist_official_discovery(matched_doc, matched_pairs)
                result["status"] = "MATCH"
                result["campaign"] = {
                    "id": matched_doc["publisher"],
                    "organization_id": matched_doc["publisher"],
                    "title": matched_doc["title"],
                    "org": matched_doc["publisher"],
                    "source": matched_doc["url"],
                    "accounts": [[b, s] for b, s in matched_pairs],
                }
                if pairs:
                    result["qr_status"] = "LISTED"
                result["official_discovery"] = {
                    "verified": True,
                    "source_url": matched_doc["url"],
                    "source_title": matched_doc["title"],
                    "publisher": matched_doc["publisher"],
                    "matched_accounts": [[b, s] for b, s in matched_pairs],
                    "persisted_to_db": persisted,
                }
            else:
                result["official_discovery"] = {
                    "verified": False,
                    "persisted_to_db": False,
                }
        else:
            result["official_discovery"] = {
                "verified": False,
                "persisted_to_db": False,
            }
    else:
        result.update(
            ai_status="SKIPPED",
            ai={"status": "SKIPPED", "links": [], "checks": []},
            saved_articles=[],
            source_error=False,
            official_discovery=None,
        )

    try:
        extra, _ = article_store.sync([])
    except (sqlite3.Error, OSError, ValueError):
        extra = []
        result["source_error"] = True
    result["similarity"] = closest(
        content, all_refs + extra, result["campaign"], query_vec=query_vec
    )
    result["ms"] = round((perf_counter() - started) * 1000, 1)
    return result
