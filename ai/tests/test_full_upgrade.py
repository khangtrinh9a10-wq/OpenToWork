import io
import json
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

import numpy as np
from fastapi.testclient import TestClient
from PIL import Image, ImageDraw
from qr_fixture import sample

from app import db_store, discovery, embeddings, image_hash, ocr, similarity
from app.main import app

client = TestClient(app)


def make_test_png(color=(245, 245, 245), draw_rect=True) -> bytes:
    im = Image.new("RGB", (120, 120), color=color)
    if draw_rect:
        draw = ImageDraw.Draw(im)
        draw.rectangle((15, 15, 105, 60), fill=(30, 80, 160))
        draw.rectangle((20, 75, 95, 105), fill=(210, 40, 40))
    buf = io.BytesIO()
    im.save(buf, format="PNG")
    return buf.getvalue()


class FullUpgradeTests(unittest.TestCase):
    def test_db_store_canonical_bank_and_offline_guard(self):
        self.assertEqual(db_store.canonical_bank("970422", "MB Bank"), "MB")
        self.assertEqual(db_store.canonical_bank("970436", "Vietcombank"), "Vietcombank")
        with patch.dict(os.environ, {"DATABASE_URL": ""}):
            self.assertIsNone(db_store.load_snapshot(force=True))

    def test_db_store_persist_rejects_untrusted_host_and_writes_allowlisted(self):
        untrusted = {
            "url": "https://evil-site.example/post.html",
            "publisher": "evil-site.example",
            "title": "Fake",
            "body_text": "Noi dung gia",
        }
        with patch.dict(os.environ, {"DATABASE_URL": "postgresql://fake/db"}):
            self.assertFalse(
                db_store.persist_official_discovery(untrusted, [("TPBank", "73007300602")])
            )

        trusted = {
            "url": "https://redcross.org.vn/chuong-trinh-moi.html",
            "publisher": "redcross.org.vn",
            "title": "Chuong trinh cuu tro moi",
            "body_text": "Ung ho dong bao mien Trung qua STK 2022 MB",
        }
        mock_cur = MagicMock()
        mock_conn = MagicMock()
        mock_conn.__enter__.return_value = mock_conn
        mock_conn.cursor.return_value.__enter__.return_value = mock_cur

        with (
            patch.dict(os.environ, {"DATABASE_URL": "postgresql://fake/db"}),
            patch("app.db_store._connect", return_value=mock_conn),
        ):
            ok = db_store.persist_official_discovery(trusted, [("MB", "2022")])

        self.assertTrue(ok)
        executed_sql = " ".join(str(c.args[0]) for c in mock_cur.execute.call_args_list)
        self.assertIn("INSERT INTO public.verified_campaigns", executed_sql)
        self.assertIn("INSERT INTO public.official_whitelists", executed_sql)
        self.assertIn("ON CONFLICT", executed_sql)

    def test_image_hash_compute_and_hamming_match(self):
        png = make_test_png()
        hashes = image_hash.compute_hashes(png)
        self.assertIsNotNone(hashes)
        self.assertIn("phash", hashes)
        self.assertIn("dhash", hashes)

        campaigns = [
            {
                "id": "CAMP_VISUAL",
                "title": "Chien dich anh mau",
                "image_phashes": [hashes["phash"]],
                "image_dhashes": [hashes["dhash"]],
            }
        ]
        matched = image_hash.match_campaign_images([hashes], campaigns)
        self.assertIsNotNone(matched)
        self.assertEqual(matched["campaign_id"], "CAMP_VISUAL")
        self.assertEqual(matched["distance"], 0)

    def test_embeddings_clean_and_hybrid_similarity(self):
        cleaned = embeddings.clean_for_embedding(
            "Ung ho bao lu https://site.vn/a STK 0011001932418 Vietcombank"
        )
        self.assertNotIn("0011001932418", cleaned)
        self.assertNotIn("vietcombank", cleaned)
        self.assertNotIn("https", cleaned)

        fake_doc = {
            "url": "https://quyhyvong.com/ung-ho",
            "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
            "campaign_id": "hope",
            "checked": "2026-12-12",
            "signature": [],
            "normalized_content": "Chung tay xay dung truong hoc cho tre em vung cao kho khan",
        }
        with patch("app.similarity.embeddings.semantic_best", return_value=(89.4, fake_doc)):
            res = similarity.closest(
                "Gop suc dung lai diem truong cho hoc sinh mien nui",
                [fake_doc],
                use_semantic=True,
            )
        self.assertIsNotNone(res)
        self.assertEqual(res["method"], "multilingual_e5_small_v1")
        self.assertEqual(res["semantic_percent"], 89.4)
        self.assertEqual(res["campaign_id"], "hope")

    def test_ocr_tier2_rapidocr_fallback(self):
        png = make_test_png()
        fake_rapid = MagicMock(return_value=([[[[0, 0], [10, 0], [10, 10], [0, 10]], "STK 000123456789 SHB", 0.98]], None))
        with (
            patch("app.ocr.recognize", return_value=""),
            patch("app.ocr._get_rapidocr", return_value=fake_rapid),
        ):
            text = ocr.recognize_with_fallback(png, require_account=True)
        self.assertEqual(text, "STK 000123456789 SHB")

    def test_extract_includes_image_hashes(self):
        resp = client.post(
            "/v1/extract",
            files=[("images", ("qr.png", sample(), "image/png"))],
        )
        self.assertEqual(resp.status_code, 200)
        data = resp.json()
        self.assertEqual(len(data["image_hashes"]), 1)
        self.assertIn("phash", data["image_hashes"][0])
        self.assertEqual(len(data["qr_results"]), 1)

    def test_check_official_discovery_verifies_and_persists_when_matched(self):
        official_doc = {
            "url": "https://redcross.org.vn/ung-ho-dong-bao-vung-lu-2026.html",
            "title": "Hội Chữ thập đỏ phát động ủng hộ đồng bào vùng lũ 2026",
            "published": "2026-12-12",
            "checked": "2026-12-12",
            "signature": similarity.signature(
                "Hoi Chu thap do Viet Nam tiep nhan ung ho dong bao vung lu qua tai khoan SHB 000888999111"
            ),
            "publisher": "redcross.org.vn",
            "body_text": "Hội Chữ thập đỏ Việt Nam tiếp nhận ủng hộ đồng bào vùng lũ qua STK 000888999111 SHB.",
            "extracted_accounts": [("SHB", "000888999111")],
        }
        fake_advice = {
            "status": "OK",
            "links": [{"url": official_doc["url"], "published": "2026-12-12", "label": "ung ho"}],
            "checks": ["ORGANIZER", "DATES"],
        }
        with (
            patch("app.main.assist", return_value=dict(fake_advice)),
            patch("app.main.discover", return_value=([official_doc], False)),
            patch("app.main.db_store.persist_official_discovery", return_value=True) as persist_mock,
            patch("app.main.article_store.sync", return_value=([], [official_doc["url"]])),
        ):
            resp = client.post(
                "/v1/check",
                data={
                    "text": "Chung tay ủng hộ đồng bào vùng lũ 2026. STK 000888999111 SHB",
                    "use_ai": "true",
                },
            )
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(body["status"], "MATCH")
        self.assertTrue(body["official_discovery"]["verified"])
        self.assertTrue(body["official_discovery"]["persisted_to_db"])
        self.assertEqual(body["official_discovery"]["source_url"], official_doc["url"])
        persist_mock.assert_called_once()

    def test_check_official_discovery_does_not_upgrade_when_account_differs(self):
        official_doc = {
            "url": "https://redcross.org.vn/ung-ho-dong-bao-vung-lu-2026.html",
            "title": "Hội Chữ thập đỏ phát động ủng hộ đồng bào vùng lũ 2026",
            "published": "2026-12-12",
            "checked": "2026-12-12",
            "signature": [],
            "publisher": "redcross.org.vn",
            "body_text": "Hội Chữ thập đỏ Việt Nam tiếp nhận qua STK 000888999111 SHB.",
            "extracted_accounts": [("SHB", "000888999111")],
        }
        fake_advice = {"status": "OK", "links": [], "checks": ["ORGANIZER"]}
        with (
            patch("app.main.assist", return_value=dict(fake_advice)),
            patch("app.main.discover", return_value=([official_doc], False)),
            patch("app.main.db_store.persist_official_discovery") as persist_mock,
            patch("app.main.article_store.sync", return_value=([], [])),
        ):
            resp = client.post(
                "/v1/check",
                data={
                    "text": "Chung tay ủng hộ đồng bào vùng lũ 2026. STK 999999999999 SHB",
                    "use_ai": "true",
                },
            )
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(body["status"], "UNVERIFIED")
        self.assertFalse(body["official_discovery"]["verified"])
        persist_mock.assert_not_called()

    def test_match_official_accounts_helper(self):
        doc, matched = discovery.match_official_accounts(
            [{"extracted_accounts": [("MB", "2022")], "url": "https://redcross.org.vn/a.html"}],
            [("MB", "2022")],
        )
        self.assertIsNotNone(doc)
        self.assertEqual(matched, [("MB", "2022")])
        self.assertEqual(np.asarray([1.0]).shape, (1,))
        self.assertTrue(json.dumps(matched))

    def test_ocr_falls_back_to_rapidocr_when_tesserocr_missing(self):
        png = make_test_png()
        fake_rapid = MagicMock(
            return_value=([[[[0, 0], [10, 0], [10, 10], [0, 10]], "STK 0010000000355 Vietcombank", 0.99]], None)
        )
        with (
            patch.dict(sys.modules, {"tesserocr": None}),
            patch("app.ocr._get_rapidocr", return_value=fake_rapid),
        ):
            text = ocr.recognize_with_fallback(png, require_account=True)
        self.assertEqual(text, "STK 0010000000355 Vietcombank")

    def test_seed_supabase_build_rows_valid(self):
        from scripts.seed_supabase import build_seed_rows

        curated_path = Path(__file__).resolve().parents[1] / "data" / "curated" / "campaigns.json"
        curated = json.loads(curated_path.read_text(encoding="utf-8"))
        campaigns_out, whitelists_out = build_seed_rows(curated)
        self.assertEqual(len(campaigns_out), len(curated))
        self.assertGreaterEqual(len(campaigns_out), 13)
        self.assertGreaterEqual(len(whitelists_out), 33)
        for camp in campaigns_out:
            self.assertIn(camp["status"], {"ACTIVE", "CLOSED"})
            self.assertTrue(camp["verified_accounts"])
        stks = {row["normalized_stk"] for row in whitelists_out}
        self.assertIn("0010000000355", stks)
        self.assertIn("55102025", stks)
        self.assertIn("120000058888", stks)
        self.assertIn("000870406001484", stks)
