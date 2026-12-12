import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from app import article_store
from app.discovery import discover, document
from app.engine import analyze
from app.main import app
from app.similarity import compare, signature

client = TestClient(app)
hope = """Ngân hàng TpBank
Số tài khoản: 73007300602
Nội dung: Ten cua ban - Anh sang hoc duong
Chủ tài khoản: Quỹ Hy Vọng
Chi nhánh: Hoàn Kiếm"""
story = "Một chương trình hỗ trợ người dân vùng lũ dựng lại những lớp học tại các điểm trường bị sạt lở"
post = {
    "type": "post",
    "status": "publish",
    "link": "https://redcross.org.vn/chuong-trinh.html",
    "date": "2026-01-20T12:00:00",
    "title": {"rendered": "Bản tin hỗ trợ"},
    "content": {"rendered": story},
}
ai = {"status": "OK", "links": [{"url": post["link"]}], "checks": []}


class Workflows(unittest.TestCase):
    def test_text(self):
        r = client.post("/v1/check", data={"text": hope}).json()
        self.assertEqual(r["status"], "MATCH")
        self.assertEqual(r["text_accounts"], [["TPBank", "73007300602"]])
        self.assertGreater(r["similarity"]["percent"], 0)

    def test_interleaved_logos(self):
        s = hope.replace("TpBank", "TpBank\nUSD") + "\nTechcombank\nSacombank"
        self.assertEqual(analyze(s)["text_accounts"], [("TPBank", "73007300602")])

    def test_different_listed_bank(self):
        r = analyze(hope, scanned=([("Vietcombank", "0011007300602")], []))
        self.assertEqual(r["status"], "MATCH")

    def test_wrong_bin(self):
        r = analyze(hope.replace("TpBank", "MB"))
        self.assertEqual(r["status"], "DIFFERENT")
        self.assertTrue(r["bank_mismatch"])

    def test_similarity_ignores_bank_and_digits(self):
        self.assertEqual(
            compare(
                signature(hope),
                signature(
                    hope.replace("TpBank", "BIDV").replace("73007300602", "0000")
                ),
            ),
            100,
        )
        self.assertIsNone(compare(signature("TPBank"), signature(story)))

    def test_no_foreign_sources(self):
        for p in [
            dict(post, link="https://example.org/notice.html"),
            dict(post, status="draft"),
            dict(post, content={"protected": True}),
        ]:
            self.assertIsNone(document("redcross.org.vn", p))

    def test_auto_save_and_reuse(self):
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, DATABASE_URL=""),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
        ):
            with (
                patch("app.main.assist", return_value=dict(ai)),
                patch("app.discovery.fetch_posts", return_value=[post]),
            ):
                r = client.post(
                    "/v1/check", data={"text": story, "use_ai": "true"}
                ).json()
                self.assertEqual(r["saved_articles"], [post["link"]])
                self.assertEqual(r["status"], "UNVERIFIED")
                self.assertEqual(
                    client.post("/v1/check", data={"text": story}).json()[
                        "saved_articles"
                    ],
                    [],
                )
            r = client.post("/v1/check", data={"text": story}).json()
            self.assertEqual(r["similarity"]["percent"], 100)
            self.assertIsNone(r["campaign"])

    def test_search_is_grounded_in_user_text(self):
        with patch("app.discovery.fetch_posts", return_value=[post]) as fetch:
            self.assertFalse(
                discover(story, dict(ai, links=[], search_phrase="khác"))[0]
            )
            fetch.assert_not_called()
            docs, _ = discover(story, dict(ai, links=[], search_phrase="vùng lũ"))
            self.assertEqual(len(docs), 1)

    @unittest.skipUnless(
        os.getenv("DG_TEST_IMAGE"),
        "set DG_TEST_IMAGE to replay the original screenshot",
    )
    def test_real_image(self):
        data = Path(os.environ["DG_TEST_IMAGE"]).read_bytes()
        r = client.post(
            "/v1/check", files={"image": ("screenshot.png", data, "image/png")}
        ).json()
        self.assertEqual(r["qr_accounts"], r["text_accounts"])
        self.assertEqual(r["status"], "MATCH")
        self.assertEqual(r["qr_status"], "LISTED")
        self.assertIn("73007300602", r["ocr_text"])
