import binascii
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient
from PIL import Image

from app import assistant, ocr
from app.engine import extract, parse_qr
from app.main import app


def build_vietqr_payload(bank_bin: str, account_no: str) -> bytes:
    """Build a synthetic CRC-valid VietQR payload for unit tests."""

    def tlv(tag: str, value: str) -> str:
        return f"{tag}{len(value):02d}{value}"

    account = tlv("00", bank_bin) + tlv("01", account_no)
    merchant = tlv("00", "A000000727") + tlv("01", account) + tlv("02", "QRIBFTTA")
    raw = "000201010211" + tlv("38", merchant) + "53037045802VN6304"
    crc = f"{binascii.crc_hqx(raw.encode('ascii'), 0xFFFF):04X}"
    return (raw + crc).encode("ascii")


def synthetic_png() -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", (64, 64), color=(240, 240, 240)).save(buf, format="PNG")
    return buf.getvalue()


class UpgradesTests(unittest.TestCase):
    def test_expanded_banks_extract_preserves_leading_zeros(self):
        cases = [
            ("STK: 000123456789 SHB", [("SHB", "000123456789")]),
            ("Ngân hàng HDBank - Số tài khoản: 0099887766", [("HDBank", "0099887766")]),
            ("STK 012345678 OCB", [("OCB", "012345678")]),
            ("Tai khoan MSB 0321654987", [("MSB", "0321654987")]),
            ("STK 0011223344 LPBank", [("LPBank", "0011223344")]),
        ]
        for text, expected in cases:
            with self.subTest(text=text):
                self.assertEqual(extract(text), expected)

    def test_expanded_banks_parse_qr(self):
        for bank_bin, bank_name, account_no in (
            ("970443", "SHB", "000123456789"),
            ("970437", "HDBank", "0099887766"),
        ):
            with self.subTest(bank_name=bank_name):
                pair, warning = parse_qr(build_vietqr_payload(bank_bin, account_no))
                self.assertEqual(warning, "")
                self.assertEqual(pair, (bank_name, account_no))

    def test_assistant_ask_uses_gemini_endpoint_and_12s_timeout(self):
        ok_response = httpx.Response(
            200,
            request=httpx.Request("POST", "https://example.org"),
            json={
                "candidates": [
                    {
                        "finishReason": "STOP",
                        "content": {
                            "parts": [
                                {
                                    "text": json.dumps(
                                        {
                                            "search_phrase": "ho tro bao lu",
                                            "articles": [0],
                                            "checks": ["ORGANIZER"],
                                        }
                                    )
                                }
                            ]
                        },
                    }
                ]
            },
        )
        with patch("app.assistant.httpx.post", return_value=ok_response) as post_mock:
            advice = assistant.ask(
                "fake-key",
                "gemini-3.1-flash-lite",
                "Ho tro dong bao bao lu",
                [{"label": "chuong trinh ho tro bao lu"}],
            )
        self.assertEqual(advice.articles, [0])
        self.assertEqual(advice.checks, ["ORGANIZER"])
        called_url = post_mock.call_args.args[0]
        self.assertEqual(
            called_url,
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite:generateContent",
        )
        self.assertEqual(post_mock.call_args.kwargs["timeout"], 12.0)

    def test_ocr_autocontrast_fallback_on_empty_first_pass(self):
        class FakeTessAPI:
            calls = 0

            def __init__(self, **kwargs):
                self._pass = 0

            def __enter__(self):
                return self

            def __exit__(self, exc_type, exc, tb):
                return False

            def SetImage(self, image):
                FakeTessAPI.calls += 1
                self._pass = FakeTessAPI.calls

            def GetUTF8Text(self):
                return "" if self._pass == 1 else "STK 000123456789 SHB"

        with patch("tesserocr.PyTessBaseAPI", FakeTessAPI):
            result = ocr.recognize(synthetic_png())

        self.assertEqual(FakeTessAPI.calls, 2)
        self.assertEqual(result, "STK 000123456789 SHB")

    def test_settings_reads_root_env_fallback(self):
        with tempfile.TemporaryDirectory() as tmp:
            fake_repo = Path(tmp)
            fake_ai = fake_repo / "ai"
            fake_ai.mkdir()
            (fake_repo / ".env").write_text(
                "GEMINI_API_KEY=test-root-key\nGEMINI_MODEL=gemini-3.1-flash-lite\n",
                encoding="utf-8",
            )
            env_clean = {
                k: v
                for k, v in os.environ.items()
                if k not in {"GEMINI_API_KEY", "GEMINI_MODEL"}
            }
            with (
                patch.object(assistant, "ROOT", fake_ai),
                patch.dict(os.environ, env_clean, clear=True),
            ):
                key, model = assistant.settings()
        self.assertEqual((key, model), ("test-root-key", "gemini-3.1-flash-lite"))

    def test_extract_formatted_bank_after_holder(self):
        post = (
            "🌱Bạn có thể chung tay cùng thiện sự này qua:\n"
            "• STK: 4338 - QUY TU THIEN VA BTXH VANG TRANG KHUYET\n"
            "• Tại Ngân hàng TMCP Quân Đội (MB Bank)\n"
            "• Với nội dung: “XEGAO - kèm lời nhắn gửi của bạn”"
        )
        self.assertEqual(extract(post), [("MB", "4338")])

        client = TestClient(app)
        resp = client.post("/v1/extract", data={"text": post})
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(
            body["text_stks"],
            [
                {
                    "bank_bin": "970422",
                    "bank_name": "MB",
                    "normalized_stk": "4338",
                }
            ],
        )

    def test_extract_multiple_formatted_stk_bank_blocks(self):
        post = (
            "• STK: 4338 - QUY TU THIEN VA BTXH VANG TRANG KHUYET\n"
            "• Tại Ngân hàng TMCP Quân Đội (MB Bank)\n"
            "• STK: 0011223344 - QUY HO TRO\n"
            "• Tại Ngân hàng TMCP Ngoại thương (Vietcombank)"
        )
        self.assertEqual(
            extract(post),
            [("MB", "4338"), ("Vietcombank", "0011223344")],
        )

    def test_saigonbank_mttq_hcm_vietqr_and_extract(self):
        raw_qr = (
            "00020101021138590010A000000727012900069704000115000870406001484"
            "0208QRIBFTTA530370454005802VN62180814VQRc61d6c06ff 6304679A"
        )
        self.assertEqual(
            parse_qr(raw_qr.encode("utf-8")),
            (("Saigonbank", "000870406001484"), ""),
        )
        self.assertEqual(
            extract(
                "STK: 000870406001484 - Ngân hàng TMCP Sài Gòn Công Thương (Saigonbank)"
            ),
            [("Saigonbank", "000870406001484")],
        )

        client = TestClient(app)
        resp = client.post("/v1/extract", data={"qr_raw_payload": raw_qr})
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(body["warnings"], [])
        self.assertEqual(len(body["qr_results"]), 1)
        self.assertEqual(
            body["qr_results"][0],
            {
                "bank_bin": "970400",
                "bank_name": "Saigonbank",
                "normalized_stk": "000870406001484",
                "crc_valid": True,
                "service_code": "QRIBFTTA",
            },
        )

    def test_root_launcher_prefers_root_venv_and_supports_ai_venv(self):
        launcher_path = Path(__file__).resolve().parents[2] / "app.py"
        spec = importlib.util.spec_from_file_location("root_launcher", launcher_path)
        launcher = importlib.util.module_from_spec(spec)
        assert spec.loader is not None
        sys.modules["root_launcher"] = launcher
        spec.loader.exec_module(launcher)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ai_dir = root / "ai"
            ai_dir.mkdir(parents=True)
            root_py = launcher._venv_python(root / ".venv")
            ai_py = launcher._venv_python(ai_dir / ".venv")

            ai_py.parent.mkdir(parents=True)
            ai_py.write_text("", encoding="utf-8")

            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "_has_ai_runtime", return_value=True),
            ):
                self.assertEqual(launcher.ensure_ai_python({}), ai_py)

                root_py.parent.mkdir(parents=True)
                root_py.write_text("", encoding="utf-8")
                self.assertEqual(launcher.ensure_ai_python({}), root_py)

        with tempfile.TemporaryDirectory() as tmp2:
            root2 = Path(tmp2)
            ai_dir2 = root2 / "ai"
            ai_dir2.mkdir(parents=True)
            calls = []

            def fake_run(cmd, **_kwargs):
                calls.append(cmd)
                if len(cmd) >= 3 and cmd[1:3] == ["-m", "venv"]:
                    target_py = launcher._venv_python(Path(cmd[3]))
                    target_py.parent.mkdir(parents=True, exist_ok=True)
                    target_py.write_text("", encoding="utf-8")

            with (
                patch.object(launcher, "ROOT", root2),
                patch.object(launcher, "AI_DIR", ai_dir2),
                patch.object(launcher.subprocess, "run", side_effect=fake_run),
            ):
                selected = launcher.ensure_ai_python({})

            self.assertEqual(selected, launcher._venv_python(root2 / ".venv"))
            self.assertEqual(len(calls), 2)
            self.assertEqual(calls[0][1:3], ["-m", "venv"])
            self.assertEqual(calls[1][1:4], ["-m", "pip", "install"])
