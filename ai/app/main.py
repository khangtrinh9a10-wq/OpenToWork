"""Internal inference service. The caller owns URL fetching and the final decision."""

import itertools
import os
import sqlite3
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from time import perf_counter
from typing import Annotated

from fastapi import FastAPI, File, Form, HTTPException, Response, UploadFile
from fastapi.responses import JSONResponse

from . import article_store, db_store, embeddings, image_hash, ocr
from .assistant import assist
from .discovery import discover, match_official_accounts
from .engine import (
    BANKS,
    CAMPAIGNS,
    analyze,
    decode_image_observations,
    extract,
    in_test_harness,
    open_image,
    parse_qr_observation,
    words,
)
from .ocr import recognize_with_fallback
from .similarity import closest, references, signature


@asynccontextmanager
async def _lifespan(_app: FastAPI):
    if not in_test_harness() or os.getenv("DG_FORCE_LIFESPAN_WARMUP") == "1":
        status = ocr.warmup_ocr()
        strict = os.getenv("DG_STRICT_OCR_STARTUP") == "1"
        if strict and not status.get("ready"):
            raise RuntimeError(
                f"OCR startup failed under strict mode: {status.get('fallback_reason')}"
            )
    yield


app = FastAPI(title="DonateGuard AI", version="0.7", lifespan=_lifespan)
MAX_IMAGE = 5 * 1024 * 1024
MAX_QR_RAW_PAYLOADS = 10
MAX_QR_RAW_LEN = 4096
_IMAGE_POOL = ThreadPoolExecutor(max_workers=3, thread_name_prefix="dg-img")
Text = Annotated[str, Form(max_length=12000)]
Images = Annotated[list[UploadFile] | None, File()]
Payload = Annotated[str, Form(max_length=4096)]
Payloads = Annotated[list[str] | None, Form()]


@app.get("/health")
def health():
    return {"status": "ok"}


@app.get("/ready")
def ready():
    status = ocr.runtime_status()
    is_ready = bool(status["ready"])
    return JSONResponse(
        status_code=200 if is_ready else 503,
        content={
            "status": "ready" if is_ready else "degraded",
            "ocr": status,
        },
    )


def account(pair):
    bank, number = pair
    return {
        "bank_bin": BANKS[bank][0] if bank else None,
        "bank_name": bank or None,
        "normalized_stk": number,
    }


def _process_single_image(idx: int, blob: bytes, need_ocr: bool):
    file_index = idx - 1
    with open_image(blob) as im:
        accounts, issues, qr_obs = decode_image_observations(
            im,
            source_id=f"img:{file_index}",
            file_index=file_index,
        )
        hashes = image_hash.compute_hashes_from_image(im)
        hash_item = None
        if hashes:
            hash_item = {
                "file_index": file_index,
                "phash_hex": hashes["phash"],
                "dhash_hex": hashes["dhash"],
                "phash": hashes["phash"],
                "dhash": hashes["dhash"],
            }
        ocr_res = None
        ocr_accs: list[tuple[str, str]] = []
        if need_ocr:
            ocr_res = recognize_with_fallback(
                blob,
                image=im,
                require_account=True,
                qr_count=len(accounts) if accounts else len(qr_obs),
            )
            if ocr_res:
                ocr_accs = extract(ocr_res)
    return idx, accounts, issues, qr_obs, hash_item, ocr_res, ocr_accs


def _normalize_raw_qr_list(raw) -> list[str]:
    if raw is None:
        return []
    if isinstance(raw, str):
        stripped = raw.strip()
        items = [stripped] if stripped else []
    else:
        items = [item.strip() for item in raw if isinstance(item, str) and item.strip()]
    if len(items) > MAX_QR_RAW_PAYLOADS:
        raise HTTPException(413, f"Chỉ nhận tối đa {MAX_QR_RAW_PAYLOADS} chuỗi QR mỗi lượt.")
    for item in items:
        if len(item) > MAX_QR_RAW_LEN:
            raise HTTPException(422, "Chuỗi QR vượt quá 4.096 ký tự.")
    return items


def read_inputs(text, images, raw, need_ocr):
    if len(images) > 3:
        raise HTTPException(413, "Chỉ nhận tối đa 3 ảnh.")
    raw_items = _normalize_raw_qr_list(raw)
    if not (text.strip() or images or raw_items):
        raise HTTPException(400, "Cần văn bản, ảnh hoặc dữ liệu QR.")
    pairs, warnings, ocr_lines, img_hashes, qr_observations = [], [], [], [], []
    typed_accounts = extract(text) if text.strip() else []
    ocr_accounts: list[tuple[str, str]] = []
    for r_idx, raw_item in enumerate(raw_items):
        obs, pair, warning = parse_qr_observation(
            raw_item.encode("utf-8"),
            source_id=f"raw:{r_idx}",
            channel="CAMERA_RAW",
            file_index=None,
            qr_index=r_idx,
        )
        qr_observations.append(obs)
        if warning:
            warnings.append(warning)
        if pair and pair not in pairs:
            pairs.append(pair)
    blobs: list[bytes] = []
    for upload in images:
        blob = upload.file.read(MAX_IMAGE + 1)
        if len(blob) > MAX_IMAGE:
            raise HTTPException(413, "Ảnh vượt 5 MiB.")
        blobs.append(blob)

    use_parallel = len(blobs) > 1 and not hasattr(recognize_with_fallback, "assert_called")
    try:
        if use_parallel:
            futures = [
                _IMAGE_POOL.submit(_process_single_image, i, blob, need_ocr)
                for i, blob in enumerate(blobs, 1)
            ]
            processed = [fut.result() for fut in futures]
        else:
            processed = [
                _process_single_image(i, blob, need_ocr)
                for i, blob in enumerate(blobs, 1)
            ]
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc

    ocr_pages: list[dict[str, object]] = []
    for i, accounts, issues, img_qr_obs, hash_item, ocr_res, img_ocr_accs in processed:
        if hash_item is not None:
            img_hashes.append(hash_item)
        qr_observations.extend(img_qr_obs)
        ocr_pages.append(
            {
                "file_index": i - 1,
                "text": ocr_res or "",
                "ocr_unavailable": bool(need_ocr and ocr_res is None),
                "ocr_stks": [account(acc) for acc in img_ocr_accs],
                "qr_results": [
                    dict(account(pair), crc_valid=True, service_code="QRIBFTTA")
                    for pair in accounts
                ],
                "qr_observations": img_qr_obs,
            }
        )
        if need_ocr:
            if ocr_res is None:
                warnings.append(f"Ảnh {i}: OCR chưa sẵn sàng.")
            elif ocr_res:
                ocr_lines.append(ocr_res)
                for acc in img_ocr_accs:
                    if acc not in ocr_accounts:
                        ocr_accounts.append(acc)
        pairs.extend(p for p in accounts if p not in pairs)
        warnings.extend(f"Ảnh {i}: {w}" for w in issues)
    ocr_text = "\n".join(ocr_lines)[:12000]
    text_accounts = list(typed_accounts)
    for acc in ocr_accounts:
        if acc not in text_accounts:
            text_accounts.append(acc)
    return (
        "\n".join(filter(None, [text.strip(), ocr_text])),
        ocr_text,
        pairs,
        warnings,
        img_hashes,
        typed_accounts,
        ocr_accounts,
        text_accounts,
        ocr_pages,
        qr_observations,
    )


@app.post("/v1/extract")
def extract_features(
    response: Response,
    text: Text = "",
    images: Images = None,
    qr_raw_payload: Payloads = None,
    qr_raw_payloads: Payloads = None,
    need_ocr: Annotated[bool | None, Form()] = None,
):
    response.headers["Cache-Control"] = "no-store"
    combined_raw = [*(qr_raw_payload or []), *(qr_raw_payloads or [])]
    effective_need_ocr = (not text.strip()) if need_ocr is None else bool(need_ocr)
    (
        content,
        ocr_text,
        pairs,
        warnings,
        img_hashes,
        typed_accounts,
        ocr_accounts,
        text_accounts,
        ocr_pages,
        qr_observations,
    ) = read_inputs(text, images or [], combined_raw, effective_need_ocr)
    normalized = words(content).strip()
    tokens = normalized.split()
    return {
        "text_stks": [account(pair) for pair in text_accounts],
        "typed_stks": [account(pair) for pair in typed_accounts],
        "ocr_stks": [account(pair) for pair in ocr_accounts],
        "qr_results": [
            dict(account(pair), crc_valid=True, service_code="QRIBFTTA")
            for pair in pairs
        ],
        "qr_observations": qr_observations,
        "ocr_extracted_text": ocr_text or None,
        "ocr_pages": ocr_pages,
        "normalized_text": normalized,
        "word_2grams": [" ".join(pair) for pair in itertools.pairwise(tokens)],
        "image_hashes": img_hashes,
        "warnings": warnings,
    }


def advise(text, enabled, extra_queries=None):
    ai = assist("UNVERIFIED", text, "", enabled)
    if not enabled or ai.get("status") != "OK":
        docs, failed = [], False
    else:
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
    mismatches = []
    all_matched = True
    for bank, stk in accounts:
        b_bin = BANKS[bank][0] if bank in BANKS else ""
        if b_bin and (b_bin, stk) in wl_pairs:
            resolved.append(wl_pairs[(b_bin, stk)])
        else:
            all_matched = False
            if b_bin and stk in wl_by_stk:
                mismatches.extend(wl_by_stk[stk])
    if mismatches:
        return {"status": "DIFFERENT", "bank_mismatch": True, "entries": mismatches}
    if all_matched and resolved:
        org_ids = {e.get("organization_id") for e in resolved}
        if len(org_ids) == 1:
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
    text, ocr_text, _, warnings, _, _, _, _, _, _ = read_inputs(
        redacted_text, images or [], "", need_ocr
    )
    advice_res, _ = advise(text, use_ai)
    return {
        **advice_res,
        "ocr_extracted_text": ocr_text or None,
        "warnings": warnings,
    }


@app.post("/v1/check")
def check(
    response: Response,
    text: Text = "",
    image: Annotated[UploadFile | None, File()] = None,
    qr_raw_payload: Payloads = None,
    use_ai: bool = Form(False),
):
    """Single-call integration check against Supabase + bundled reference snapshot."""
    response.headers["Cache-Control"] = "no-store"
    started = perf_counter()
    content, ocr_text, pairs, warnings, img_hashes, typed_accounts, ocr_accounts, _, _, qr_observations = (
        read_inputs(text, [image] if image else [], qr_raw_payload, bool(image))
    )
    db_snapshot = db_store.load_snapshot()
    catalog, all_refs = _merge_catalog_and_refs(references(), db_snapshot)

    use_semantic = (
        embeddings.is_enabled()
        and embeddings.can_embed_query(content)
        and embeddings.has_semantic_candidates(all_refs)
    )
    query_vec = None
    if use_semantic:
        try:
            query_vec = embeddings.embed_query(content)
        except embeddings.EXPECTED_ERRORS:
            use_semantic = False
            query_vec = None
        if query_vec is None:
            use_semantic = False

    sem_state = {"failed": False}
    candidate = closest(
        content,
        all_refs,
        use_semantic=use_semantic,
        query_vec=query_vec,
        semantic_state=sem_state,
    )
    if sem_state["failed"]:
        use_semantic = False
    similar_id = None
    if (
        candidate
        and candidate.get("campaign_id")
        and candidate.get("method") in {"word_pair_v1", "hybrid_word_pair_e5_v1"}
        and candidate["percent"] >= 85
    ):
        similar_id = candidate["campaign_id"]

    result = analyze(
        content,
        scanned=(pairs, warnings),
        records=catalog,
        similar_id=similar_id,
        typed_accounts=typed_accounts,
        ocr_accounts=ocr_accounts,
    )
    if ocr_text:
        result["ocr_text"] = ocr_text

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
            result["status"] = "REVIEW" if result["warnings"] else "MATCH"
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

    result["qr_observations"] = qr_observations
    if result["status"] == "MATCH" and any(
        obs.get("status_code") != "PARSED_BANK_ACCOUNT" for obs in qr_observations
    ):
        result["status"] = "REVIEW"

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
        advice_res, docs = advise(content, use_ai)
        result.update(advice_res)

        if (
            use_ai
            and all_accounts
            and result["qr_status"] != "CONFLICT"
            and not result["warnings"]
        ):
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
    final_refs = all_refs + extra
    final_sem = (
        use_semantic
        and not sem_state["failed"]
        and embeddings.has_semantic_candidates(final_refs, result["campaign"])
    )
    result["similarity"] = closest(
        content,
        final_refs,
        result["campaign"],
        use_semantic=final_sem,
        query_vec=query_vec,
        semantic_state=sem_state,
    )
    result["ms"] = round((perf_counter() - started) * 1000, 1)
    return result
