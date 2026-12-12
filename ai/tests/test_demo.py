import binascii
import io
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient
from PIL import Image
from qr_fixture import sample

from app.engine import CAMPAIGNS, analyze, extract, parse_qr
from app.main import app

client = TestClient(app)
yagi = "Bão Yagi 2024, MTTQ Việt Nam. "
cuba = "Ủng hộ Cuba qua Hội Chữ thập đỏ. "


class Demo(unittest.TestCase):
    def test_leading_zero(self):
        self.assertEqual(
            extract("SĐT 0901234567\nSTK 0011.00.1932418 - VCB"),
            [("Vietcombank", "0011001932418")],
        )

    def test_short_account(self):
        self.assertEqual(analyze(cuba + "STK: 2022\nNgân hàng: MB")["status"], "MATCH")

    def test_different_bank(self):
        self.assertEqual(analyze(cuba + "STK 2022 BIDV")["status"], "DIFFERENT")

    def test_additional_account(self):
        self.assertEqual(
            analyze(cuba + "STK 2022 MB và STK 00000000 ACB")["status"], "DIFFERENT"
        )

    def test_ambiguous_campaign(self):
        result = analyze(cuba + yagi + "STK 2022 MB")
        self.assertIsNone(result["campaign"])
        self.assertEqual(result["status"], "REVIEW")

    def test_ambiguous_bank(self):
        self.assertEqual(analyze(yagi + "STK: 1200979797")["status"], "REVIEW")

    def test_unspecified_campaign(self):
        self.assertEqual(
            analyze("Gia đình cần giúp đỡ. STK 2022 MB")["status"], "UNVERIFIED"
        )

    def test_correct_multiple(self):
        with patch("app.engine.decode", return_value=([("BIDV", "1200979797")], [])):
            self.assertEqual(
                analyze(yagi + "STK 0011001932418 VCB", b"img")["status"], "MATCH"
            )

    def test_invalid_crc(self):
        self.assertIn("CRC", parse_qr(b"0002016304ABCD")[1])

    def test_link(self):
        self.assertIsNone(parse_qr(b"https://example.org")[0])

    def test_nested(self):
        raw = b"00020101021138540010A00000072701240006970422011000000000000208QRIBFTTA53037045802VN6304"
        self.assertEqual(
            parse_qr(raw + b"%04X" % binascii.crc_hqx(raw, 65535))[0],
            ("MB", "0000000000"),
        )

    def test_real_image_request(self):
        r = client.post(
            "/v1/check",
            data={"text": "STK: 0000000001 MB"},
            files={"image": ("qr.png", sample(), "image/png")},
        )
        self.assertEqual(r.json()["status"], "CONFLICT")

    def test_empty_image(self):
        buf = io.BytesIO()
        Image.new("RGB", (100, 100), "white").save(buf, format="PNG")
        self.assertEqual(
            analyze(cuba + "STK 2022 MB", buf.getvalue())["status"], "REVIEW"
        )

    def test_wrong_image(self):
        self.assertEqual(
            client.post(
                "/v1/check", files={"image": ("x.png", b"not an image")}
            ).status_code,
            400,
        )

    def test_no_data(self):
        self.assertEqual(client.post("/v1/check").status_code, 400)

    def test_every_reference(self):
        for r in CAMPAIGNS:
            context = " ".join(g[0] for g in r["anchors"])
            for b, n in r["accounts"]:
                self.assertEqual(
                    analyze(f"{context}\nSTK: {n} {b}")["status"], "MATCH", r["id"]
                )


if __name__ == "__main__":
    unittest.main()
