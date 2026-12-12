"""Internal inference service. The caller owns URL fetching and the final decision."""

import itertools
import sqlite3
from time import perf_counter
from typing import Annotated

from fastapi import FastAPI, File, Form, HTTPException, Response, UploadFile

from . import article_store
from .assistant import assist
from .discovery import discover
from .engine import BANKS, analyze, decode, extract, parse_qr, words
from .ocr import recognize
from .similarity import closest, references

app = FastAPI(title="DonateGuard AI", version="0.5")
MAX_IMAGE = 5 * 1024 * 1024
Text = Annotated[str, Form(max_length=12000)]
Images = Annotated[list[UploadFile] | None, File()]
Payload = Annotated[str, Form(max_length=4096)]


@app.get("/health")
def health():
    return {"status": "ok"}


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
    pairs, warnings, ocr = [], [], []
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
            accounts, issues = decode(blob)
            if need_ocr:
                result = recognize(blob)
                if result is None:
                    warnings.append(f"Ảnh {i}: OCR chưa sẵn sàng.")
                elif result:
                    ocr.append(result)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from exc
        pairs.extend(p for p in accounts if p not in pairs)
        warnings.extend(f"Ảnh {i}: {w}" for w in issues)
    ocr_text = "\n".join(ocr)[:12000]
    return "\n".join(filter(None, [text.strip(), ocr_text])), ocr_text, pairs, warnings


@app.post("/v1/extract")
def extract_features(
    response: Response,
    text: Text = "",
    images: Images = None,
    qr_raw_payload: Payload = "",
    need_ocr: bool = Form(False),
):
    response.headers["Cache-Control"] = "no-store"
    content, ocr, pairs, warnings = read_inputs(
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
        "warnings": warnings,
    }


def advise(text, enabled):
    ai = assist("UNVERIFIED", text, "", enabled)
    docs, failed = discover(text, ai)
    ai.pop("search_phrase", None)
    try:
        _, saved = article_store.sync(docs) if docs else ([], [])
    except (sqlite3.Error, OSError, ValueError):
        failed = True
        saved = []
    return {
        "ai_status": ai["status"],
        "ai": ai,
        "saved_articles": saved,
        "source_error": failed,
    }


@app.post("/v1/analyze-ai")
def analyze_ai(
    response: Response,
    redacted_text: Text = "",
    images: Images = None,
    need_ocr: bool = Form(False),
    use_ai: bool = Form(False),
):
    response.headers["Cache-Control"] = "no-store"
    text, ocr, _, warnings = read_inputs(redacted_text, images or [], "", need_ocr)
    return {
        **advise(text, use_ai),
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
    """Single-call integration check against the bundled reference snapshot."""
    response.headers["Cache-Control"] = "no-store"
    started = perf_counter()
    content, ocr, pairs, warnings = read_inputs(
        text, [image] if image else [], qr_raw_payload, not text.strip()
    )
    seed = references()
    candidate = closest(content, seed)
    similar_id = (
        candidate["campaign_id"] if candidate and candidate["percent"] >= 85 else None
    )
    result = analyze(content, scanned=(pairs, warnings), similar_id=similar_id)
    if ocr:
        result["ocr_text"] = ocr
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
        result.update(advise(content, use_ai))
    else:
        result.update(
            ai_status="SKIPPED",
            ai={"status": "SKIPPED", "links": [], "checks": []},
            saved_articles=[],
            source_error=False,
        )
    try:
        extra, _ = article_store.sync([])
    except (sqlite3.Error, OSError, ValueError):
        extra = []
        result["source_error"] = True
    result["similarity"] = closest(content, seed + extra, result["campaign"])
    result["ms"] = round((perf_counter() - started) * 1000, 1)
    return result
