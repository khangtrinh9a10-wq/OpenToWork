import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
from qr_fixture import sample

from app.main import app

client = TestClient(app)


class WorkerAPI(unittest.TestCase):
    def test_health(self):
        self.assertEqual(client.get("/health").json(), {"status": "ok"})

    def test_multipart_extract(self):
        response = client.post(
            "/v1/extract",
            data={"text": "STK: 0011.00.1932418 VCB"},
            files=[("images", ("qr.png", sample(), "image/png"))] * 2,
        )
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.headers["cache-control"], "no-store")
        data = response.json()
        self.assertEqual(
            data["text_stks"],
            [
                {
                    "bank_bin": "970436",
                    "bank_name": "Vietcombank",
                    "normalized_stk": "0011001932418",
                }
            ],
        )
        self.assertEqual(len(data["qr_results"]), 1)
        self.assertEqual(data["qr_results"][0]["bank_bin"], "970422")
        self.assertTrue(data["qr_results"][0]["crc_valid"])

    def test_bad_crc_cannot_supply_account(self):
        response = client.post("/v1/extract", data={"qr_raw_payload": "0002016304ABCD"})
        self.assertEqual(response.json()["qr_results"], [])
        self.assertIn("CRC", response.json()["warnings"][0])

    def test_unsupported_image(self):
        self.assertEqual(
            client.post("/v1/extract", files={"images": ("x.png", b"!")}).status_code,
            400,
        )

    def test_file_count_limit(self):
        self.assertEqual(
            client.post(
                "/v1/extract", files=[("images", ("test.png", b"x"))] * 4
            ).status_code,
            413,
        )

    def test_analysis_without_key(self):
        with (
            patch("app.assistant.settings", return_value=("", "gemini-test")),
            patch("app.assistant.ask") as request,
        ):
            response = client.post(
                "/v1/analyze-ai",
                data={
                    "use_ai": "true",
                    "redacted_text": "Chương trình cứu trợ đồng bào miền Trung",
                },
            )
        self.assertEqual(response.json()["ai_status"], "NO_KEY")
        request.assert_not_called()

    def test_empty_request(self):
        for path in ("/v1/check", "/v1/extract", "/v1/analyze-ai"):
            self.assertEqual(client.post(path).status_code, 400)
