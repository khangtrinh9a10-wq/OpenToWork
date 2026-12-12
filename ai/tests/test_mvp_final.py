"""Final MVP regression and unit tests for AI Worker (P0-3, P0-5, P1-7, P1-8, Gemini optionality)."""

from __future__ import annotations

import io
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient
from PIL import Image

from app import article_store, assistant, engine, ocr
from app.main import app
from tests.test_upgrades import build_vietqr_payload, synthetic_png


def _make_qr_png(payload: bytes) -> bytes:
    import qrcode

    qr = qrcode.QRCode(border=2, box_size=4)
    qr.add_data(payload.decode("ascii"))
    qr.make(fit=True)
    buf = io.BytesIO()
    qr.make_image(fill_color="black", back_color="white").convert("RGB").save(buf, format="PNG")
    return buf.getvalue()


class P03NonStkCodeExclusionTests(unittest.TestCase):
    def test_order_invoice_hotline_codes_with_bank_name_never_extract_stk(self):
        non_stks = [
            "Mã đơn hàng MB 2022",
            "Hóa đơn MB 2022",
            "Hotline MB 2022",
            "Mã đơn hàng MB: 2022",
            "Mã đơn hàng VCB 0011001932418",
            "Mã giao dịch TPBank 73007300602",
            "Mã tham chiếu Vietcombank: 0011007300602",
            "Hóa đơn BIDV - 1200979797",
            "Mục tiêu 68000000 VNĐ",
            "Số dư tài khoản 68000000",
        ]
        for txt in non_stks:
            with self.subTest(txt=txt):
                self.assertEqual(engine.extract(txt), [])

        client = TestClient(app)
        for txt in ("Mã đơn hàng MB 2022", "Hóa đơn MB 2022", "Hotline MB 2022", "Mã đơn hàng MB: 2022"):
            with (
                self.subTest(api_txt=txt),
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
                patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            ):
                resp = client.post("/v1/check", data={"text": txt})
                self.assertEqual(resp.status_code, 200)
                body = resp.json()
                self.assertEqual(body["text_accounts"], [])
                self.assertNotEqual(body["status"], "MATCH")

    def test_valid_stk_controls_and_missing_bin_preserved(self):
        self.assertEqual(engine.extract("STK MB 2022"), [("MB", "2022")])
        self.assertEqual(engine.extract("Mã đơn hàng 1234. STK MB 2022"), [("MB", "2022")])
        self.assertEqual(engine.extract("Mã đơn hàng: CT1111 - STK MB 2022"), [("MB", "2022")])
        self.assertEqual(engine.extract("Ủng hộ Việt Nam STK 2022 MB"), [("MB", "2022")])
        self.assertEqual(engine.extract("STK 2022"), [("", "2022")])
        self.assertEqual(engine.extract("Số tài khoản: CT1111"), [])


class P18SameBlockBankHeaderTests(unittest.TestCase):
    def test_sacombank_and_control_banks_with_holder_line_between_bank_and_stk(self):
        synthetic_stk = "020099887766"
        cases = [
            (
                f"Sacombank\nTên chủ TK: QUY HY VONG\nSố TK: {synthetic_stk}",
                [("Sacombank", synthetic_stk)],
            ),
            (
                "Vietcombank\nTên chủ tài khoản: QUY HY VONG\nSố tài khoản: 0011009988776",
                [("Vietcombank", "0011009988776")],
            ),
            (
                "TPBank\nChủ tài khoản: NGUYEN VAN A\nSTK: 73009988776",
                [("TPBank", "73009988776")],
            ),
            (
                "BIDV\nNgười thụ hưởng: QUY TU THIEN\nSố TK: 4278998877",
                [("BIDV", "4278998877")],
            ),
            (
                "Agribank\nTên TK: HOI TU THIEN\nSTK: 1500998877665",
                [("Agribank", "1500998877665")],
            ),
        ]
        for txt, expected in cases:
            with self.subTest(expected=expected):
                self.assertEqual(engine.extract(txt), expected)

        # Control without bank name must still omit bank_bin
        self.assertEqual(
            engine.extract("Tên chủ TK: NGUYEN VAN A\nSố TK: 2022"),
            [("", "2022")],
        )


class P05PerImageProvenanceTests(unittest.TestCase):
    def test_extract_emits_per_image_ocr_pages_in_both_orders_and_blank(self):
        client = TestClient(app)
        img_a = synthetic_png()
        img_b = synthetic_png()
        blank_buf = io.BytesIO()
        Image.new("RGB", (320, 96), "white").save(blank_buf, format="PNG")
        img_blank = blank_buf.getvalue()

        with patch(
            "app.main.recognize_with_fallback",
            side_effect=["Tên chủ TK: NGUYEN VAN A", "STK: 0000000001 - MB"],
        ):
            r1 = client.post(
                "/v1/extract",
                data={"need_ocr": "true"},
                files=[
                    ("images", ("a.png", img_a, "image/png")),
                    ("images", ("b.png", img_b, "image/png")),
                ],
            )
        self.assertEqual(r1.status_code, 200)
        b1 = r1.json()
        self.assertEqual(len(b1["ocr_pages"]), 2)
        self.assertEqual(b1["ocr_pages"][0]["file_index"], 0)
        self.assertEqual(b1["ocr_pages"][0]["text"], "Tên chủ TK: NGUYEN VAN A")
        self.assertEqual(b1["ocr_pages"][0]["ocr_stks"], [])
        self.assertEqual(b1["ocr_pages"][1]["file_index"], 1)
        self.assertEqual(b1["ocr_pages"][1]["text"], "STK: 0000000001 - MB")
        self.assertEqual(
            b1["ocr_pages"][1]["ocr_stks"],
            [{"bank_bin": "970422", "bank_name": "MB", "normalized_stk": "0000000001"}],
        )

        # Swap image order (B then A) + blank image
        with patch(
            "app.main.recognize_with_fallback",
            side_effect=["STK: 0000000001 - MB", "Tên chủ TK: NGUYEN VAN A", ""],
        ):
            r2 = client.post(
                "/v1/extract",
                data={"need_ocr": "true"},
                files=[
                    ("images", ("b.png", img_b, "image/png")),
                    ("images", ("a.png", img_a, "image/png")),
                    ("images", ("blank.png", img_blank, "image/png")),
                ],
            )
        self.assertEqual(r2.status_code, 200)
        b2 = r2.json()
        self.assertEqual([p["file_index"] for p in b2["ocr_pages"]], [0, 1, 2])
        self.assertEqual(b2["ocr_pages"][0]["ocr_stks"][0]["normalized_stk"], "0000000001")
        self.assertEqual(b2["ocr_pages"][1]["ocr_stks"], [])
        self.assertEqual(b2["ocr_pages"][2]["text"], "")

    def test_extract_preserves_qr_with_masked_ocr_on_same_page(self):
        client = TestClient(app)
        qr_img = _make_qr_png(build_vietqr_payload("970436", "0011007300602"))
        with patch(
            "app.main.recognize_with_fallback",
            return_value="Vietcombank\nTên chủ TK: QUY HY VONG\nSố tài khoản: 001****602",
        ):
            resp = client.post(
                "/v1/extract",
                data={"need_ocr": "true"},
                files=[("images", ("qr.png", qr_img, "image/png"))],
            )
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(len(body["ocr_pages"]), 1)
        self.assertEqual(body["ocr_pages"][0]["qr_results"][0]["normalized_stk"], "0011007300602")
        self.assertEqual(body["ocr_pages"][0]["ocr_stks"], [])


class Section3GeminiOptionalityTests(unittest.TestCase):
    def test_placeholder_keys_treated_as_empty(self):
        for sample_key in ("", "   ", "<YOUR_GEMINI_API_KEY>", "your_api_key", "changeme", "demo"):
            with (
                self.subTest(sample_key=sample_key),
                patch.dict(os.environ, {"GEMINI_API_KEY": sample_key}),
            ):
                key, _ = assistant.settings()
                self.assertEqual(key, "")

    def test_zero_outbound_calls_when_disabled_even_if_key_present(self):
        client = TestClient(app)
        post = "Chung tay hỗ trợ em nhỏ vùng cao vượt lũ. STK 00000001 MB"
        with (
            patch.dict(os.environ, {"GEMINI_API_KEY": "real-looking-test-token-123"}),
            patch("app.assistant.httpx.post") as http_mock,
            patch("app.main.discover") as discover_mock,
        ):
            r = client.post(
                "/v1/analyze-ai",
                data={"redacted_text": post, "use_ai": "false"},
            )
            self.assertEqual(r.status_code, 200)
            self.assertEqual(r.json()["ai_status"], "OFF")
            http_mock.assert_not_called()
            discover_mock.assert_not_called()

    def test_short_text_returns_no_text_when_enabled_and_off_when_disabled(self):
        with patch("app.assistant.httpx.post") as http_mock:
            self.assertEqual(assistant.assist("UNVERIFIED", "STK 2022", "", False)["status"], "OFF")
            self.assertEqual(assistant.assist("UNVERIFIED", "STK 2022", "", True)["status"], "NO_TEXT")
            self.assertEqual(
                assistant.assist("UNVERIFIED", "Mã đơn hàng CT1111", "", True)["status"],
                "NO_TEXT",
            )
            http_mock.assert_not_called()

    def test_analyze_ai_handles_quota_and_timeout_gracefully(self):
        client = TestClient(app)
        post = "Chung tay hỗ trợ đồng bào khắc phục hậu quả thiên tai miền núi."
        with (
            patch("app.assistant.settings", return_value=("fake-test-key", "gemini-test")),
            patch("app.assistant.httpx.post", side_effect=httpx.ReadTimeout("timeout")),
        ):
            r = client.post("/v1/analyze-ai", data={"redacted_text": post, "use_ai": "true"})
            self.assertEqual(r.status_code, 200)
            self.assertEqual(r.json()["ai_status"], "UNAVAILABLE")


class P17AdaptiveVramAndFallbackTests(unittest.TestCase):
    def setUp(self):
        ocr.reset_runtime()

    def tearDown(self):
        ocr.reset_runtime()

    def test_adaptive_vram_budgets_for_gpu_tiers_and_env_override(self):
        with patch("app.ocr._probe_gpu_vram_mib", return_value=6144), patch.dict(os.environ, {}, clear=False):
            os.environ.pop("DG_OCR_DET_MEM_MB", None)
            os.environ.pop("DG_OCR_REC_MEM_MB", None)
            det, rec = ocr.resolve_cuda_mem_budgets()
            self.assertEqual((det, rec), (1024 * 1024 * 1024, 1536 * 1024 * 1024))

        with patch("app.ocr._probe_gpu_vram_mib", return_value=4096), patch.dict(os.environ, {}, clear=False):
            os.environ.pop("DG_OCR_DET_MEM_MB", None)
            os.environ.pop("DG_OCR_REC_MEM_MB", None)
            det, rec = ocr.resolve_cuda_mem_budgets()
            self.assertEqual((det, rec), (768 * 1024 * 1024, 1024 * 1024 * 1024))

        with (
            patch("app.ocr._probe_gpu_vram_mib", return_value=6144),
            patch.dict(os.environ, {"DG_OCR_DET_MEM_MB": "896", "DG_OCR_REC_MEM_MB": "1280"}),
        ):
            det, rec = ocr.resolve_cuda_mem_budgets()
            self.assertEqual((det, rec), (896 * 1024 * 1024, 1280 * 1024 * 1024))

    def test_fallback_count_increments_once_and_does_not_loop(self):
        png = synthetic_png()
        cpu_calls = 0

        def failing_gpu(_arr):
            raise RuntimeError("CUDA BFCArena out of memory")

        def ok_cpu(_arr):
            nonlocal cpu_calls
            cpu_calls += 1
            return type("R", (), {"txts": ("STK 2022 MB",)})()

        with (
            patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
            patch("onnxruntime.get_available_providers", return_value=["CUDAExecutionProvider", "CPUExecutionProvider"]),
            patch(
                "app.ocr._build_rapidocr",
                side_effect=[
                    (failing_gpu, {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]}, {}, 4),
                    (ok_cpu, {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]}, {}, 4),
                ],
            ) as build_mock,
        ):
            out1 = ocr.recognize_rapidocr(png)
            out2 = ocr.recognize_rapidocr(png)
        self.assertEqual((out1, out2), ("STK 2022 MB", "STK 2022 MB"))
        self.assertEqual(cpu_calls, 2)
        self.assertEqual(build_mock.call_count, 2)
        st = ocr.runtime_status()
        self.assertEqual(st["active_device"], "cpu")
        self.assertEqual(st["fallback_count"], 1)


if __name__ == "__main__":
    unittest.main()
