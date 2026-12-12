"""Regression tests for multi-QR observations, MoMo wallet handling, and repeated raw payloads."""

from __future__ import annotations

import binascii
import io
import json
import unittest

import qrcode
from fastapi.testclient import TestClient
from PIL import Image

from app.engine import parse_qr_observation
from app.main import app
from tests.test_upgrades import build_vietqr_payload


def _build_tlv(tag: str, val: bytes) -> bytes:
    return tag.encode("ascii") + f"{len(val):02d}".encode("ascii") + val


def _build_emv_qr(
    bin_code: str,
    account_id: str,
    *,
    service_code: str = "QRIBFTTA",
    guid: str = "A000000727",
) -> bytes:
    info = _build_tlv("00", bin_code.encode("ascii")) + _build_tlv("01", account_id.encode("ascii"))
    grp38 = _build_tlv("00", guid.encode("ascii")) + _build_tlv("01", info) + _build_tlv("02", service_code.encode("ascii"))
    body = b"000201010212" + _build_tlv("38", grp38) + b"53037045802VN6304"
    crc = b"%04X" % binascii.crc_hqx(body, 0xFFFF)
    return body + crc


def _qr_image(payload: bytes) -> Image.Image:
    qr = qrcode.QRCode(border=2, box_size=4)
    qr.add_data(payload.decode("ascii"))
    qr.make(fit=True)
    return qr.make_image(fill_color="black", back_color="white").convert("RGB")


def _png_bytes(im: Image.Image) -> bytes:
    buf = io.BytesIO()
    im.save(buf, format="PNG")
    return buf.getvalue()


def _compose_grid(payloads: list[bytes], cols: int = 2) -> bytes:
    imgs = [_qr_image(p) for p in payloads]
    cell_w = max(im.width for im in imgs) + 40
    cell_h = max(im.height for im in imgs) + 40
    rows = (len(imgs) + cols - 1) // cols
    canvas = Image.new("RGB", (cols * cell_w, rows * cell_h), "white")
    for idx, im in enumerate(imgs):
        r, c = divmod(idx, cols)
        canvas.paste(im, (c * cell_w + 20, r * cell_h + 20))
    return _png_bytes(canvas)


class MultiQrAndWalletTests(unittest.TestCase):
    def test_q01_momo_wallet_alphanumeric_identifier_is_classified_without_leak(self):
        fake_momo_id = "MOMO9A8B7C6D5E4F3G2"  # 19-char synthetic alphanumeric ID
        assert len(fake_momo_id) == 19
        momo_payload = _build_emv_qr("971025", fake_momo_id)

        obs, pair, warning = parse_qr_observation(
            momo_payload,
            source_id="img:0",
            channel="IMAGE",
            file_index=0,
            qr_index=0,
        )
        self.assertIsNone(pair)
        self.assertEqual(obs["payload_type"], "WALLET_VIETQR")
        self.assertEqual(obs["account_kind"], "WALLET")
        self.assertTrue(obs["crc_valid"])
        self.assertEqual(obs["bank_bin"], "971025")
        self.assertIsNone(obs["bank_name"])
        self.assertEqual(obs["provider_hint"], "MoMo")
        self.assertEqual(obs["status_code"], "UNSUPPORTED_WALLET_IDENTIFIER")
        self.assertIsNone(obs["normalized_stk"])
        self.assertIn("chưa hỗ trợ đối chiếu", obs["reason"])
        self.assertIn("chưa hỗ trợ đối chiếu", warning)
        serialized = json.dumps(obs, ensure_ascii=False)
        self.assertNotIn(fake_momo_id, serialized)
        self.assertNotIn("5E4F3G2", serialized)
        self.assertNotIn(momo_payload.decode("ascii"), serialized)

        # Synthetic non-MoMo wallet / unknown BIN with mixed digits+letters
        unknown_wallet_id = "WALLET1234ABCD5678"
        unk_payload = _build_emv_qr("979999", unknown_wallet_id)
        unk_obs, unk_pair, _ = parse_qr_observation(unk_payload)
        self.assertIsNone(unk_pair)
        self.assertEqual(unk_obs["status_code"], "UNSUPPORTED_WALLET_IDENTIFIER")
        self.assertNotIn(unknown_wallet_id, json.dumps(unk_obs))

    def test_q02_q03_multiple_qrs_in_single_image_and_across_files_both_orders(self):
        client = TestClient(app)
        vcb_payload = build_vietqr_payload("970436", "0011007300602")
        momo_id = "MOMO12AB34CD56EF789"
        momo_payload = _build_emv_qr("971025", momo_id)
        mb_payload = build_vietqr_payload("970422", "2022")
        bidv_payload = build_vietqr_payload("970418", "1200979797")
        tcb_payload = build_vietqr_payload("970407", "19132103682686")

        # Two QRs in one image (VCB + MoMo)
        combo_img = _compose_grid([vcb_payload, momo_payload], cols=2)
        res = client.post(
            "/v1/extract",
            data={"need_ocr": "false"},
            files=[("images", ("combo.png", combo_img, "image/png"))],
        )
        self.assertEqual(res.status_code, 200)
        body = res.json()
        self.assertEqual(len(body["qr_observations"]), 2)
        statuses = {o["status_code"] for o in body["qr_observations"]}
        self.assertEqual(statuses, {"PARSED_BANK_ACCOUNT", "UNSUPPORTED_WALLET_IDENTIFIER"})
        self.assertEqual(len(body["qr_results"]), 1)
        self.assertEqual(body["qr_results"][0]["normalized_stk"], "0011007300602")
        self.assertNotIn(momo_id, res.text)

        # Two separate files in both orders (VCB+MoMo and MoMo+VCB)
        vcb_png = _png_bytes(_qr_image(vcb_payload))
        momo_png = _png_bytes(_qr_image(momo_payload))
        for order_files in (
            [("images", ("vcb.png", vcb_png, "image/png")), ("images", ("momo.png", momo_png, "image/png"))],
            [("images", ("momo.png", momo_png, "image/png")), ("images", ("vcb.png", vcb_png, "image/png"))],
        ):
            r = client.post("/v1/extract", data={"need_ocr": "false"}, files=order_files)
            self.assertEqual(r.status_code, 200)
            b = r.json()
            self.assertEqual(len(b["qr_observations"]), 2)
            self.assertEqual(len(b["qr_results"]), 1)

        # Four valid VietQRs in one image (synthetic Yagi multi-QR grid)
        quad_img = _compose_grid([vcb_payload, mb_payload, bidv_payload, tcb_payload], cols=2)
        r4 = client.post(
            "/v1/extract",
            data={"need_ocr": "false"},
            files=[("images", ("quad.png", quad_img, "image/png"))],
        )
        self.assertEqual(r4.status_code, 200)
        b4 = r4.json()
        self.assertEqual(len(b4["qr_observations"]), 4)
        self.assertEqual(
            {o["normalized_stk"] for o in b4["qr_observations"]},
            {"0011007300602", "2022", "1200979797", "19132103682686"},
        )

    def test_q04_duplicate_qrs_preserve_occurrences_and_channel_provenance(self):
        client = TestClient(app)
        vcb_payload = build_vietqr_payload("970436", "0011001932418")
        dup_grid = _compose_grid([vcb_payload, vcb_payload], cols=2)
        vcb_single = _png_bytes(_qr_image(vcb_payload))

        res = client.post(
            "/v1/extract",
            data={
                "need_ocr": "false",
                "qr_raw_payload": [vcb_payload.decode("ascii"), vcb_payload.decode("ascii")],
            },
            files=[
                ("images", ("dup.png", dup_grid, "image/png")),
                ("images", ("single.png", vcb_single, "image/png")),
            ],
        )
        self.assertEqual(res.status_code, 200)
        body = res.json()
        # 2 camera raw + 2 in image 0 + 1 in image 1 = 5 observations, 1 distinct target
        self.assertEqual(len(body["qr_observations"]), 5)
        self.assertEqual(len({o["target_key"] for o in body["qr_observations"]}), 1)
        self.assertEqual(sum(1 for o in body["qr_observations"] if o["channel"] == "CAMERA_RAW"), 2)
        self.assertEqual(sum(1 for o in body["qr_observations"] if o["channel"] == "IMAGE"), 3)

    def test_q05_non_payment_url_qr_unknown_bin_and_bad_crc_preserved(self):
        client = TestClient(app)
        vcb_payload = build_vietqr_payload("970436", "0011001932418").decode("ascii")
        bad_crc = vcb_payload[:-4] + "0000"
        unknown_bin = _build_emv_qr("978888", "1234567890").decode("ascii")
        url_qr = "https://example.org/donate-now"

        res = client.post(
            "/v1/extract",
            data={
                "qr_raw_payload": [vcb_payload, bad_crc, unknown_bin, url_qr],
            },
        )
        self.assertEqual(res.status_code, 200)
        obs = res.json()["qr_observations"]
        self.assertEqual(len(obs), 4)
        self.assertEqual(
            [o["status_code"] for o in obs],
            ["PARSED_BANK_ACCOUNT", "INVALID_CRC", "UNKNOWN_BIN", "NON_PAYMENT_QR"],
        )
        self.assertEqual(obs[3]["payload_type"], "NON_PAYMENT_URL")
        self.assertNotIn("example.org", obs[3]["reason"])

        # /v1/check must NEVER return MATCH when MoMo wallet is alongside Hope VCB
        momo_payload = _build_emv_qr("971025", "MOMO9A8B7C6D5E4F3G2").decode("ascii")
        chk = client.post(
            "/v1/check",
            data={
                "text": "Quỹ Hy vọng Ánh sáng học đường",
                "qr_raw_payload": [build_vietqr_payload("970436", "0011007300602").decode("ascii"), momo_payload],
            },
        )
        self.assertEqual(chk.status_code, 200)
        self.assertNotEqual(chk.json()["status"], "MATCH")
