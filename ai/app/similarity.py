"""Compare real source text using normalized word pairs. Never use the score as a payment verdict."""

import itertools
import json
import math
from hashlib import blake2b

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
    # Hybrid containment + binary cosine. Do not score short fragments.
    if min(len(a), len(b)) < 10:
        return None
    hits = len(set(a).intersection(b))
    return round(
        100 * hits * (0.7 / min(len(a), len(b)) + 0.3 / math.sqrt(len(a) * len(b))), 1
    )


def closest(text, records, campaign=None):
    query = signature(text)
    best = None
    for doc in records:
        if campaign and doc.get("campaign_id") != campaign["id"]:
            continue
        pct = compare(query, doc["signature"])
        if pct is None or (not campaign and pct < 40):
            continue
        if best is None or pct > best["percent"]:
            best = {
                "percent": pct,
                "url": doc["url"],
                "title": doc["title"],
                "campaign_id": doc.get("campaign_id"),
                "method": "word_pair_v1",
                "checked": doc["checked"],
            }
    return best


def references():
    return json.loads(SEED.read_text(encoding="utf8"))
