"""Compare real source text using word pairs + multilingual E5 embeddings. Never use the score as a payment verdict."""

import itertools
import json
import math
from hashlib import blake2b

from . import embeddings
from .engine import BANK_RE, ROOT, words

SEED = ROOT / "data/curated/fingerprints.json"


def signature(text):
    tokens = BANK_RE.sub(" ", words(text)).split()
    tokens = [w for w in tokens if not any(c.isdigit() for c in w)]
    return sorted(
        {
            blake2b((a + " " + b).encode(), digest_size=8).hexdigest()
            for a, b in itertools.pairwise(tokens)
        }
    )


def compare(a, b):
    # Hybrid lexical containment + binary cosine. Do not score short fragments.
    if min(len(a), len(b)) < 10:
        return None
    hits = len(set(a).intersection(b))
    return round(
        100 * hits * (0.7 / min(len(a), len(b)) + 0.3 / math.sqrt(len(a) * len(b))), 1
    )


def closest(
    text,
    records,
    campaign=None,
    *,
    use_semantic=None,
    query_vec=None,
    semantic_state=None,
):
    query = signature(text)
    best_lex = None
    for doc in records:
        if campaign and doc.get("campaign_id") != campaign["id"]:
            continue
        pct = compare(query, doc.get("signature") or [])
        if pct is None or (not campaign and pct < 40):
            continue
        if best_lex is None or pct > best_lex["percent"]:
            best_lex = {
                "percent": pct,
                "url": doc["url"],
                "title": doc["title"],
                "campaign_id": doc.get("campaign_id"),
                "method": "word_pair_v1",
                "checked": doc.get("checked"),
            }

    sem_enabled = embeddings.is_enabled() if use_semantic is None else use_semantic
    if not sem_enabled:
        return best_lex
    if query_vec is None and not embeddings.can_embed_query(text):
        return best_lex
    if not embeddings.has_semantic_candidates(records, campaign=campaign):
        return best_lex

    local_state = semantic_state if semantic_state is not None else {"failed": False}
    sem_scores = embeddings.semantic_scores(
        text, records, campaign=campaign, query_vec=query_vec, state=local_state
    )
    if local_state.get("failed"):
        return best_lex
    if not sem_scores:
        # Support legacy tests that monkeypatch embeddings.semantic_best directly.
        if embeddings.semantic_best is not getattr(embeddings, "_DEFAULT_SEMANTIC_BEST", None):
            sem_best = embeddings.semantic_best(
                text, records, campaign=campaign, query_vec=query_vec
            )
            if sem_best is not None:
                sem_scores = [sem_best]
        if not sem_scores:
            return best_lex

    if best_lex is not None:
        lex_pct = best_lex["percent"]
        same_doc_score = next(
            (
                pct
                for pct, doc in sem_scores
                if doc.get("url") == best_lex["url"]
                and doc.get("campaign_id") == best_lex.get("campaign_id")
            ),
            None,
        )
        if same_doc_score is not None:
            hybrid_pct = round(0.55 * lex_pct + 0.45 * same_doc_score, 1)
            return {
                **best_lex,
                "percent": hybrid_pct,
                "method": "hybrid_word_pair_e5_v1",
                "lexical_percent": lex_pct,
                "semantic_percent": same_doc_score,
            }
        return best_lex

    sem_pct, sem_doc = sem_scores[0]
    sem_threshold = 72.0 if campaign else 79.0
    if sem_pct >= sem_threshold:
        return {
            "percent": sem_pct,
            "url": sem_doc["url"],
            "title": sem_doc["title"],
            "campaign_id": sem_doc.get("campaign_id"),
            "method": "multilingual_e5_small_v1",
            "checked": sem_doc.get("checked"),
            "lexical_percent": None,
            "semantic_percent": sem_pct,
        }
    return None


def references():
    return json.loads(SEED.read_text(encoding="utf8"))
