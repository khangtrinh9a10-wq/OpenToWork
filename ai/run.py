"""Cross-platform launcher for DonateGuard AI Worker (run from repo root or ai/)."""

import os
import sys
from pathlib import Path

import uvicorn

AI_DIR = Path(__file__).resolve().parent
if str(AI_DIR) not in sys.path:
    sys.path.insert(0, str(AI_DIR))


def main() -> None:
    host = os.getenv("AI_HOST", "127.0.0.1")
    port = int(os.getenv("AI_PORT", "8000"))
    uvicorn.run("app.main:app", host=host, port=port, access_log=False)


if __name__ == "__main__":
    main()
