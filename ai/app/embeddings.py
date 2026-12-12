"""Semantic text similarity using intfloat/multilingual-e5-small."""

import hashlib
import os
import re
from pathlib import Path

import httpx
import numpy as np

from .engine import BANK_RE, fold, in_test_harness

MODEL_NAME = "intfloat/multilingual-e5-small"
_SNAPSHOT_REV = "614241f622f53c4eeff9890bdc4f31cfecc418b3"
_MIRROR_FILES = {
    "1_Pooling/config.json": "987f7a67a38fa564c849bb5d277c52ab9088a84368fc0be31a354125aebb12a0",
    "config.json": "69137736cab8b8903a07fe8afaafdda25aac55415a12a55d1bffa9f581abf959",
    "modules.json": "c6e29747481e8b5dd2b58401966aeac910de39092f90cda9a704b1545f902b04",
    "sentence_bert_config.json": "948201d8329907aae938fa62f9ceeed53f5694dacc2b87b9f3b78b37ee986529",
    "sentencepiece.bpe.model": "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865",
    "special_tokens_map.json": "d05497f1da52c5e09554c0cd874037a083e1dc1b9cfd48034d1c717f1afc07a7",
    "tokenizer.json": "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
    "tokenizer_config.json": "a1d6bc8734a6f635dc158508bef000f8e2e5a759c7d92f984b2c86e5ff53425b",
    "model.safetensors": "1a55775f53449dac10a2bcbc312469fac40b96d53198c407081a831f81c98477",
}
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


def _hf_snapshot_dir() -> Path:
    hub_home = Path(os.getenv("HF_HOME", Path.home() / ".cache" / "huggingface"))
    return hub_home / "hub" / "models--intfloat--multilingual-e5-small" / "snapshots" / _SNAPSHOT_REV


def download_from_mirror() -> Path:
    """Download SHA-256 verified E5 files into local HF cache when huggingface.co rate-limits."""
    snap = _hf_snapshot_dir()
    snap.mkdir(parents=True, exist_ok=True)
    refs_main = snap.parent.parent / "refs" / "main"
    refs_main.parent.mkdir(parents=True, exist_ok=True)
    refs_main.write_text(_SNAPSHOT_REV, encoding="ascii")

    with httpx.Client(follow_redirects=True, timeout=120.0) as client:
        for rel, expected_sha in _MIRROR_FILES.items():
            dest = snap / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            if dest.exists() and hashlib.sha256(dest.read_bytes()).hexdigest() == expected_sha:
                continue
            url = f"https://www.modelscope.cn/models/AI-ModelScope/multilingual-e5-small/resolve/master/{rel}"
            h = hashlib.sha256()
            tmp = dest.with_suffix(dest.suffix + ".tmp")
            with client.stream("GET", url) as resp:
                resp.raise_for_status()
                with tmp.open("wb") as f:
                    for chunk in resp.iter_bytes(1024 * 1024):
                        f.write(chunk)
                        h.update(chunk)
            if h.hexdigest() != expected_sha:
                tmp.unlink(missing_ok=True)
                raise ValueError(f"Checksum mismatch for {rel}")
            tmp.replace(dest)
    return snap


def _target_device() -> str:
    """Default E5 embeddings to CPU; allow independent DG_EMBEDDING_DEVICE override."""
    raw = os.getenv("DG_EMBEDDING_DEVICE", "cpu").strip().lower() or "cpu"
    if raw == "cpu":
        return "cpu"
    try:
        import torch

        if raw == "cuda":
            if not torch.cuda.is_available():
                raise RuntimeError("DG_EMBEDDING_DEVICE=cuda but torch CUDA is unavailable")
            return "cuda"
        if raw == "auto":
            return "cuda" if torch.cuda.is_available() else "cpu"
    except ImportError:
        if raw == "cuda":
            raise
    return "cpu"


def get_model():
    """Lazy-load SentenceTransformer singleton (local cache -> HF Hub -> SHA-256 mirror)."""
    global _MODEL
    if _MODEL is None:
        from sentence_transformers import SentenceTransformer

        device = _target_device()
        try:
            _MODEL = SentenceTransformer(MODEL_NAME, device=device, local_files_only=True)
        except OSError:
            try:
                _MODEL = SentenceTransformer(MODEL_NAME, device=device)
            except (OSError, httpx.HTTPError):
                snap = download_from_mirror()
                _MODEL = SentenceTransformer(str(snap), device=device, local_files_only=True)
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
    *,
    query_vec: np.ndarray | None = None,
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
        q_vec = query_vec if query_vec is not None else embed_query(query_text)
        if q_vec is None:
            return None
        p_mat = embed_passages(passages)
    except (RuntimeError, OSError, ValueError):
        return None

    sims = np.asarray(p_mat @ q_vec, dtype=np.float32)
    best_idx = int(np.argmax(sims))
    pct = round(max(0.0, min(100.0, float(sims[best_idx]) * 100.0)), 1)
    return pct, candidates[best_idx]


if __name__ == "__main__":
    model = get_model()
    print(f"Loaded {MODEL_NAME} on {model.device}")
