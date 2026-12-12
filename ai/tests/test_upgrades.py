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

    def test_root_launcher_uses_strict_root_venv_and_fingerprint_skip(self):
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
            req = root / "requirements.txt"
            req.write_text("fastapi==0.168.0\n", encoding="utf-8")

            # Legacy ai/.venv and external VIRTUAL_ENV must be ignored completely.
            legacy_py = launcher._venv_python(ai_dir / ".venv")
            legacy_py.parent.mkdir(parents=True)
            legacy_py.write_text("", encoding="utf-8")

            calls = []

            def fake_run(cmd, **_kwargs):
                calls.append(cmd)
                if len(cmd) >= 3 and cmd[1:3] == ["-m", "venv"]:
                    target_py = launcher._venv_python(Path(cmd[3]))
                    target_py.parent.mkdir(parents=True, exist_ok=True)
                    target_py.write_text("", encoding="utf-8")
                return type("P", (), {"returncode": 0, "stdout": "", "stderr": ""})()

            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", root / ".venv"),
                patch.object(launcher, "REQUIREMENTS_FILE", req),
                patch.object(launcher.subprocess, "run", side_effect=fake_run),
                patch.object(
                    launcher,
                    "_inspect_venv_health",
                    return_value={"ok": True, "ort_cpu": "1.26.0", "ort_gpu": None},
                ),
                patch.object(launcher, "_run_pip_check", return_value=(True, "")),
            ):
                selected = launcher.ensure_ai_python(
                    {"DG_DEVICE": "cpu", "VIRTUAL_ENV": str(root / "external_venv")}
                )
                self.assertEqual(selected, launcher._venv_python(root / ".venv"))
                self.assertTrue(
                    any(len(c) >= 3 and c[1:3] == ["-m", "venv"] for c in calls)
                )

                # Second call with matching fingerprint must skip pip & venv creation.
                calls.clear()
                selected_again = launcher.ensure_ai_python({"DG_DEVICE": "cpu"})
                self.assertEqual(selected_again, selected)
                self.assertEqual(calls, [])

    def test_root_launcher_env_derivation_archive_guard_and_doctor_redaction(self):
        import zipfile
        from contextlib import redirect_stdout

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
            (root / ".env").write_text(
                'DATABASE_URL="postgresql://postgres.ref:SuperSecretPass!@db.example:5432/postgres"\n'
                "SUPABASE_DB_URL=\n"
                "SUPABASE_DB_USER=\n"
                "SUPABASE_DB_PASSWORD=\n"
                "GEMINI_API_KEY=secret-gemini-token\n",
                encoding="utf-8",
            )
            clean_env = {
                k: v
                for k, v in os.environ.items()
                if k
                not in {
                    "DATABASE_URL",
                    "SUPABASE_DB_URL",
                    "SUPABASE_DB_USER",
                    "SUPABASE_DB_PASSWORD",
                    "GEMINI_API_KEY",
                }
            }
            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", root / ".venv"),
                patch.dict(os.environ, clean_env, clear=True),
            ):
                loaded = launcher.load_root_env()
                self.assertEqual(
                    loaded["SUPABASE_DB_URL"],
                    "jdbc:postgresql://db.example:5432/postgres?prepareThreshold=0",
                )
                self.assertEqual(loaded["SUPABASE_DB_USER"], "postgres.ref")
                self.assertEqual(loaded["SUPABASE_DB_PASSWORD"], "SuperSecretPass!")

                buf = io.StringIO()
                with (
                    patch.object(launcher, "find_jdk25", return_value=None),
                    patch.object(launcher, "find_node_dir", return_value=None),
                    redirect_stdout(buf),
                ):
                    rc = launcher.run_doctor(loaded)
                self.assertNotEqual(rc, 0)
                out = buf.getvalue()
                self.assertNotIn("SuperSecretPass!", out)
                self.assertNotIn("secret-gemini-token", out)
                self.assertIn('"DATABASE_URL": true', out)

            bad_zip = root / "traversal.zip"
            with zipfile.ZipFile(bad_zip, "w") as zf:
                zf.writestr("../escape.txt", "bad")
            with self.assertRaises(ValueError):
                launcher._safe_extract_archive(bad_zip, root / "extract_dest")

    def test_ocr_device_modes_auto_fallback_and_oom_retry(self):
        from concurrent.futures import ThreadPoolExecutor

        png = synthetic_png()
        ocr.reset_runtime()
        try:
            with (
                patch.dict(os.environ, {"DG_DEVICE": "auto"}),
                patch("tesserocr.PyTessBaseAPI", side_effect=ImportError),
                patch(
                    "app.ocr._build_rapidocr",
                    side_effect=[
                        RuntimeError("missing cudnn_engines_tensor_ir64_9.dll"),
                        (
                            lambda _arr: type("R", (), {"txts": ("STK 4338 MB",)})(),
                            {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                            {},
                            4,
                        ),
                    ],
                ),
                patch("onnxruntime.get_available_providers", return_value=["CUDAExecutionProvider", "CPUExecutionProvider"]),
            ):
                txt = ocr.recognize_with_fallback(png, require_account=True)
                self.assertEqual(txt, "STK 4338 MB")
                st = ocr.runtime_status()
                self.assertEqual(st["active_device"], "cpu")
                self.assertEqual(st["batch_size"], 4)
                self.assertIn("RuntimeError", st["fallback_reason"])

            ocr.reset_runtime()
            with (
                patch.dict(os.environ, {"DG_OCR_DEVICE": "cuda", "DG_DEVICE": "cpu"}),
                patch(
                    "onnxruntime.get_available_providers",
                    return_value=["CPUExecutionProvider"],
                ),
                self.assertRaises(RuntimeError),
            ):
                ocr.warmup_ocr()

            # Mid-inference CUDA OOM retries once on CPU under DG_DEVICE=auto
            ocr.reset_runtime()

            def _oom_gpu(_arr):
                raise RuntimeError("CUDA out of memory")

            def _ok_cpu(_arr):
                return type("R", (), {"txts": ("STK 0010000000355 VCB",)})()

            with (
                patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
                patch("onnxruntime.get_available_providers", return_value=["CUDAExecutionProvider", "CPUExecutionProvider"]),
                patch(
                    "app.ocr._build_rapidocr",
                    side_effect=[
                        (
                            _oom_gpu,
                            {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                            {"det": {"arena_extend_strategy": "kSameAsRequested", "cudnn_conv_use_max_workspace": "0"}},
                            4,
                        ),
                        (
                            _ok_cpu,
                            {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                            {},
                            4,
                        ),
                    ],
                ),
            ):
                res = ocr.recognize_rapidocr(png)
                self.assertEqual(res, "STK 0010000000355 VCB")
                self.assertEqual(ocr.runtime_status()["active_device"], "cpu")

            # Concurrency check on fake CPU engine
            ocr.reset_runtime()
            with (
                patch.dict(os.environ, {"DG_OCR_DEVICE": "cpu", "DG_OCR_BATCH_SIZE": "4"}),
                patch(
                    "app.ocr._build_rapidocr",
                    return_value=(
                        _ok_cpu,
                        {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                        {},
                        4,
                    ),
                ),
            ):
                with ThreadPoolExecutor(max_workers=4) as pool:
                    outs = list(pool.map(lambda _i: ocr.recognize_rapidocr(png), range(8)))
                self.assertEqual(outs, ["STK 0010000000355 VCB"] * 8)

            # Independent embedding device defaults to CPU even when DG_DEVICE=auto
            from app import embeddings

            with patch.dict(os.environ, {"DG_DEVICE": "auto"}, clear=False):
                os.environ.pop("DG_EMBEDDING_DEVICE", None)
                self.assertEqual(embeddings._target_device(), "cpu")
                self.assertEqual(ocr.requested_batch_size(), 4)
        finally:
            ocr.reset_runtime()
