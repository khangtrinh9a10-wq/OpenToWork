import json
import unittest
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from app.assistant import assist, redact
from app.main import app

client = TestClient(app)
post = "Chung tay giúp nhân dân Cuba sau bão Melissa.\nSTK 00000001 MB"
module = "app.assistant."


def answer(obj):
    return httpx.Response(
        200,
        request=httpx.Request("POST", "https://example.org"),
        json={
            "candidates": [
                {
                    "finishReason": "STOP",
                    "content": {"parts": [{"text": json.dumps(obj)}]},
                }
            ]
        },
    )


class Assistant(unittest.TestCase):
    def test_no_key(self):
        with (
            patch(module + "settings", return_value=("", "gemini-test")),
            patch(module + "ask") as ask,
        ):
            result = client.post(
                "/v1/check", data={"text": post, "use_ai": "true"}
            ).json()
            self.assertEqual(
                (result["status"], result["ai"]["status"]), ("UNVERIFIED", "NO_KEY")
            )
            ask.assert_not_called()

    def test_off_by_default(self):
        with patch(module + "ask") as ask:
            r = client.post("/v1/check", data={"text": post}).json()
            self.assertEqual(r["ai"]["status"], "OFF")
            self.assertTrue(r["ai"]["links"])
            ask.assert_not_called()

    def test_skip_known_and_conflict(self):
        with patch(module + "ask") as ask:
            for s in ["DIFFERENT", "MATCH", "CONFLICT", "REVIEW"]:
                self.assertEqual(assist(s, post, "", True)["status"], "SKIPPED")
            ask.assert_not_called()

    def test_mask(self):
        cleaned = redact(
            "Hỗ trợ hộ dân vùng lũ.\nSTK 123456789\nSĐT 098 777 5544\nabc@example.com https://site.vn/token"
        )
        self.assertNotRegex(cleaned, r"\d|token|example.com")

    @patch(module + "settings", return_value=("fake", "gemini-test"))
    def test_ai_cannot_upgrade(self, _):
        with (
            patch("app.main.discover", return_value=([], False)),
            patch(
                module + "httpx.post",
                return_value=answer({"articles": [0], "checks": ["DATES"]}),
            ) as request,
        ):
            result = client.post(
                "/v1/check", data={"text": post, "use_ai": "true"}
            ).json()
            self.assertEqual(result["status"], "UNVERIFIED")
            self.assertEqual(result["ai"]["status"], "OK")
            self.assertTrue(
                result["ai"]["links"][0]["url"].startswith("https://redcross.org.vn/")
            )
            self.assertNotIn("00000001", str(request.call_args.kwargs["json"]))

    @patch(module + "settings", return_value=("fake", "gemini-test"))
    def test_invalid_advice(self, _):
        for data in (
            {"articles": [35], "checks": []},
            {"articles": [], "checks": [], "status": "MATCH"},
            {"articles": [], "checks": ["TRANSFER_NOW"]},
        ):
            with patch(module + "httpx.post", return_value=answer(data)):
                self.assertEqual(
                    assist("UNVERIFIED", post, "", True)["status"], "UNAVAILABLE"
                )

    @patch(module + "settings", return_value=("fake", "gemini-test"))
    def test_timeout(self, _):
        with patch(module + "httpx.post", side_effect=httpx.ReadTimeout("timeout")):
            result = client.post(
                "/v1/check", data={"text": post, "use_ai": "true"}
            ).json()
            self.assertEqual(
                (result["status"], result["ai"]["status"]),
                ("UNVERIFIED", "UNAVAILABLE"),
            )

    @patch(module + "settings", return_value=("fake", "gemini-test"))
    def test_quota(self, _):
        with patch(
            module + "httpx.post",
            return_value=httpx.Response(
                429, request=httpx.Request("POST", "https://example.org")
            ),
        ):
            self.assertEqual(
                assist("UNVERIFIED", post, "", True)["status"], "UNAVAILABLE"
            )
