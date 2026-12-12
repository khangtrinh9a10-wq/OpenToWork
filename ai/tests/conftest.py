"""Ensure pytest resolves ai/app and ai/tests regardless of current working directory."""

import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
AI_DIR = TESTS_DIR.parent

for path in (AI_DIR, TESTS_DIR):
    text = str(path)
    if text not in sys.path:
        sys.path.insert(0, text)
