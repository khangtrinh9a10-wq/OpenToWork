"""Cache public article fingerprints locally, separately from verified payments."""

import json
import sqlite3
from contextlib import closing

from .engine import ROOT

LOCAL = ROOT / "data/articles.sqlite3"


def sync(documents):
    if not documents and not LOCAL.exists():
        return [], []
    saved = []
    with closing(sqlite3.connect(LOCAL, timeout=2)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS articles (
            url TEXT PRIMARY KEY, publisher TEXT NOT NULL, title TEXT NOT NULL,
            published TEXT NOT NULL, checked TEXT NOT NULL, signature TEXT NOT NULL)""")
        for doc in documents:
            fields = tuple(
                doc[k] for k in ("url", "publisher", "title", "published", "checked")
            )
            inserted = db.execute(
                """INSERT INTO articles
                (url,publisher,title,published,checked,signature) VALUES (?,?,?,?,?,?)
                ON CONFLICT(url) DO NOTHING""",
                (*fields, json.dumps(doc["signature"])),
            )
            if inserted.rowcount:
                saved.append(doc["url"])
        rows = db.execute("""SELECT url,title,checked,signature FROM articles
            ORDER BY checked DESC, url LIMIT 1000""").fetchall()
    return [
        {"url": u, "title": t, "checked": d, "signature": json.loads(s)}
        for u, t, d, s in rows
    ], saved
