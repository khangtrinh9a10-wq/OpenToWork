"""Regression tests for DonateGuard VN MVP P0 requirements."""

from __future__ import annotations

import gc
import importlib.util
import io
import json
import os
import sys
import tarfile
import tempfile
import threading
import unittest
import weakref
import zipfile
from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import MagicMock, patch

import numpy as np
import qrcode
from fastapi.testclient import TestClient
from onnxruntime.capi import onnxruntime_pybind11_state as ort_capi
from PIL import Image, ImageDraw, ImageFont
from rapidocr.inference_engine.onnxruntime.main import ONNXRuntimeError

from app import article_store, db_store, discovery, embeddings, engine, ocr, similarity
from app.main import app
from tests.test_upgrades import build_vietqr_payload, synthetic_png


class Stage1E5ResilienceTests(unittest.TestCase):
    def setUp(self):
        embeddings.reset_state()

    def tearDown(self):
        embeddings.reset_state()

    def test_check_returns_200_and_skips_second_embed_on_query_error(self):
        client = TestClient(app)
        yagi_text = (
            "Ủng hộ đồng bào bị thiệt hại do bão Yagi năm 2024 qua MTTQ Việt Nam. "
            "STK 0011001932418 Vietcombank"
        )
        for exc_cls in (OSError, RuntimeError):
            with (
                self.subTest(exc=exc_cls.__name__),
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(
                    os.environ,
                    {"DG_ENABLE_EMBEDDINGS_IN_TESTS": "1", "DATABASE_URL": ""},
                ),
                patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
                patch(
                    "app.embeddings.embed_query",
                    side_effect=exc_cls("simulated model failure"),
                ) as embed_q_mock,
            ):
                resp = client.post("/v1/check", data={"text": yagi_text})
                self.assertEqual(resp.status_code, 200)
                body = resp.json()
                self.assertEqual(body["status"], "MATCH")
                self.assertEqual(body["text_accounts"], [["Vietcombank", "0011001932418"]])
                self.assertEqual(embed_q_mock.call_count, 1)
                if body["similarity"] is not None:
                    self.assertEqual(body["similarity"]["method"], "word_pair_v1")
                    self.assertIsNone(body["similarity"].get("semantic_percent"))

    def test_check_returns_200_and_falls_back_to_lexical_on_passage_error(self):
        client = TestClient(app)
        hope_text = (
            "Quỹ Hy vọng Ánh sáng học đường tiếp nhận ủng hộ xây điểm trường vùng cao. "
            "STK 73007300602 TPBank"
        )
        fake_vec = np.ones(384, dtype=np.float32)
        for exc_cls in (RuntimeError, OSError):
            with (
                self.subTest(exc=exc_cls.__name__),
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(
                    os.environ,
                    {"DG_ENABLE_EMBEDDINGS_IN_TESTS": "1", "DATABASE_URL": ""},
                ),
                patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
                patch("app.embeddings.embed_query", return_value=fake_vec) as embed_q_mock,
                patch(
                    "app.embeddings.embed_passages",
                    side_effect=exc_cls("passage encode failure"),
                ) as embed_p_mock,
            ):
                resp = client.post("/v1/check", data={"text": hope_text})
                self.assertEqual(resp.status_code, 200)
                body = resp.json()
                self.assertEqual(body["status"], "MATCH")
                self.assertEqual(embed_q_mock.call_count, 1)
                self.assertEqual(embed_p_mock.call_count, 1)
                if body["similarity"] is not None:
                    self.assertEqual(body["similarity"]["method"], "word_pair_v1")

    def test_short_query_or_empty_passages_do_not_call_embed_query(self):
        client = TestClient(app)
        with (
            patch.dict(os.environ, {"DG_ENABLE_EMBEDDINGS_IN_TESTS": "1", "DATABASE_URL": ""}),
            patch("app.embeddings.embed_query") as embed_q_mock,
        ):
            resp = client.post("/v1/check", data={"text": "STK 2022 MB"})
            self.assertEqual(resp.status_code, 200)
            embed_q_mock.assert_not_called()

        with (
            patch.dict(os.environ, {"DG_ENABLE_EMBEDDINGS_IN_TESTS": "1"}),
            patch("app.embeddings.embed_query") as embed_q_mock,
        ):
            res = similarity.closest(
                "Một câu đủ dài để kiểm tra tài liệu rỗng không gọi model",
                [{"url": "https://example.org/a", "title": "A", "signature": []}],
            )
            self.assertIsNone(res)
            embed_q_mock.assert_not_called()

    def test_offline_flags_block_remote_hub_and_mirror_download(self):
        for flag in ("HF_HUB_OFFLINE", "TRANSFORMERS_OFFLINE", "DG_OFFLINE"):
            embeddings.reset_state()
            with (
                self.subTest(flag=flag),
                patch.dict(os.environ, {flag: "1"}),
                patch(
                    "sentence_transformers.SentenceTransformer",
                    side_effect=OSError("missing local cache"),
                ) as st_mock,
                patch("app.embeddings.download_from_mirror") as mirror_mock,
            ):
                with self.assertRaises(OSError):
                    embeddings.get_model()
                st_mock.assert_called_once()
                self.assertTrue(st_mock.call_args.kwargs.get("local_files_only"))
                mirror_mock.assert_not_called()

    def test_concurrent_load_failure_and_cooldown_prevent_storms(self):
        # 1) Offline flags must block hub fallback and mirror download completely.
        for flag in ("DG_OFFLINE", "HF_HUB_OFFLINE"):
            embeddings.reset_state()
            off_calls = 0

            def offline_failing_st(*_args, **_kwargs):
                nonlocal off_calls
                off_calls += 1
                raise OSError("missing local cache")

            clean_env = {
                k: v
                for k, v in os.environ.items()
                if k not in {"HF_HUB_OFFLINE", "TRANSFORMERS_OFFLINE", "DG_OFFLINE"}
            }
            clean_env[flag] = "1"
            clean_env["DG_EMBEDDING_RETRY_COOLDOWN_S"] = "60"
            with (
                self.subTest(offline_flag=flag),
                patch.dict(os.environ, clean_env, clear=True),
                patch("sentence_transformers.SentenceTransformer", side_effect=offline_failing_st),
                patch("app.embeddings.download_from_mirror") as mirror_mock,
            ):
                with self.assertRaises(OSError):
                    embeddings.get_model()
                self.assertEqual(off_calls, 1)
                mirror_mock.assert_not_called()

        # 2) Simulated-online failure with offline flags cleared must call mirror once and set cooldown.
        embeddings.reset_state()
        barrier = threading.Barrier(4)
        load_calls = 0
        count_lock = threading.Lock()

        def failing_st(*_args, **_kwargs):
            nonlocal load_calls
            with count_lock:
                load_calls += 1
            raise OSError("network down")

        online_env = {
            k: v
            for k, v in os.environ.items()
            if k not in {"HF_HUB_OFFLINE", "TRANSFORMERS_OFFLINE", "DG_OFFLINE"}
        }
        online_env["DG_EMBEDDING_RETRY_COOLDOWN_S"] = "60"
        with (
            patch.dict(os.environ, online_env, clear=True),
            patch("sentence_transformers.SentenceTransformer", side_effect=failing_st),
            patch("app.embeddings.download_from_mirror", side_effect=OSError("mirror down")) as mirror_mock,
        ):
            def worker(_i):
                barrier.wait(timeout=5)
                try:
                    embeddings.get_model()
                except OSError:
                    return "err"
                return "ok"

            with ThreadPoolExecutor(max_workers=4) as pool:
                outcomes = list(pool.map(worker, range(4)))
            self.assertEqual(outcomes, ["err"] * 4)
            # Inside lock, first thread fails and sets cooldown; remaining 3 fast-fail.
            self.assertEqual(mirror_mock.call_count, 1)
            self.assertEqual(load_calls, 2)  # local_files_only + hub fallback once

            # Subsequent call during cooldown must not retry download.
            with self.assertRaises(OSError):
                embeddings.get_model()
            self.assertEqual(mirror_mock.call_count, 1)

    def test_healthy_real_e5_returns_real_score_for_valid_passage(self):
        refs = [
            {
                "url": "https://quyhyvong.com/ung-ho",
                "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
                "campaign_id": "hope",
                "checked": "2026-12-12",
                "signature": [],
                "normalized_content": "Quỹ Hy vọng Ánh sáng học đường xây dựng điểm trường cho học sinh vùng cao",
            }
        ]
        with patch.dict(os.environ, {"DG_ENABLE_EMBEDDINGS_IN_TESTS": "1"}):
            res = similarity.closest(
                "Đóng góp xây dựng trường học mới cho trẻ em miền núi cùng Quỹ Hy vọng",
                refs,
            )
        self.assertIsNotNone(res)
        self.assertEqual(res["method"], "multilingual_e5_small_v1")
        self.assertGreaterEqual(res["percent"], 79.0)


class Stage2E5ProvenanceAndCampaignTests(unittest.TestCase):
    @staticmethod
    def _synthetic_mb_stk() -> str:
        # Build non-fixture account dynamically so no user STK is hardcoded.
        return "".join(str((i * 3 + 7) % 10) for i in range(10))

    def setUp(self):
        embeddings.reset_state()

    def tearDown(self):
        embeddings.reset_state()

    def test_lexical_doc_a_never_receives_semantic_score_from_doc_b(self):
        doc_a_text = (
            "Ủng hộ chương trình xây cầu dân sinh vùng sâu với sự đồng hành "
            "của cộng đồng địa phương và đoàn thanh niên tình nguyện"
        )
        doc_b_text = (
            "Quỹ Hy vọng Ánh sáng học đường xây dựng điểm trường mới cho học sinh vùng cao"
        )
        doc_a = {
            "url": "https://redcross.org.vn/xay-cau-dan-sinh.html",
            "title": "Xây cầu dân sinh",
            "campaign_id": "bridge_a",
            "checked": "2026-12-12",
            "signature": similarity.signature(doc_a_text),
            "normalized_content": doc_a_text,
        }
        doc_b = {
            "url": "https://quyhyvong.com/ung-ho",
            "title": "Quỹ Hy vọng · Hướng dẫn đóng góp",
            "campaign_id": "hope",
            "checked": "2026-12-12",
            "signature": [],
            "normalized_content": doc_b_text,
        }
        with patch(
            "app.similarity.embeddings.semantic_scores",
            return_value=[(92.5, doc_b), (58.0, doc_a)],
        ):
            res = similarity.closest(doc_a_text, [doc_a, doc_b], use_semantic=True)
        self.assertIsNotNone(res)
        self.assertEqual(res["url"], doc_a["url"])
        self.assertEqual(res["campaign_id"], "bridge_a")
        if res["method"] == "hybrid_word_pair_e5_v1":
            self.assertEqual(res["semantic_percent"], 58.0)
        else:
            self.assertEqual(res["method"], "word_pair_v1")
            self.assertIsNone(res.get("semantic_percent"))

    def test_unrelated_posts_stay_unverified_with_e5_on_and_off(self):
        client = TestClient(app)
        fake_stk = self._synthetic_mb_stk()
        unrelated_posts = [
            f"Mọi người chung tay giúp gia đình em sau vụ cháy nhà ở Đà Nẵng. STK {fake_stk} MB",
            f"Xin quyên góp sách vở cho các em học sinh miền núi. STK {fake_stk} MB",
            f"Kêu gọi mạnh thường quân hỗ trợ chi phí mổ tim cho cháu bé ở Nghệ An. STK {fake_stk} MB",
            f"Nhóm tình nguyện xã mình gom mì tôm và áo phao giúp bà con xóm dưới bị ngập. STK {fake_stk} MB",
            f"Quyên góp tiền mua thức ăn và tiêm phòng cho trạm cứu hộ chó mèo bị bỏ rơi. STK {fake_stk} MB",
        ]
        for e5_flag in ("0", "1"):
            env_patch = {"DATABASE_URL": ""}
            if e5_flag == "1":
                env_patch["DG_ENABLE_EMBEDDINGS_IN_TESTS"] = "1"
            else:
                env_patch["DG_DISABLE_EMBEDDINGS"] = "1"
            with (
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(os.environ, env_patch),
                patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            ):
                for post in unrelated_posts:
                    with self.subTest(e5=e5_flag, post=post[:38]):
                        resp = client.post("/v1/check", data={"text": post})
                        self.assertEqual(resp.status_code, 200)
                        body = resp.json()
                        self.assertEqual(body["status"], "UNVERIFIED", body)
                        self.assertIsNone(body["campaign"], body)
                        self.assertFalse(body["bank_mismatch"])

    def test_high_similarity_without_anchors_stays_review_never_match_or_different(self):
        client = TestClient(app)
        cuba_ref = next(c for c in engine.CAMPAIGNS if c["id"] == "cuba")
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch(
                "app.main.closest",
                return_value={
                    "percent": 88.0,
                    "url": cuba_ref["source"],
                    "title": cuba_ref["title"],
                    "campaign_id": "cuba",
                    "method": "word_pair_v1",
                    "checked": "2026-12-12",
                },
            ),
        ):
            # Missing campaign anchors, uses different account -> MUST be REVIEW, never DIFFERENT
            resp = client.post(
                "/v1/check",
                data={"text": f"Bài viết chia sẻ chung về hoạt động thiện nguyện quốc tế STK {self._synthetic_mb_stk()} MB"},
            )
            self.assertEqual(resp.status_code, 200)
            body = resp.json()
            self.assertEqual(body["status"], "REVIEW")
            self.assertFalse(body["bank_mismatch"])

            # Missing campaign anchors, uses listed account -> still REVIEW (not MATCH)
            resp2 = client.post(
                "/v1/check",
                data={"text": "Bài viết chia sẻ chung về hoạt động thiện nguyện quốc tế STK 2022 MB"},
            )
            self.assertEqual(resp2.status_code, 200)
            self.assertEqual(resp2.json()["status"], "REVIEW")

    def test_positive_controls_real_campaigns_and_whitelists(self):
        client = TestClient(app)
        fake_stk = self._synthetic_mb_stk()
        db_snapshot = {
            "campaigns": [],
            "whitelist_pairs": {
                ("970436", "0011001932418"): {
                    "organization_id": "MTTQ_VN",
                    "organization_name": "Ủy ban Trung ương MTTQ Việt Nam",
                    "bank_bin": "970436",
                    "bank_name": "Vietcombank",
                    "normalized_stk": "0011001932418",
                    "account_holder": "BAN CUU TRO TW",
                    "source_url": "https://mattran.org.vn",
                },
                ("970418", "1200979797"): {
                    "organization_id": "MTTQ_VN",
                    "organization_name": "Ủy ban Trung ương MTTQ Việt Nam",
                    "bank_bin": "970418",
                    "bank_name": "BIDV",
                    "normalized_stk": "1200979797",
                    "account_holder": "BAN CUU TRO TW",
                    "source_url": "https://mattran.org.vn",
                },
            },
            "whitelist_by_stk": {
                "0011001932418": [
                    {"organization_id": "MTTQ_VN", "bank_bin": "970436", "normalized_stk": "0011001932418"}
                ],
                "1200979797": [
                    {"organization_id": "MTTQ_VN", "bank_bin": "970418", "normalized_stk": "1200979797"}
                ],
            },
        }
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.db_store.load_snapshot", return_value=db_snapshot),
        ):
            # 1. Valid campaign + valid leading-zero STK -> MATCH
            r_ok = client.post(
                "/v1/check",
                data={"text": "Bão Yagi 2024 MTTQ Việt Nam STK 0011001932418 Vietcombank"},
            ).json()
            self.assertEqual(r_ok["status"], "MATCH")

            # 2. Valid campaign + wrong STK -> DIFFERENT
            r_diff = client.post(
                "/v1/check",
                data={"text": f"Bão Yagi 2024 MTTQ Việt Nam STK {fake_stk} MB"},
            ).json()
            self.assertEqual(r_diff["status"], "DIFFERENT")

            # 3. Same STK, wrong BIN -> DIFFERENT + bank_mismatch
            r_bin = client.post(
                "/v1/check",
                data={"text": "Bão Yagi 2024 MTTQ Việt Nam STK 0011001932418 MB"},
            ).json()
            self.assertEqual(r_bin["status"], "DIFFERENT")
            self.assertTrue(r_bin["bank_mismatch"])

            # 4. Real QR-text conflict on campaign
            qr_payload = build_vietqr_payload("970422", fake_stk).decode("ascii")
            r_conf = client.post(
                "/v1/check",
                data={
                    "text": "Quỹ Hy vọng Ánh sáng học đường STK 73007300602 TPBank",
                    "qr_raw_payload": qr_payload,
                },
            ).json()
            self.assertIn(r_conf["status"], {"DIFFERENT", "CONFLICT"})
            self.assertEqual(r_conf["qr_status"], "NOT_LISTED")

            # 5. Approved multi-account whitelist org without campaign anchors -> MATCH
            r_wl = client.post(
                "/v1/check",
                data={"text": "STK 0011001932418 VCB và STK 1200979797 BIDV"},
            ).json()
            self.assertEqual(r_wl["status"], "MATCH")

            # 6. Whitelist same STK wrong BIN even with extra account -> DIFFERENT + bank_mismatch
            r_wl_bin = client.post(
                "/v1/check",
                data={"text": f"STK 0011001932418 MB và STK {fake_stk} ACB"},
            ).json()
            self.assertEqual(r_wl_bin["status"], "DIFFERENT")
            self.assertTrue(r_wl_bin["bank_mismatch"])


class Stage3OcrRecoveryAndDegradedTests(unittest.TestCase):
    def setUp(self):
        ocr.reset_runtime()

    def tearDown(self):
        ocr.reset_runtime()

    def test_auto_init_and_inference_fall_back_on_real_ort_and_rapidocr_errors(self):
        png = synthetic_png()
        error_instances = [
            RuntimeError("cuda runtime failure"),
            ONNXRuntimeError("rapidocr onnx wrapper error"),
            ort_capi.Fail("onnxruntime C++ Fail"),
        ]
        for err in error_instances:
            with self.subTest(phase="init", err=type(err).__name__):
                ocr.reset_runtime()
                cpu_calls = 0

                def fake_cpu(_arr):
                    nonlocal cpu_calls
                    cpu_calls += 1
                    return type("R", (), {"txts": ("STK 4338 MB",)})()

                with (
                    patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
                    patch(
                        "onnxruntime.get_available_providers",
                        return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
                    ),
                    patch(
                        "app.ocr._build_rapidocr",
                        side_effect=[
                            err,
                            (
                                fake_cpu,
                                {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                                {},
                                4,
                            ),
                        ],
                    ),
                ):
                    txt = ocr.recognize_rapidocr(png)
                self.assertEqual(txt, "STK 4338 MB")
                self.assertEqual(cpu_calls, 1)
                self.assertEqual(ocr.runtime_status()["active_device"], "cpu")

            with self.subTest(phase="infer", err=type(err).__name__):
                ocr.reset_runtime()
                cpu_calls = 0

                def failing_gpu(_arr, _err=err):
                    raise _err

                def ok_cpu(_arr):
                    nonlocal cpu_calls
                    cpu_calls += 1
                    return type("R", (), {"txts": ("STK 0010000000355 VCB",)})()

                with (
                    patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
                    patch(
                        "onnxruntime.get_available_providers",
                        return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
                    ),
                    patch(
                        "app.ocr._build_rapidocr",
                        side_effect=[
                            (
                                failing_gpu,
                                {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                                {},
                                4,
                            ),
                            (
                                ok_cpu,
                                {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                                {},
                                4,
                            ),
                        ],
                    ),
                ):
                    txt = ocr.recognize_rapidocr(png)
                self.assertEqual(txt, "STK 0010000000355 VCB")
                self.assertEqual(cpu_calls, 1)
                self.assertEqual(ocr.runtime_status()["active_device"], "cpu")

    def test_concurrent_cuda_failures_build_cpu_engine_only_once(self):
        png = synthetic_png()
        barrier = threading.Barrier(6)
        build_calls = {"cuda": 0, "cpu": 0}
        build_lock = threading.Lock()
        orig_open = ocr._open_normalized_image

        def synced_open(blob, image=None):
            res = orig_open(blob, image)
            barrier.wait(timeout=5)
            return res

        def failing_gpu(_arr):
            raise ort_capi.Fail("concurrent CUDA failure")

        def ok_cpu(_arr):
            return type("R", (), {"txts": ("STK 4338 MB",)})()

        def fake_build(*, use_cuda: bool):
            with build_lock:
                build_calls["cuda" if use_cuda else "cpu"] += 1
            if use_cuda:
                return (
                    failing_gpu,
                    {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                    {},
                    4,
                )
            return (
                ok_cpu,
                {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                {},
                4,
            )

        with (
            patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
            patch(
                "onnxruntime.get_available_providers",
                return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
            ),
            patch("app.ocr._build_rapidocr", side_effect=fake_build),
            patch("app.ocr._open_normalized_image", side_effect=synced_open),
        ):
            ocr.warmup_ocr()
            with ThreadPoolExecutor(max_workers=6) as pool:
                results = list(pool.map(lambda _i: ocr.recognize_rapidocr(png), range(6)))

        self.assertEqual(results, ["STK 4338 MB"] * 6)
        self.assertEqual(build_calls["cuda"], 1)
        self.assertEqual(build_calls["cpu"], 1)
        self.assertEqual(ocr.runtime_status()["active_device"], "cpu")

    def test_cpu_mode_skips_cuda_and_forced_cuda_raises_usefully(self):
        with (
            patch.dict(os.environ, {"DG_OCR_DEVICE": "cpu", "DG_DEVICE": "cuda"}),
            patch("app.ocr.preload_cuda_dlls") as preload_mock,
            patch(
                "app.ocr._build_rapidocr",
                return_value=(
                    lambda _arr: type("R", (), {"txts": ("STK 2022 MB",)})(),
                    {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                    {},
                    4,
                ),
            ) as build_mock,
        ):
            st = ocr.warmup_ocr()
        self.assertEqual(st["active_device"], "cpu")
        preload_mock.assert_not_called()
        build_mock.assert_called_once_with(use_cuda=False)

        ocr.reset_runtime()
        png = synthetic_png()
        with (
            patch.dict(os.environ, {"DG_OCR_DEVICE": "cuda"}),
            patch(
                "onnxruntime.get_available_providers",
                return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
            ),
            patch(
                "app.ocr._build_rapidocr",
                return_value=(
                    lambda _arr: (_ for _ in ()).throw(ort_capi.Fail("cuDNN error")),
                    {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                    {},
                    4,
                ),
            ),
            self.assertRaises(ort_capi.Fail),
        ):
            ocr.recognize_rapidocr(png)

    def test_degraded_startup_with_real_lifespan_serves_text_and_qr(self):
        qr_png = build_vietqr_payload("970422", "2022")

        qr = qrcode.QRCode(border=2, box_size=4)
        qr.add_data(qr_png.decode("ascii"))
        qr.make(fit=True)
        buf = io.BytesIO()
        qr.make_image(fill_color="black", back_color="white").convert("RGB").save(buf, format="PNG")
        qr_bytes = buf.getvalue()

        with (
            patch.dict(
                os.environ,
                {
                    "DG_FORCE_LIFESPAN_WARMUP": "1",
                    "DG_OCR_DEVICE": "auto",
                    "DG_DEVICE": "auto",
                    "DG_DISABLE_EMBEDDINGS": "1",
                    "DATABASE_URL": "",
                },
            ),
            patch("app.ocr.recognize", return_value=None),
            patch("app.ocr._build_rapidocr", side_effect=RuntimeError("no rapidocr models")),
            TestClient(app) as client,
        ):
            self.assertEqual(client.get("/health").status_code, 200)
            ready_resp = client.get("/ready")
            self.assertEqual(ready_resp.status_code, 503)
            ready_body = ready_resp.json()
            self.assertEqual(ready_body["status"], "degraded")
            self.assertFalse(ready_body["ocr"]["ready"])

            # Text + QR still works when OCR unavailable
            ext_resp = client.post(
                "/v1/extract",
                files=[("images", ("qr.png", qr_bytes, "image/png"))],
            )
            self.assertEqual(ext_resp.status_code, 200)
            ext_body = ext_resp.json()
            self.assertEqual(len(ext_body["qr_results"]), 1)
            self.assertIn("OCR chưa sẵn sàng", " ".join(ext_body["warnings"]))

            chk_resp = client.post(
                "/v1/check",
                data={"text": "Ủng hộ Cuba qua Hội Chữ thập đỏ. STK 2022 MB"},
            )
            self.assertEqual(chk_resp.status_code, 200)
            self.assertEqual(chk_resp.json()["status"], "MATCH")

        # Strict mode or forced cuda must fail lifespan startup when OCR fails.
        ocr.reset_runtime()
        with (
            patch.dict(
                os.environ,
                {
                    "DG_FORCE_LIFESPAN_WARMUP": "1",
                    "DG_STRICT_OCR_STARTUP": "1",
                    "DG_OCR_DEVICE": "auto",
                },
            ),
            patch("app.ocr._build_rapidocr", side_effect=RuntimeError("no rapidocr models")),
            self.assertRaises(RuntimeError),
            TestClient(app),
        ):
            pass


class Stage4ExtractionAndMultiQrTests(unittest.TestCase):
    @staticmethod
    def _qr_png(payload: bytes) -> bytes:
        qr = qrcode.QRCode(border=2, box_size=4)
        qr.add_data(payload.decode("ascii"))
        qr.make(fit=True)
        buf = io.BytesIO()
        qr.make_image(fill_color="black", back_color="white").convert("RGB").save(buf, format="PNG")
        return buf.getvalue()

    @staticmethod
    def _multi_qr_composite(payloads: list[bytes]) -> bytes:
        qrs = []
        for p in payloads:
            qr = qrcode.QRCode(border=2, box_size=4)
            qr.add_data(p.decode("ascii"))
            qr.make(fit=True)
            qrs.append(qr.make_image(fill_color="black", back_color="white").convert("RGB"))
        w = sum(im.width for im in qrs) + 20 * (len(qrs) + 1)
        h = max(im.height for im in qrs) + 40
        canvas = Image.new("RGB", (w, h), "white")
        x = 20
        for im in qrs:
            canvas.paste(im, (x, 20))
            x += im.width + 20
        buf = io.BytesIO()
        canvas.save(buf, format="PNG")
        return buf.getvalue()

    def test_quan_doi_2025_and_noise_do_not_extract_stk(self):
        non_accounts = [
            "Quân đội 2025",
            "Kỷ niệm Quân đội 2025 nhân dân Việt Nam",
            "Ủng hộ 500.000 VNĐ cho bà con vùng lũ năm 2025",
            "Quyên góp 10 triệu đồng trong tháng 8 năm 2025",
            "Liên hệ hotline: 0901234567 hoặc Zalo 0912345678",
            "Ngày 13/08/2025 tại Hà Nội",
        ]
        for text in non_accounts:
            with self.subTest(text=text):
                self.assertEqual(engine.extract(text), [])

    def test_multiline_bank_pairs_never_swap(self):
        cases = [
            ("0011001932418 VCB\n2022 MB", [("Vietcombank", "0011001932418"), ("MB", "2022")]),
            ("0011001932418 MB\n2022 VCB", [("MB", "0011001932418"), ("Vietcombank", "2022")]),
            ("STK 0011001932418\nVCB\nSTK 2022\nMB", [("Vietcombank", "0011001932418"), ("MB", "2022")]),
            ("0011001932418\nMB 2022", [("MB", "2022")]),
            ("STK 0011001932418\nMB 2022", [("", "0011001932418"), ("MB", "2022")]),
            ("VCB 0011001932418\nMB 2022", [("Vietcombank", "0011001932418"), ("MB", "2022")]),
        ]
        for text, expected in cases:
            with self.subTest(text=text):
                self.assertEqual(engine.extract(text), expected)

    def test_saigonbank_currency_labels_leading_zeros_short_and_separators(self):
        cases = [
            (
                "Số tài khoản (VNĐ): 000870406001484 Saigonbank",
                [("Saigonbank", "000870406001484")],
            ),
            (
                "STK: 000870406001484 (USD) - Ngân hàng TMCP Sài Gòn Công Thương (Saigonbank)",
                [("Saigonbank", "000870406001484")],
            ),
            (
                "STK: 0011-00-1932418 Vietcombank",
                [("Vietcombank", "0011001932418")],
            ),
            (
                "STK: 0011 00 1932418 VCB và STK: 2022 MB",
                [("Vietcombank", "0011001932418"), ("MB", "2022")],
            ),
            (
                "2. TÀI KHOÀN TẠI VIETCOMBANK\n2.1. Tài khoản VND\nTên TK: Ban Cứu trợ\nSố Tài khoản: 0011.00.1932418\nTại Sở giao dịch Ngân hàng TMCP Ngoi thương Việt Nam.",
                [("Vietcombank", "0011001932418")],
            ),
        ]
        for text, expected in cases:
            with self.subTest(text=text):
                self.assertEqual(engine.extract(text), expected)

    def test_selective_tier2_ocr_fast_path_and_quality_trigger(self):
        png = synthetic_png()
        # Clean Tier-1 with complete account and no extra QRs skips Tier-2
        with (
            patch("app.ocr.recognize", return_value="STK 0011001932418 Vietcombank"),
            patch("app.ocr.recognize_rapidocr") as tier2_mock,
        ):
            out = ocr.recognize_with_fallback(png, require_account=True, qr_count=1)
        self.assertEqual(out, "STK 0011001932418 Vietcombank")
        tier2_mock.assert_not_called()

        # Garbled Tier-1 (missing bank or fewer complete pairs than qr_count) triggers Tier-2
        # and returns cleaner Tier-2 without concatenating broken Tier-1 fragments.
        garbled_t1 = "Số tài khoản: CTI111\nSố Tài khoản: 0011.00.1932418\nSố Tài khoản: 001.1.37,193253.8"
        clean_t2 = (
            "1. TÀI KHOÀN VND TẠI VIETINBANK\nSố tài khoản: CT1111\n"
            "2. TÀI KHOÀN TẠI VIETCOMBANK\nSố Tài khoản: 0011.00.1932418"
        )
        with (
            patch("app.ocr.recognize", return_value=garbled_t1),
            patch("app.ocr.recognize_rapidocr", return_value=clean_t2) as tier2_mock,
        ):
            out = ocr.recognize_with_fallback(png, require_account=True, qr_count=2)
        tier2_mock.assert_called_once()
        self.assertEqual(out, clean_t2)

    def test_multi_qr_partial_ocr_not_conflict_but_real_conflict_preserved(self):
        client = TestClient(app)
        qr_yagi_vcb = build_vietqr_payload("970436", "0011001932418")
        qr_yagi_bidv = build_vietqr_payload("970418", "1200979797")
        qr_yagi_ctg = build_vietqr_payload("970415", "111602391111")
        multi_img = self._multi_qr_composite([qr_yagi_vcb, qr_yagi_bidv, qr_yagi_ctg])

        # 1. Image with 3 QRs where OCR reads only 2 of the 3 valid accounts (no typed text) -> NOT CONFLICT
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch(
                "app.main.recognize_with_fallback",
                return_value=(
                    "Bão Yagi 2024 MTTQ Việt Nam\n"
                    "STK 0011001932418 Vietcombank\n"
                    "STK 1200979797 BIDV"
                ),
            ),
        ):
            resp = client.post(
                "/v1/check",
                files={"image": ("multi.png", multi_img, "image/png")},
            )
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertNotEqual(body["status"], "CONFLICT")
        self.assertEqual(body["status"], "MATCH")
        self.assertEqual(body["qr_status"], "LISTED")

        # 2. Single-account image text clearly contradicting QR -> MUST remain CONFLICT
        single_qr_img = self._qr_png(build_vietqr_payload("970422", "9999888877"))
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch(
                "app.main.recognize_with_fallback",
                return_value="Chung tay hỗ trợ đồng bào miền Trung STK 0011001932418 Vietcombank",
            ),
        ):
            resp2 = client.post(
                "/v1/check",
                files={"image": ("conflict.png", single_qr_img, "image/png")},
            )
        self.assertEqual(resp2.status_code, 200)
        self.assertEqual(resp2.json()["status"], "CONFLICT")
        self.assertEqual(resp2.json()["qr_status"], "CONFLICT")

        # 3. Two separate images in /v1/extract must not cross-bleed bank onto another image's STK
        img1 = synthetic_png()
        img2 = synthetic_png()
        with patch(
            "app.main.recognize_with_fallback",
            side_effect=["STK 0011001932418", "Ngân hàng MB"],
        ):
            ext = client.post(
                "/v1/extract",
                data={"need_ocr": "true"},
                files=[
                    ("images", ("a.png", img1, "image/png")),
                    ("images", ("b.png", img2, "image/png")),
                ],
            )
        self.assertEqual(ext.status_code, 200)
        self.assertEqual(
            ext.json()["text_stks"],
            [{"bank_bin": None, "bank_name": None, "normalized_stk": "0011001932418"}],
        )

    def test_synthetic_multi_account_graphic_precision_and_recall(self):
        # Build a clean synthetic poster with 2 labeled accounts + 2 matching VietQRs
        p1 = build_vietqr_payload("970436", "0011001932418")
        p2 = build_vietqr_payload("970422", "2022")
        qrs = []
        for payload in (p1, p2):
            qr = qrcode.QRCode(border=2, box_size=4)
            qr.add_data(payload.decode("ascii"))
            qr.make(fit=True)
            qrs.append(qr.make_image(fill_color="black", back_color="white").convert("RGB"))

        poster = Image.new("RGB", (920, 460), "white")
        draw = ImageDraw.Draw(poster)
        font_path = Path(r"C:\Windows\Fonts\arial.ttf")
        font = ImageFont.truetype(str(font_path), 28) if font_path.exists() else ImageFont.load_default()
        draw.text((30, 30), "THONG TIN TIEP NHAN UNG HO", fill="black", font=font)
        draw.text((30, 85), "1. STK: 0011001932418 - Vietcombank", fill="black", font=font)
        draw.text((30, 140), "2. STK: 2022 - MB Bank", fill="black", font=font)
        poster.paste(qrs[0], (40, 210))
        poster.paste(qrs[1], (260, 210))

        buf = io.BytesIO()
        poster.save(buf, format="PNG")
        blob = buf.getvalue()

        client = TestClient(app)
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
        ):
            ext = client.post("/v1/extract", files=[("images", ("poster.png", blob, "image/png"))])
        self.assertEqual(ext.status_code, 200)
        body = ext.json()
        expected = {("970436", "0011001932418"), ("970422", "2022")}
        got_qr = {(x["bank_bin"], x["normalized_stk"]) for x in body["qr_results"]}
        got_txt = {(x["bank_bin"], x["normalized_stk"]) for x in body["text_stks"]}
        self.assertEqual(got_qr, expected)
        self.assertEqual(got_txt, expected)


class Stage5LauncherAndEnvTests(unittest.TestCase):
    @staticmethod
    def _load_launcher():
        launcher_path = Path(__file__).resolve().parents[2] / "app.py"
        spec = importlib.util.spec_from_file_location("root_launcher_stage5", launcher_path)
        mod = importlib.util.module_from_spec(spec)
        assert spec.loader is not None
        sys.modules["root_launcher_stage5"] = mod
        spec.loader.exec_module(mod)
        return mod

    def test_dotenv_parsing_placeholders_ssl_and_inline_comments(self):
        launcher = self._load_launcher()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Include UTF-8 BOM, spaces, quoted #, URL-encoded password, sslmode=require,
            # placeholder SUPABASE_DB_*, and uncommented DG_DEVICE with inline comment.
            (root / ".env").write_text(
                "\ufeff"
                'DATABASE_URL = "postgresql://postgres.myref:p%40ss%23word@db.example:5432/postgres?sslmode=require"\n'
                "SUPABASE_DB_URL=jdbc:postgresql://aws-1-ap-northeast-1.pooler.supabase.com:5432/postgres?prepareThreshold=0\n"
                "SUPABASE_DB_USER=postgres.<project-ref>\n"
                "SUPABASE_DB_PASSWORD=<DB_PASSWORD>\n"
                "DG_DEVICE=auto            # auto | cpu | cuda\n"
                "GEMINI_API_KEY=\n",
                encoding="utf-8",
            )
            with (
                patch.object(launcher, "ROOT", root),
                patch.dict(os.environ, {}, clear=True),
            ):
                env = launcher.load_root_env()
            self.assertEqual(env["DG_DEVICE"], "auto")
            self.assertEqual(env["DG_OCR_DEVICE"], "auto")
            self.assertEqual(env["SUPABASE_DB_USER"], "postgres.myref")
            self.assertEqual(env["SUPABASE_DB_PASSWORD"], "p@ss#word")
            self.assertIn("db.example:5432/postgres", env["SUPABASE_DB_URL"])
            self.assertIn("sslmode=require", env["SUPABASE_DB_URL"])
            self.assertIn("prepareThreshold=0", env["SUPABASE_DB_URL"])

            # Valid explicit SUPABASE_DB_* must be preserved
            (root / ".env").write_text(
                'DATABASE_URL="postgresql://u1:p1@h1:5432/postgres?sslmode=require"\n'
                "SUPABASE_DB_URL=jdbc:postgresql://custom-host:6543/mydb?prepareThreshold=0\n"
                "SUPABASE_DB_USER=custom_user\n"
                "SUPABASE_DB_PASSWORD=custom_secret\n",
                encoding="utf-8",
            )
            with (
                patch.object(launcher, "ROOT", root),
                patch.dict(os.environ, {}, clear=True),
            ):
                env2 = launcher.load_root_env()
            self.assertEqual(
                env2["SUPABASE_DB_URL"],
                "jdbc:postgresql://custom-host:6543/mydb?prepareThreshold=0",
            )
            self.assertEqual(env2["SUPABASE_DB_USER"], "custom_user")
            self.assertEqual(env2["SUPABASE_DB_PASSWORD"], "custom_secret")

    def test_service_env_isolation_strips_secrets_from_frontend(self):
        launcher = self._load_launcher()
        parent = {
            "PATH": r"C:\Windows\System32",
            "SYSTEMROOT": r"C:\Windows",
            "DATABASE_URL": "postgresql://u:secret_db_pw@host:5432/db",
            "SUPABASE_DB_PASSWORD": "secret_db_pw",
            "IP_HASH_SALT": "secret_salt_val",
            "GEMINI_API_KEY": "secret_gemini_key",
            "NEXT_PUBLIC_API_BASE_URL": "http://localhost:8080",
        }
        fe_env = launcher._frontend_service_env(parent)
        for secret_key in (
            "DATABASE_URL",
            "SUPABASE_DB_URL",
            "SUPABASE_DB_USER",
            "SUPABASE_DB_PASSWORD",
            "IP_HASH_SALT",
            "GEMINI_API_KEY",
        ):
            self.assertNotIn(secret_key, fe_env)
        self.assertEqual(fe_env["SYSTEMROOT"], r"C:\Windows")
        self.assertEqual(fe_env["NEXT_PUBLIC_API_BASE_URL"], "http://localhost:8080")

    def test_safe_extract_archive_allows_internal_node_symlinks_and_blocks_escapes(self):
        launcher = self._load_launcher()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Valid Node 22.14.0-like tarball with internal relative symlinks
            good_tar = root / "node-v22.14.0-linux-x64.tar.gz"
            with tarfile.open(good_tar, "w:gz") as tf:
                cli_bytes = b"#!/usr/bin/env node\nconsole.log('npm');\n"
                ti = tarfile.TarInfo("node-v22.14.0-linux-x64/lib/node_modules/npm/bin/npm-cli.js")
                ti.size = len(cli_bytes)
                tf.addfile(ti, io.BytesIO(cli_bytes))

                for bin_name in ("npm", "npx", "corepack"):
                    sym = tarfile.TarInfo(f"node-v22.14.0-linux-x64/bin/{bin_name}")
                    sym.type = tarfile.SYMTYPE
                    sym.linkname = "../lib/node_modules/npm/bin/npm-cli.js"
                    tf.addfile(sym)

            dest_ok = root / "node_ok"
            launcher._safe_extract_archive(good_tar, dest_ok)
            self.assertTrue(
                (dest_ok / "node-v22.14.0-linux-x64/lib/node_modules/npm/bin/npm-cli.js").exists()
            )

            # Malicious escaping symlink in tar
            bad_tar = root / "evil-link.tar.gz"
            with tarfile.open(bad_tar, "w:gz") as tf:
                sym = tarfile.TarInfo("node-v22.14.0-linux-x64/bin/escape")
                sym.type = tarfile.SYMTYPE
                sym.linkname = "../../../etc/passwd"
                tf.addfile(sym)
            with self.assertRaises(ValueError):
                launcher._safe_extract_archive(bad_tar, root / "evil_tar_out")

            # Malicious absolute symlink in tar
            abs_tar = root / "evil-abs.tar.gz"
            with tarfile.open(abs_tar, "w:gz") as tf:
                sym = tarfile.TarInfo("bin/abs")
                sym.type = tarfile.SYMTYPE
                sym.linkname = "/etc/passwd"
                tf.addfile(sym)
            with self.assertRaises(ValueError):
                launcher._safe_extract_archive(abs_tar, root / "abs_tar_out")

            # Malicious traversal in zip
            bad_zip = root / "evil.zip"
            with zipfile.ZipFile(bad_zip, "w") as zf:
                zf.writestr("../../outside.txt", "boom")
            with self.assertRaises(ValueError):
                launcher._safe_extract_archive(bad_zip, root / "evil_zip_out")

    def test_venv_cpu_to_auto_failed_cuda_preserves_cpu_and_both_ort_repairs_gpu(self):
        launcher = self._load_launcher()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "space path"
            ai_dir = root / "ai"
            ai_dir.mkdir(parents=True)
            req = root / "requirements.txt"
            req.write_text("fastapi==0.168.0\n", encoding="utf-8")

            # 1) Create venv in CPU mode first, then switch to auto with failing CUDA download:
            #    must keep CPU onnxruntime untouched (never uninstall before download succeeds)
            #    and must NOT loop downloading on the next auto run.
            commands = []

            def fake_run_cpu_then_fail_cuda(cmd, **_kwargs):
                commands.append(cmd)
                if len(cmd) >= 3 and cmd[1:3] == ["-m", "venv"]:
                    py = launcher._venv_python(Path(cmd[3]))
                    py.parent.mkdir(parents=True, exist_ok=True)
                    py.write_text("", encoding="utf-8")
                    return type("P", (), {"returncode": 0, "stdout": "", "stderr": ""})()
                if "download" in cmd:
                    return type("P", (), {"returncode": 1, "stdout": "", "stderr": "network err"})()
                return type("P", (), {"returncode": 0, "stdout": "", "stderr": ""})()

            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", root / ".venv"),
                patch.object(launcher, "REQUIREMENTS_FILE", req),
                patch.object(launcher.subprocess, "run", side_effect=fake_run_cpu_then_fail_cuda),
                patch.object(
                    launcher,
                    "_inspect_venv_health",
                    return_value={"ok": True, "ort_cpu": "1.26.0", "ort_gpu": None},
                ),
                patch.object(launcher, "_run_pip_check", return_value=(True, "")),
                patch.object(
                    launcher,
                    "_probe_nvidia_gpu",
                    return_value={"present": True, "compatible": True},
                ),
            ):
                launcher.ensure_ai_python({"DG_DEVICE": "cpu", "DG_OCR_DEVICE": "cpu"})
                commands.clear()
                # Now switch cpu -> auto with failing CUDA download
                launcher.ensure_ai_python({"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"})
                # Must have tried download, and MUST NOT have uninstalled onnxruntime!
                self.assertTrue(any("download" in c for c in commands))
                self.assertFalse(any("uninstall" in c for c in commands))

                # Second auto run with same manifest must NOT repeat failed CUDA download
                commands.clear()
                launcher.ensure_ai_python({"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"})
                self.assertEqual(commands, [])

            # 2) Simulate user running `pip install -r requirements.txt` on a GPU venv
            #    resulting in both_ort=True -> must uninstall only onnxruntime and keep GPU!
            (root / ".venv" / ".dg_env_state.json").unlink(missing_ok=True)
            commands2 = []

            def fake_run_both_ort(cmd, **_kwargs):
                commands2.append(cmd)
                return type("P", (), {"returncode": 0, "stdout": "", "stderr": ""})()

            health_seq = iter(
                [
                    {"ok": False, "both_ort": True, "ort_cpu": "1.26.0", "ort_gpu": "1.26.0"},
                    {"ok": True, "both_ort": False, "ort_cpu": None, "ort_gpu": "1.26.0"},
                ]
            )
            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", root / ".venv"),
                patch.object(launcher, "REQUIREMENTS_FILE", req),
                patch.object(launcher.subprocess, "run", side_effect=fake_run_both_ort),
                patch.object(launcher, "_inspect_venv_health", side_effect=lambda *_a, **_k: next(health_seq)),
                patch.object(launcher, "_run_pip_check", return_value=(True, "")),
                patch.object(
                    launcher,
                    "_probe_nvidia_gpu",
                    return_value={"present": True, "compatible": True},
                ),
                patch.object(launcher, "_probe_cuda_ocr_subprocess", return_value=(True, None)),
            ):
                launcher.ensure_ai_python({"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"})
                uninstall_cmds = [c for c in commands2 if "uninstall" in c]
                self.assertTrue(uninstall_cmds)
                self.assertNotIn("onnxruntime-gpu", uninstall_cmds[0])
                self.assertIn("onnxruntime", uninstall_cmds[0])

    def test_doctor_exit_codes_and_wait_http_status_checks(self):
        launcher = self._load_launcher()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ai_dir = root / "ai"
            ai_dir.mkdir(parents=True)
            venv_dir = root / ".venv"

            # 1) Missing .venv -> run_doctor MUST return non-zero
            buf = io.StringIO()
            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", venv_dir),
                patch.object(launcher, "find_jdk25", return_value=None),
                patch.object(launcher, "find_node_dir", return_value=None),
                redirect_stdout(buf),
            ):
                rc_missing = launcher.run_doctor({"DG_DEVICE": "cpu", "DG_OCR_DEVICE": "cpu"})
            self.assertNotEqual(rc_missing, 0)
            rep_missing = json.loads(buf.getvalue())
            self.assertFalse(rep_missing["checks"]["required"]["root_venv_exists"])

            # 2) Valid .venv + ready OCR even without optional GEMINI_API_KEY -> exit 0
            py = launcher._venv_python(venv_dir)
            py.parent.mkdir(parents=True, exist_ok=True)
            py.write_text("", encoding="utf-8")
            fake_probe = type(
                "P",
                (),
                {
                    "returncode": 0,
                    "stdout": json.dumps(
                        {
                            "sys_prefix": str(venv_dir),
                            "ocr": {"ready": True, "active_device": "cpu"},
                            "e5_target": "cpu",
                        }
                    ),
                    "stderr": "",
                },
            )()
            buf2 = io.StringIO()
            with (
                patch.object(launcher, "ROOT", root),
                patch.object(launcher, "AI_DIR", ai_dir),
                patch.object(launcher, "ROOT_VENV", venv_dir),
                patch.object(launcher, "_inspect_venv_health", return_value={"ok": True, "both_ort": False}),
                patch.object(launcher, "_run_pip_check", return_value=(True, "")),
                patch.object(launcher.subprocess, "run", return_value=fake_probe),
                patch.object(launcher, "find_jdk25", return_value=None),
                patch.object(launcher, "find_node_dir", return_value=None),
                redirect_stdout(buf2),
            ):
                rc_ok = launcher.run_doctor({"DG_DEVICE": "cpu", "DG_OCR_DEVICE": "cpu"})
            self.assertEqual(rc_ok, 0)

            # 3) wait_http rejects degraded /ready JSON even if HTTP 200
            class FakeResp:
                status = 200
                def __enter__(self):
                    return self
                def __exit__(self, *_a):
                    return False
                def read(self):
                    return b'{"status": "degraded", "ocr": {"ready": false}}'

            fake_proc = type("Proc", (), {"poll": lambda self: None})()
            with (
                patch.object(launcher.urllib.request, "urlopen", return_value=FakeResp()),
                self.assertRaises(RuntimeError),
            ):
                launcher.wait_http(
                    "AI Worker",
                    "http://127.0.0.1:8000/ready",
                    2,
                    fake_proc,
                    validator=launcher._validate_ai_ready,
                )


class Stage6RegressionFixesTests(unittest.TestCase):
    _SAMPLE3_TEXT = (
        "Hưởng ứng chương trình 65 năm nghĩa tình Việt Nam – Cuba do Hội Chữ thập đỏ Việt Nam "
        "phát động. Ủng hộ trực tiếp qua Ngân hàng Quân đội (MB Bank), số tài khoản 2022."
    )

    @staticmethod
    def _banner_image(text: str) -> bytes:
        im = Image.new("RGB", (1120, 165), "white")
        draw = ImageDraw.Draw(im)
        font_path = Path(r"C:\Windows\Fonts\arial.ttf")
        font = ImageFont.truetype(str(font_path), 68) if font_path.exists() else ImageFont.load_default()
        draw.text((30, 42), text, fill="black", font=font)
        buf = io.BytesIO()
        im.save(buf, format="PNG")
        return buf.getvalue()

    @staticmethod
    def _qr_png(payload: bytes) -> bytes:
        qr = qrcode.QRCode(border=2, box_size=4)
        qr.add_data(payload.decode("ascii"))
        qr.make(fit=True)
        buf = io.BytesIO()
        qr.make_image(fill_color="black", back_color="white").convert("RGB").save(buf, format="PNG")
        return buf.getvalue()

    @staticmethod
    def _multi_qr_composite(payloads: list[bytes]) -> bytes:
        qrs = []
        for p in payloads:
            qr = qrcode.QRCode(border=2, box_size=4)
            qr.add_data(p.decode("ascii"))
            qr.make(fit=True)
            qrs.append(qr.make_image(fill_color="black", back_color="white").convert("RGB"))
        w = sum(im.width for im in qrs) + 20 * (len(qrs) + 1)
        h = max(im.height for im in qrs) + 40
        canvas = Image.new("RGB", (w, h), "white")
        x = 20
        for im in qrs:
            canvas.paste(im, (x, 20))
            x += im.width + 20
        buf = io.BytesIO()
        canvas.save(buf, format="PNG")
        return buf.getvalue()

    def test_ct1111_alias_never_fabricates_account(self):
        client = TestClient(app)
        blocked_inputs = [
            "Mã đơn hàng CT1111",
            "CT1111",
            "ct1111",
            "CT11112",
            "ABCT1111",
            "CT1111-A",
            "STK MB CT1111",
            "Số tài khoản: CT1111 - VietinBank",
        ]
        for text in blocked_inputs:
            with self.subTest(text=text):
                self.assertEqual(engine.extract(text), [])

        for text in ("Mã đơn hàng CT1111", "CT1111", "STK MB CT1111"):
            with (
                self.subTest(endpoint_text=text),
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
                patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            ):
                ext = client.post("/v1/extract", data={"text": text}).json()
                self.assertEqual(ext["text_stks"], [])
                chk = client.post("/v1/check", data={"text": text}).json()
                self.assertEqual(chk["status"], "UNVERIFIED")
                self.assertEqual(chk["text_accounts"], [])
                self.assertIsNone(chk["campaign"])

        mixed = "Mã đơn hàng CT1111. Ủng hộ STK 0011001932418 Vietcombank"
        self.assertEqual(engine.extract(mixed), [("Vietcombank", "0011001932418")])

        # Counter-examples: real numeric STKs continue extracting accurately.
        for text, expected in (
            ("STK 2022 MB", [("MB", "2022")]),
            ("STK: 0011.00.1932418 VCB", [("Vietcombank", "0011001932418")]),
            ("Số tài khoản (VNĐ): 000870406001484 Saigonbank", [("Saigonbank", "000870406001484")]),
        ):
            with self.subTest(counter_example=text):
                self.assertEqual(engine.extract(text), expected)

    def test_image_ocr_evidence_required_before_check_verification(self):
        client = TestClient(app)
        banner_b = self._banner_image("STK: 0000000002 - MB")

        # 1) /v1/extract with need_ocr=true keeps both text STK and OCR STK
        with patch("app.main.recognize_with_fallback", return_value="STK: 0000000002 - MB"):
            ext = client.post(
                "/v1/extract",
                data={"text": self._SAMPLE3_TEXT, "need_ocr": "true"},
                files=[("images", ("banner.png", banner_b, "image/png"))],
            )
        self.assertEqual(ext.status_code, 200)
        ext_body = ext.json()
        self.assertEqual(
            [(x["bank_bin"], x["normalized_stk"]) for x in ext_body["text_stks"]],
            [("970422", "2022"), ("970422", "0000000002")],
        )
        self.assertIn("0000000002", ext_body["ocr_extracted_text"])

        # 2) /v1/check with text + image runs OCR automatically and catches extra non-campaign STK
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.recognize_with_fallback", return_value="STK: 0000000002 - MB"),
        ):
            chk = client.post(
                "/v1/check",
                data={"text": self._SAMPLE3_TEXT},
                files={"image": ("banner.png", banner_b, "image/png")},
            )
        self.assertEqual(chk.status_code, 200)
        self.assertEqual(chk.json()["status"], "DIFFERENT")

        # 3) If OCR fails (returns None) while image attached, /v1/check MUST NOT return MATCH
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.recognize_with_fallback", return_value=None),
        ):
            chk_fail = client.post(
                "/v1/check",
                data={"text": self._SAMPLE3_TEXT},
                files={"image": ("banner.png", banner_b, "image/png")},
            )
        self.assertEqual(chk_fail.status_code, 200)
        self.assertEqual(chk_fail.json()["status"], "REVIEW")
        self.assertIn("OCR chưa sẵn sàng", " ".join(chk_fail.json()["warnings"]))

        # 4) Blank/no-text image: recognize=None + recognize_rapidocr="" -> "" (NOT None, no OCR error)
        blank = synthetic_png()
        with (
            patch("app.ocr.recognize", return_value=None),
            patch("app.ocr.recognize_rapidocr", return_value=""),
        ):
            self.assertEqual(ocr.recognize_with_fallback(blank, require_account=True), "")
        with patch("app.main.recognize_with_fallback", return_value=""):
            ext_blank = client.post(
                "/v1/extract",
                data={"text": self._SAMPLE3_TEXT, "need_ocr": "true"},
                files=[("images", ("blank.png", blank, "image/png"))],
            )
        self.assertEqual(ext_blank.status_code, 200)
        self.assertNotIn("OCR chưa sẵn sàng", " ".join(ext_blank.json()["warnings"]))

        # 5) Counter-example: matching STK in text-only image deduplicates (not DIFFERENT);
        #    matching QR+OCR banner stays MATCH.
        banner_match = self._banner_image("STK: 2022 - MB")
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.recognize_with_fallback", return_value="STK: 2022 - MB"),
        ):
            chk_text_img = client.post(
                "/v1/check",
                data={"text": self._SAMPLE3_TEXT},
                files={"image": ("ok.png", banner_match, "image/png")},
            )
        self.assertEqual(chk_text_img.status_code, 200)
        self.assertEqual(chk_text_img.json()["status"], "REVIEW")
        self.assertEqual(chk_text_img.json()["text_accounts"], [["MB", "2022"]])

        qr_match = self._qr_png(build_vietqr_payload("970422", "2022"))
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.recognize_with_fallback", return_value="STK: 2022 - MB"),
        ):
            chk_ok = client.post(
                "/v1/check",
                data={"text": self._SAMPLE3_TEXT},
                files={"image": ("ok_qr.png", qr_match, "image/png")},
            )
        self.assertEqual(chk_ok.status_code, 200)
        self.assertEqual(chk_ok.json()["status"], "MATCH")

    def test_bad_crc_and_multi_qr_mismatch_handling(self):
        client = TestClient(app)
        valid_qr = build_vietqr_payload("970422", "0000000001")
        flipped_last = b"0" if valid_qr[-1:] != b"0" else b"1"
        bad_crc_qr = valid_qr[:-1] + flipped_last
        bad_crc_png = self._qr_png(bad_crc_qr)

        # Bad CRC via raw payload and PNG must emit empty qr_results, CRC warning, and never expose STK
        for label, post_kwargs in (
            ("raw", {"data": {"text": self._SAMPLE3_TEXT, "qr_raw_payload": bad_crc_qr.decode("ascii")}}),
            (
                "png",
                {
                    "data": {"text": self._SAMPLE3_TEXT, "need_ocr": "true"},
                    "files": [("images", ("bad_crc.png", bad_crc_png, "image/png"))],
                },
            ),
        ):
            with (
                self.subTest(mode=label),
                patch("app.main.recognize_with_fallback", return_value=""),
            ):
                ext = client.post("/v1/extract", **post_kwargs)
            self.assertEqual(ext.status_code, 200)
            body = ext.json()
            self.assertEqual(body["qr_results"], [])
            warnings_joined = " ".join(body["warnings"])
            self.assertIn("CRC-16", warnings_joined)
            self.assertNotIn("Không đọc được QR", warnings_joined)
            self.assertNotIn("0000000001", json.dumps(body))

        # Distinguish plain image with no QR from bad-CRC QR
        with patch("app.main.recognize_with_fallback", return_value=""):
            ext_no_qr = client.post(
                "/v1/extract",
                files=[("images", ("plain.png", synthetic_png(), "image/png"))],
            ).json()
        self.assertIn("Không đọc được QR", " ".join(ext_no_qr["warnings"]))
        self.assertNotIn("CRC-16", " ".join(ext_no_qr["warnings"]))

        # /v1/check with whitelisted account + bad CRC qr_raw_payload must NOT return MATCH
        fake_snapshot = {
            "campaigns": [],
            "whitelist_pairs": {
                ("970422", "0000000001"): {
                    "organization_id": "SYNTH_ORG",
                    "organization_name": "Synthetic Org",
                    "bank_bin": "970422",
                    "bank_name": "MB",
                    "normalized_stk": "0000000001",
                    "source_url": "https://redcross.org.vn/synth",
                }
            },
            "whitelist_by_stk": {},
        }
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1"}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.db_store.load_snapshot", return_value=fake_snapshot),
        ):
            chk_wl_bad_crc = client.post(
                "/v1/check",
                data={"text": "STK 0000000001 MB", "qr_raw_payload": bad_crc_qr.decode("ascii")},
            )
        self.assertEqual(chk_wl_bad_crc.status_code, 200)
        self.assertEqual(chk_wl_bad_crc.json()["status"], "REVIEW")
        self.assertIn("CRC-16", " ".join(chk_wl_bad_crc.json()["warnings"]))

        # Text has MB 0000000001, image has two QRs: MB 0000000001 and MB 0000000002 -> CONFLICT
        multi_img = self._multi_qr_composite(
            [build_vietqr_payload("970422", "0000000001"), build_vietqr_payload("970422", "0000000002")]
        )
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.recognize_with_fallback", return_value=""),
        ):
            chk_multi = client.post(
                "/v1/check",
                data={"text": "STK 0000000001 MB"},
                files={"image": ("multi.png", multi_img, "image/png")},
            )
        self.assertEqual(chk_multi.status_code, 200)
        self.assertEqual(chk_multi.json()["status"], "CONFLICT")
        self.assertEqual(chk_multi.json()["qr_status"], "CONFLICT")

    def test_cuda_to_cpu_transition_race_event_and_50_runs_and_sanitize(self):
        # 1) Sanitize multiline tracebacks & redact paths/STKs
        err = ONNXRuntimeError(
            'Traceback (most recent call last):\n'
            '  File "C:\\Users\\secret\\mod.py", line 12, in run\n'
            '    sess.run()\n'
            'RuntimeException: CUDA failure 2 for 0011001932418'
        )
        sanitized = ocr._sanitize_reason(err)
        self.assertIn("RuntimeException: CUDA failure 2", sanitized)
        self.assertNotIn("Traceback", sanitized)
        self.assertNotIn(r"C:\Users\secret", sanitized)
        self.assertNotIn("0011001932418", sanitized)

        # 2) Deterministic Event race: Thread A gets gpu_engine, pauses before _LOCK,
        #    Thread B fails CUDA and completes transition to cpu_engine, then Thread A resumes.
        ocr.reset_runtime()
        png = synthetic_png()
        a_got_engine = threading.Event()
        b_finished = threading.Event()
        gpu_calls_by_thread: list[str] = []
        build_calls = {"cuda": 0, "cpu": 0}

        def failing_gpu(_arr):
            gpu_calls_by_thread.append(threading.current_thread().name)
            raise ort_capi.Fail("CUDA OOM")

        def ok_cpu(_arr):
            return type("R", (), {"txts": ("STK 4338 MB",)})()

        def fake_build(*, use_cuda: bool):
            build_calls["cuda" if use_cuda else "cpu"] += 1
            if use_cuda:
                return (
                    failing_gpu,
                    {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                    {},
                    4,
                )
            return (
                ok_cpu,
                {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                {},
                4,
            )

        orig_get = ocr._get_rapidocr

        def gated_get():
            eng = orig_get()
            if threading.current_thread().name == "thread-a":
                a_got_engine.set()
                assert b_finished.wait(timeout=5)
            return eng

        with (
            patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
            patch(
                "onnxruntime.get_available_providers",
                return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
            ),
            patch("app.ocr._build_rapidocr", side_effect=fake_build),
            patch("app.ocr._get_rapidocr", side_effect=gated_get),
        ):
            ocr.warmup_ocr()
            out_a: list[str | None] = []
            out_b: list[str | None] = []

            def run_a():
                out_a.append(ocr.recognize_rapidocr(png))

            def run_b():
                assert a_got_engine.wait(timeout=5)
                out_b.append(ocr.recognize_rapidocr(png))
                b_finished.set()

            ta = threading.Thread(target=run_a, name="thread-a")
            tb = threading.Thread(target=run_b, name="thread-b")
            ta.start()
            tb.start()
            ta.join(timeout=5)
            tb.join(timeout=5)

        self.assertEqual(out_a, ["STK 4338 MB"])
        self.assertEqual(out_b, ["STK 4338 MB"])
        self.assertEqual(build_calls["cpu"], 1)
        self.assertEqual(ocr.runtime_status()["active_device"], "cpu")
        self.assertNotIn("thread-a", gpu_calls_by_thread)

        # 3) 50-iteration x 6-thread concurrent CUDA -> CPU stress loop
        for iteration in range(50):
            ocr.reset_runtime()
            barrier = threading.Barrier(6)
            loop_builds = {"cuda": 0, "cpu": 0}
            loop_lock = threading.Lock()
            orig_open = ocr._open_normalized_image

            def synced_open(blob, image=None, _barrier=barrier, _orig=orig_open):
                res = _orig(blob, image)
                _barrier.wait(timeout=5)
                return res

            def loop_build(*, use_cuda: bool, _builds=loop_builds, _lock=loop_lock):
                with _lock:
                    _builds["cuda" if use_cuda else "cpu"] += 1
                if use_cuda:
                    return (
                        failing_gpu,
                        {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]},
                        {},
                        4,
                    )
                return (
                    ok_cpu,
                    {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]},
                    {},
                    4,
                )

            with (
                patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
                patch(
                    "onnxruntime.get_available_providers",
                    return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
                ),
                patch("app.ocr._build_rapidocr", side_effect=loop_build),
                patch("app.ocr._open_normalized_image", side_effect=synced_open),
            ):
                ocr.warmup_ocr()
                with ThreadPoolExecutor(max_workers=6) as pool:
                    results = list(pool.map(lambda _i: ocr.recognize_rapidocr(png), range(6)))
            self.assertEqual(results, ["STK 4338 MB"] * 6, f"iteration {iteration}")
            self.assertEqual(loop_builds["cpu"], 1, f"iteration {iteration}")
            self.assertEqual(ocr.runtime_status()["active_device"], "cpu")

    def test_launcher_cp1258_pipes_db_doctor_and_mac_intel_guard(self):
        launcher = Stage5LauncherAndEnvTests._load_launcher()

        # 1) cp1258 stream with Next.js triangle & check characters must never crash stream_output
        raw_out = io.BytesIO()
        cp1258_out = io.TextIOWrapper(raw_out, encoding="cp1258")
        raw_err = io.BytesIO()
        cp1258_err = io.TextIOWrapper(raw_err, encoding="cp1258")
        with (
            patch.object(sys, "stdout", cp1258_out),
            patch.object(sys, "stderr", cp1258_err),
        ):
            launcher._configure_safe_stdio()
            launcher.stream_output("FRONTEND", io.StringIO("▲ Next.js 16.1.6\n✓ Ready\n"))
            cp1258_out.flush()
            cp1258_err.flush()
        rendered = raw_out.getvalue().decode("cp1258")
        self.assertIn("Next.js 16.1.6", rendered)
        self.assertIn("Ready", rendered)

        # 2) Read-only DB probe detects missing tables vs seeded rows without exposing DATABASE_URL
        secret_url = "postgresql://postgres.secretref:TopSecretPw123@db.example:5432/postgres?sslmode=require"
        with tempfile.TemporaryDirectory() as tmp:
            fake_py = Path(tmp) / "python.exe"
            fake_py.write_text("", encoding="utf-8")
            missing_proc = type(
                "P",
                (),
                {
                    "returncode": 0,
                    "stdout": json.dumps(
                        {
                            "reachable": True,
                            "missing_tables": ["official_whitelists", "verified_campaigns"],
                            "whitelist_count": 0,
                            "campaign_count": 0,
                        }
                    ),
                    "stderr": "",
                },
            )()
            with patch.object(launcher.subprocess, "run", return_value=missing_proc):
                missing_res = launcher._probe_db_readonly(fake_py, {"DATABASE_URL": secret_url})
            self.assertTrue(missing_res["configured"])
            self.assertTrue(missing_res["reachable"])
            self.assertFalse(missing_res["schema_ready"])
            self.assertIn("schema.sql", missing_res["remediation"])
            self.assertNotIn("TopSecretPw123", json.dumps(missing_res))
            self.assertNotIn("secretref", json.dumps(missing_res))

            seeded_proc = type(
                "P",
                (),
                {
                    "returncode": 0,
                    "stdout": json.dumps(
                        {
                            "reachable": True,
                            "missing_tables": [],
                            "whitelist_count": 10,
                            "campaign_count": 4,
                        }
                    ),
                    "stderr": "",
                },
            )()
            with patch.object(launcher.subprocess, "run", return_value=seeded_proc):
                seeded_res = launcher._probe_db_readonly(fake_py, {"DATABASE_URL": secret_url})
            self.assertTrue(seeded_res["schema_ready"])
            self.assertEqual(seeded_res["whitelist_count"], 10)
            self.assertEqual(seeded_res["campaign_count"], 4)

        # 3) Mac Intel x86_64 + Python 3.12 guard
        mac_intel_msg = launcher._unsupported_ort_platform_reason("darwin", "x86_64", (3, 12))
        self.assertIsNotNone(mac_intel_msg)
        self.assertIn("onnxruntime==1.26.0", mac_intel_msg or "")
        self.assertIsNone(launcher._unsupported_ort_platform_reason("darwin", "arm64", (3, 12)))
        self.assertIsNone(launcher._unsupported_ort_platform_reason("win32", "AMD64", (3, 12)))
        self.assertIsNone(launcher._unsupported_ort_platform_reason("linux", "x86_64", (3, 12)))


class Stage7MasterPromptRegressionTests(unittest.TestCase):
    def test_23_no_raw_stk_leaked_externally_and_offline_blocks_all_network(self):
        client = TestClient(app)
        synth_stk = "0000000099"
        spaced_stk = "0000 0000 99"
        dotted_stk = "0000.0000.99"

        # 1) DG_OFFLINE=1 + empty GEMINI_API_KEY + use_ai=true must make 0 external calls
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(
                os.environ,
                {
                    "DG_OFFLINE": "1",
                    "DG_DISABLE_EMBEDDINGS": "1",
                    "DATABASE_URL": "",
                    "GEMINI_API_KEY": "",
                },
            ),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.discovery.fetch_posts", return_value=[]) as fetch_mock,
            patch("app.discovery.search_portal_articles", return_value=[]) as portal_mock,
        ):
            resp = client.post(
                "/v1/check",
                data={
                    "text": f"Xin chung tay ung ho gia dinh kho khan tai huyen mien nui. STK {synth_stk} MB",
                    "use_ai": "true",
                },
            )
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(fetch_mock.call_count, 0)
        self.assertEqual(portal_mock.call_count, 0)

        # Even if discover() is called directly under DG_OFFLINE=1 with extra_queries, 0 network calls!
        with (
            patch.dict(os.environ, {"DG_OFFLINE": "1"}),
            patch("app.discovery.fetch_posts") as fetch_mock2,
            patch("app.discovery.search_portal_articles") as portal_mock2,
        ):
            docs, failed = discovery.discover(
                f"Ung ho {synth_stk}",
                {"status": "OK", "links": [], "search_phrase": "ung ho mien nui"},
                extra_queries=[synth_stk, spaced_stk],
            )
        self.assertEqual(docs, [])
        self.assertFalse(failed)
        fetch_mock2.assert_not_called()
        portal_mock2.assert_not_called()

        # 2) Online discover()/check must NEVER pass raw/spaced/dotted STK into fetch_posts or search_portal_articles
        seen_queries: list[str] = []

        def fake_fetch(_host, params):
            seen_queries.append(json.dumps(params, ensure_ascii=False))
            return []

        def fake_portal(_host, query):
            seen_queries.append(str(query))
            return []

        clean_online_env = {
            k: v
            for k, v in os.environ.items()
            if k not in {"DG_OFFLINE", "HF_HUB_OFFLINE", "TRANSFORMERS_OFFLINE"}
        }
        clean_online_env["DG_DISABLE_EMBEDDINGS"] = "1"
        clean_online_env["DATABASE_URL"] = ""
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, clean_online_env, clear=True),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.assist", return_value={"status": "OK", "links": [], "checks": ["ORGANIZER"], "search_phrase": "cuu tro"}),
            patch("app.discovery.fetch_posts", side_effect=fake_fetch),
            patch("app.discovery.search_portal_articles", side_effect=fake_portal),
        ):
            r_online = client.post(
                "/v1/check",
                data={
                    "text": f"Keu goi cuu tro khan cap. STK {synth_stk} MB hoac {spaced_stk} hoac {dotted_stk}",
                    "use_ai": "true",
                },
            )
        self.assertEqual(r_online.status_code, 200)
        joined_queries = " ".join(seen_queries)
        self.assertNotIn(synth_stk, joined_queries)
        self.assertNotIn(spaced_stk, joined_queries)
        self.assertNotIn(dotted_stk, joined_queries)

        with (
            patch.dict(os.environ, clean_online_env, clear=True),
            patch("app.discovery.fetch_posts", side_effect=fake_fetch),
            patch("app.discovery.search_portal_articles", side_effect=fake_portal),
        ):
            discovery.discover(
                f"Ung ho {synth_stk} {spaced_stk} {dotted_stk}",
                {"status": "OK", "links": [], "search_phrase": synth_stk},
                extra_queries=[synth_stk, spaced_stk, dotted_stk],
            )
        self.assertNotIn(synth_stk, " ".join(seen_queries))
        self.assertNotIn(spaced_stk, " ".join(seen_queries))
        self.assertNotIn(dotted_stk, " ".join(seen_queries))

        # 3) match_official_accounts must NOT match a subset when another account lacks BIN
        doc_only_first = {
            "url": "https://redcross.org.vn/a.html",
            "extracted_accounts": [("Vietcombank", "0011001932418")],
        }
        matched_doc, matched_pairs = discovery.match_official_accounts(
            [doc_only_first],
            [("Vietcombank", "0011001932418"), ("", "9999888877")],
        )
        self.assertIsNone(matched_doc)
        self.assertEqual(matched_pairs, [])

        # 4) persist_official_discovery must NOT fabricate account_holder from title or publisher
        mock_cur = MagicMock()
        mock_conn = MagicMock()
        mock_conn.__enter__.return_value = mock_conn
        mock_conn.cursor.return_value.__enter__.return_value = mock_cur
        trusted_doc = {
            "url": "https://redcross.org.vn/bai-viet-moi.html",
            "publisher": "redcross.org.vn",
            "title": "Tieu de bai bao khong phai ten chu tai khoan",
            "body_text": "Noi dung keu goi hop le",
        }
        with (
            patch.dict(os.environ, {"DATABASE_URL": "postgresql://fake/db"}),
            patch("app.db_store._connect", return_value=mock_conn),
        ):
            ok = db_store.persist_official_discovery(trusted_doc, [("MB", "2022")])
        self.assertTrue(ok)
        camp_params = mock_cur.execute.call_args_list[0].args[1]
        wl_params = mock_cur.execute.call_args_list[1].args[1]
        camp_accounts = json.loads(camp_params[5])
        self.assertEqual(camp_accounts[0]["account_holder"], "")
        self.assertEqual(wl_params[5], "")

        # 5) /v1/check with use_ai=true + bad-CRC warning must NOT upgrade via official_discovery
        valid_qr = build_vietqr_payload("970422", "0000000001")
        bad_qr = valid_qr[:-1] + (b"0" if valid_qr[-1:] != b"0" else b"1")
        doc_match_txt = {
            "url": "https://redcross.org.vn/ok.html",
            "title": "Chuong trinh ok",
            "published": "2026-12-12",
            "checked": "2026-12-12",
            "signature": [],
            "publisher": "redcross.org.vn",
            "body_text": "STK 0000000001 MB",
            "extracted_accounts": [("MB", "0000000001")],
        }
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.dict(os.environ, {"DG_DISABLE_EMBEDDINGS": "1", "DATABASE_URL": ""}),
            patch.object(article_store, "LOCAL", Path(tmp) / "cache.sqlite3"),
            patch("app.main.assist", return_value={"status": "OK", "links": [], "checks": ["ORGANIZER"]}),
            patch("app.main.discover", return_value=([doc_match_txt], False)),
            patch("app.main.db_store.persist_official_discovery") as persist_mock,
            patch("app.main.article_store.sync", return_value=([], [])),
        ):
            chk_bad = client.post(
                "/v1/check",
                data={
                    "text": "Chung tay ung ho dong bao vung lu STK 0000000001 MB",
                    "qr_raw_payload": bad_qr.decode("ascii"),
                    "use_ai": "true",
                },
            )
        self.assertEqual(chk_bad.status_code, 200)
        self.assertNotEqual(chk_bad.json()["status"], "MATCH")
        persist_mock.assert_not_called()

    def test_32_ocr_tie_preserves_better_vietnamese_labels_and_picks_tier2_when_better(self):
        png = synthetic_png()
        t1_clean = "VIETCOMBANK\nTên chủ TK: QUY HY VONG\nSố tài khoản: 001****602"
        t2_degraded = "VIETQR\nTên ch TK: QUY HY VONG\nSố tài khoản: 001****602"
        with (
            patch("app.ocr.recognize", return_value=t1_clean),
            patch("app.ocr.recognize_rapidocr", return_value=t2_degraded),
        ):
            chosen = ocr.recognize_with_fallback(png, require_account=True, qr_count=1)
        self.assertEqual(chosen, t1_clean)

        # Counter-example: Tier-1 misses masked STK & holder label, Tier-2 recovers them -> pick Tier-2
        t1_missing = "VIETCOMBANK\nQUY HY VONG"
        t2_recovered = "VIETCOMBANK\nTên chủ TK: QUY HY VONG\nSố tài khoản: 001****602"
        with (
            patch("app.ocr.recognize", return_value=t1_missing),
            patch("app.ocr.recognize_rapidocr", return_value=t2_recovered),
        ):
            chosen2 = ocr.recognize_with_fallback(png, require_account=True, qr_count=1)
        self.assertEqual(chosen2, t2_recovered)

    def test_34_extract_separates_typed_stks_and_ocr_stks_preserving_text_stks(self):
        client = TestClient(app)
        png = synthetic_png()
        with patch("app.main.recognize_with_fallback", return_value="STK: 0000000002 - MB"):
            ext = client.post(
                "/v1/extract",
                data={"text": "Ủng hộ STK 2022 MB", "need_ocr": "true"},
                files=[("images", ("banner.png", png, "image/png"))],
            )
        self.assertEqual(ext.status_code, 200)
        body = ext.json()
        self.assertEqual(
            [x["normalized_stk"] for x in body["text_stks"]],
            ["2022", "0000000002"],
        )
        self.assertEqual(
            body["typed_stks"],
            [{"bank_bin": "970422", "bank_name": "MB", "normalized_stk": "2022"}],
        )
        self.assertEqual(
            body["ocr_stks"],
            [{"bank_bin": "970422", "bank_name": "MB", "normalized_stk": "0000000002"}],
        )

        # Image-only request must have typed_stks=[] and ocr_stks=[...]
        with patch("app.main.recognize_with_fallback", return_value="STK: 0000000002 - MB"):
            ext_img = client.post(
                "/v1/extract",
                files=[("images", ("banner.png", png, "image/png"))],
            )
        self.assertEqual(ext_img.status_code, 200)
        self.assertEqual(ext_img.json()["typed_stks"], [])
        self.assertEqual(
            ext_img.json()["ocr_stks"],
            [{"bank_bin": "970422", "bank_name": "MB", "normalized_stk": "0000000002"}],
        )

    def test_4_blank_preflight_extreme_aspect_padding_and_weakref_release(self):
        # 1) Uniform blank 1120x165 image skips real RapidOCR engine call and returns ""
        blank = Image.new("RGB", (1120, 165), "white")
        buf = io.BytesIO()
        blank.save(buf, format="PNG")
        blank_bytes = buf.getvalue()
        self.assertTrue(ocr._is_uniform_blank(np.asarray(blank)))

        class FakeRapidOcrStub:
            __module__ = "rapidocr.main"

            def __init__(self):
                self.calls = 0

            def __call__(self, _arr):
                self.calls += 1

        stub_eng = FakeRapidOcrStub()
        with patch("app.ocr._get_rapidocr", return_value=stub_eng):
            out = ocr.recognize_rapidocr(blank_bytes)
        self.assertEqual(out, "")
        self.assertEqual(stub_eng.calls, 0)

        # 2) Extreme horizontal strip (1120x165 with text) pads short side so upscaling to 736 keeps long <= 2048
        strip = np.full((165, 1120, 3), 255, dtype=np.uint8)
        strip[60:100, 100:500] = 0
        prepared = ocr._prepare_rapidocr_array(strip)
        h, w = prepared.shape[:2]
        scale = 736.0 / min(h, w) if min(h, w) < 736 else 1.0
        self.assertLessEqual(round(max(h, w) * scale), 2048)
        self.assertEqual(w, 1120)
        self.assertGreater(h, 165)

        # Normal portrait QR (547x738) must remain untouched
        portrait = np.full((738, 547, 3), 255, dtype=np.uint8)
        portrait[100:600, 50:500] = 0
        prepared_p = ocr._prepare_rapidocr_array(portrait)
        self.assertEqual(prepared_p.shape, (738, 547, 3))

        # 3) Retired GPU engine must be weakref-only and GC-able after fallback
        ocr.reset_runtime()

        class DummyGpuEngine:
            def __call__(self, _arr):
                raise ort_capi.Fail("CUDA BFCArena error")

        class DummyCpuEngine:
            def __call__(self, _arr):
                return type("R", (), {"txts": ("STK 4338 MB",)})()

        gpu_ref_holder: list[weakref.ref[object]] = []

        def build_gc(*, use_cuda: bool):
            if use_cuda:
                eng = DummyGpuEngine()
                gpu_ref_holder.append(weakref.ref(eng))
                return (eng, {"det": ["CUDAExecutionProvider"], "rec": ["CUDAExecutionProvider"]}, {}, 4)
            return (DummyCpuEngine(), {"det": ["CPUExecutionProvider"], "rec": ["CPUExecutionProvider"]}, {}, 4)

        png_txt = Image.new("RGB", (320, 96), "white")
        ImageDraw.Draw(png_txt).text((20, 30), "STK 4338 MB", fill="black")
        b_txt = io.BytesIO()
        png_txt.save(b_txt, format="PNG")
        with (
            patch.dict(os.environ, {"DG_DEVICE": "auto", "DG_OCR_DEVICE": "auto"}),
            patch(
                "onnxruntime.get_available_providers",
                return_value=["CUDAExecutionProvider", "CPUExecutionProvider"],
            ),
            patch("app.ocr._build_rapidocr", side_effect=build_gc),
        ):
            ocr.warmup_ocr()
            self.assertEqual(ocr.recognize_rapidocr(b_txt.getvalue()), "STK 4338 MB")
        gc.collect()
        self.assertEqual(len(gpu_ref_holder), 1)
        self.assertIsNone(gpu_ref_holder[0]())


if __name__ == "__main__":
    unittest.main()
