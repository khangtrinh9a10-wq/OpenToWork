"""Semantic text similarity using intfloat/multilingual-e5-small."""

import hashlib
import os
import re

import numpy as np

from .engine import BANK_RE, fold, in_test_harness

MODEL_NAME = "intfloat/multilingual-e5-small"
_MODEL = None
_PASSAGE_CACHE: dict[str, np.ndarray] = {}


def is_enabled() -> bool:
    """Enable embeddings in runtime by default, while keeping unit tests fast & offline."""
    if os.getenv("DG_DISABLE_EMBEDDINGS") == "1":
        return False
    return not (in_test_harness() and os.getenv("DG_ENABLE_EMBEDDINGS_IN_TESTS") != "1")


def clean_for_embedding(text: str) -> str:
    """Keep Vietnamese diacritics for E5 while removing URLs, bank names, and digit tokens."""
    cleaned = re.sub(r"(?i)(?:https?://|www\.)\S+|\S+@\S+", " ", text or "")
    tokens = []
    for raw in re.findall(r"\w+", cleaned.lower()):
        if any(ch.isdigit() for ch in raw):
            continue
        if BANK_RE.fullmatch(fold(raw)):
            continue
        tokens.append(raw)
    return " ".join(tokens)[:1800]


def get_model():
    """Lazy-load SentenceTransformer singleton (prefers local HF cache to avoid hub 429s)."""
    global _MODEL
    if _MODEL is None:
        from sentence_transformers import SentenceTransformer

        try:
            _MODEL = SentenceTransformer(MODEL_NAME, local_files_only=True)
        except OSError:
            _MODEL = SentenceTransformer(MODEL_NAME)
    return _MODEL


def embed_query(text: str) -> np.ndarray | None:
    cleaned = clean_for_embedding(text)
    if len(cleaned.split()) < 4:
        return None
    model = get_model()
    vec = model.encode(
        f"query: {cleaned}",
        normalize_embeddings=True,
        show_progress_bar=False,
    )
    return np.asarray(vec, dtype=np.float32)


def embed_passages(texts: list[str]) -> np.ndarray:
    """Encode passage texts with in-memory content-hash caching."""
    model = get_model()
    missing_idx: list[int] = []
    missing_inputs: list[str] = []
    keys: list[str] = []
    for i, raw in enumerate(texts):
        cleaned = clean_for_embedding(raw)
        key = hashlib.blake2b(cleaned.encode("utf-8"), digest_size=12).hexdigest()
        keys.append(key)
        if key not in _PASSAGE_CACHE:
            missing_idx.append(i)
            missing_inputs.append(f"passage: {cleaned}")

    if missing_inputs:
        vecs = model.encode(
            missing_inputs,
            normalize_embeddings=True,
            show_progress_bar=False,
        )
        for pos, vec in zip(missing_idx, vecs, strict=True):
            _PASSAGE_CACHE[keys[pos]] = np.asarray(vec, dtype=np.float32)

    return np.stack([_PASSAGE_CACHE[k] for k in keys])


def semantic_best(
    query_text: str,
    records: list[dict],
    campaign: dict | None = None,
) -> tuple[float, dict] | None:
    """Return (score_percent_0_100, doc) for the semantically closest reference document."""
    if not is_enabled():
        return None
    candidates = []
    passages = []
    for doc in records:
        if campaign and doc.get("campaign_id") != campaign.get("id"):
            continue
        body = (doc.get("normalized_content") or doc.get("title") or "").strip()
        if len(clean_for_embedding(body).split()) < 4:
            continue
        candidates.append(doc)
        passages.append(body)
    if not candidates:
        return None

    try:
        q_vec = embed_query(query_text)
        if q_vec is None:
            return None
        p_mat = embed_passages(passages)
    except (RuntimeError, OSError, ValueError):
        return None

    sims = np.asarray(p_mat @ q_vec, dtype=np.float32)
    best_idx = int(np.argmax(sims))
    pct = round(max(0.0, min(100.0, float(sims[best_idx]) * 100.0)), 1)
    return pct, candidates[best_idx]
