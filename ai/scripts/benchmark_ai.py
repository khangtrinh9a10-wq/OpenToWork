"""Reproducible AI Worker benchmark, 9-point VRAM/Shared-Memory telemetry, and ORT profiler."""

from __future__ import annotations

import argparse
import ctypes
import gc
import hashlib
import io
import json
import math
import os
import platform
import socket
import statistics
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from importlib import metadata
from pathlib import Path

import httpx
import qrcode
from PIL import Image, ImageDraw, ImageFilter, ImageFont

AI_DIR = Path(__file__).resolve().parents[1]
if str(AI_DIR) not in sys.path:
    sys.path.insert(0, str(AI_DIR))

PUBLIC_IMAGES = [
    (
        "redcross_1",
        "https://redcross.org.vn/wp-content/uploads/2025/08/55075226.png",
        "93d88bd09bcdaaa13ac4d4e0bf12600da5a028f90be74bf1e330859aaa4d80d5",
    ),
    (
        "redcross_2",
        "https://redcross.org.vn/wp-content/uploads/2025/08/55075249.png",
        "912554656e52ef868243dd7b10636f17c55ce9d4f6781501bfefca01a37e6485",
    ),
    (
        "chinhphu_3",
        (
            "https://xdcs.cdnchinhphu.vn/446259493575335936/2024/9/11/"
            "z5815963636029b3cbb695bcc0bceb37ea7a9221546ebeplug-1726019030379-17260190307501924793108.jpg"
        ),
        "7dcf09be1bb09c22f2959e6a70a6fcdbe0ac2e6b9f81131e23743d2b7db3fd87",
    ),
]


def _sha256_bytes(blob: bytes) -> str:
    return hashlib.sha256(blob).hexdigest()


def _percentile(sorted_vals: list[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    if len(sorted_vals) == 1:
        return sorted_vals[0]
    k = (len(sorted_vals) - 1) * (pct / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return sorted_vals[int(k)]
    return sorted_vals[f] * (c - k) + sorted_vals[c] * (k - f)


def _summarize(samples_ms: list[float]) -> dict[str, float]:
    s = sorted(samples_ms)
    p25 = _percentile(s, 25)
    p50 = _percentile(s, 50)
    p75 = _percentile(s, 75)
    p95 = _percentile(s, 95)
    return {
        "n": len(s),
        "mean_ms": round(statistics.fmean(s), 2),
        "std_ms": round(statistics.pstdev(s), 2) if len(s) > 1 else 0.0,
        "p50_ms": round(p50, 2),
        "iqr_ms": round(p75 - p25, 2),
        "p95_ms": round(p95, 2),
        "min_ms": round(s[0], 2),
        "max_ms": round(s[-1], 2),
    }


def _peak_rss_mib() -> float | None:
    if os.name == "nt":
        class PROCESS_MEMORY_COUNTERS(ctypes.Structure):
            _fields_ = [
                ("cb", ctypes.c_ulong),
                ("PageFaultCount", ctypes.c_ulong),
                ("PeakWorkingSetSize", ctypes.c_size_t),
                ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t),
                ("PeakPagefileUsage", ctypes.c_size_t),
            ]

        counters = PROCESS_MEMORY_COUNTERS()
        counters.cb = ctypes.sizeof(PROCESS_MEMORY_COUNTERS)
        kernel32 = ctypes.windll.kernel32
        psapi = ctypes.windll.psapi
        kernel32.GetCurrentProcess.restype = ctypes.c_void_p
        psapi.GetProcessMemoryInfo.argtypes = [
            ctypes.c_void_p,
            ctypes.POINTER(PROCESS_MEMORY_COUNTERS),
            ctypes.c_ulong,
        ]
        handle = kernel32.GetCurrentProcess()
        if psapi.GetProcessMemoryInfo(
            handle, ctypes.byref(counters), counters.cb
        ):
            return round(counters.PeakWorkingSetSize / (1024 * 1024), 1)
        return None
    try:
        import resource

        usage = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        return round(usage / (1024 * 1024 if sys.platform == "darwin" else 1024), 1)
    except OSError:
        return None


def _nvidia_info() -> dict:
    try:
        gpu_q = subprocess.run(
            [
                "nvidia-smi",
                "--query-gpu=name,driver_version,memory.used,memory.total,compute_cap",
                "--format=csv,noheader,nounits",
            ],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if gpu_q.returncode != 0 or not gpu_q.stdout.strip():
            return {"present": False}
        line = gpu_q.stdout.strip().splitlines()[0]
        parts = [p.strip() for p in line.split(",")]
        vram_used = int(float(parts[2])) if len(parts) > 2 else None
        vram_total = int(float(parts[3])) if len(parts) > 3 else None
        return {
            "present": True,
            "name": parts[0] if len(parts) > 0 else "",
            "driver": parts[1] if len(parts) > 1 else "",
            "vram_used_mib": vram_used,
            "vram_total_mib": vram_total,
            "compute_cap": parts[4] if len(parts) > 4 else "",
        }
    except (OSError, subprocess.SubprocessError, ValueError):
        return {"present": False}


def _gpu_memory_snapshot(pid: int | None = None) -> dict:
    """Capture total GPU Dedicated VRAM plus per-process Windows Dedicated & Shared GPU Memory."""
    target_pid = pid or os.getpid()
    info = _nvidia_info()
    wddm_ded = None
    wddm_shared = None
    if os.name == "nt" and info.get("present"):
        ps_cmd = (
            f"$p={target_pid};"
            "$s=(Get-Counter \"\\GPU Process Memory(pid_${p}_*)\\Shared Usage\" -EA SilentlyContinue)"
            ".CounterSamples | Measure-Object CookedValue -Sum | Select-Object -ExpandProperty Sum;"
            "$d=(Get-Counter \"\\GPU Process Memory(pid_${p}_*)\\Dedicated Usage\" -EA SilentlyContinue)"
            ".CounterSamples | Measure-Object CookedValue -Sum | Select-Object -ExpandProperty Sum;"
            "Write-Output \"$([math]::Round($s/1MB,1)),$([math]::Round($d/1MB,1))\""
        )
        try:
            r = subprocess.run(
                ["powershell", "-NoProfile", "-Command", ps_cmd],
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            for row in r.stdout.strip().splitlines():
                if "," in row:
                    s_val, d_val = row.split(",", 1)
                    try:
                        wddm_shared = float(s_val)
                        wddm_ded = float(d_val)
                    except ValueError:
                        pass
        except (OSError, subprocess.SubprocessError):
            pass
    return {
        "gpu_total_vram_used_mib": info.get("vram_used_mib"),
        "process_dedicated_vram_mib": wddm_ded,
        "process_shared_gpu_mem_mib": wddm_shared,
        "rss_mib": _peak_rss_mib(),
    }


def _pkg_version(name: str) -> str | None:
    try:
        return metadata.version(name)
    except metadata.PackageNotFoundError:
        return None


def _load_public_images(
    cache_dir: Path, skip_network: bool
) -> tuple[list[tuple[str, bytes, str]], list[str]]:
    cache_dir.mkdir(parents=True, exist_ok=True)
    loaded: list[tuple[str, bytes, str]] = []
    notes: list[str] = []
    with httpx.Client(follow_redirects=True, timeout=20.0) as client:
        for name, url, expected_sha in PUBLIC_IMAGES:
            ext = Path(url.split("?")[0]).suffix or ".bin"
            dest = cache_dir / f"{name}{ext}"
            if not dest.exists():
                if skip_network:
                    raise RuntimeError(f"Missing cached benchmark image: {dest}")
                resp = client.get(url)
                resp.raise_for_status()
                dest.write_bytes(resp.content)
            blob = dest.read_bytes()
            actual_sha = _sha256_bytes(blob)
            if actual_sha != expected_sha:
                raise RuntimeError(
                    f"SHA-256 mismatch for {name}: {actual_sha} != {expected_sha}"
                )
            loaded.append((name, blob, actual_sha))

        if not skip_network:
            try:
                page = client.get("https://quyhyvong.com/ung-ho", timeout=10.0)
                if page.status_code == 200:
                    notes.append(f"quyhyvong_page_status={page.status_code}")
            except httpx.HTTPError as exc:
                notes.append(f"quyhyvong_skip={type(exc).__name__}")
    return loaded, notes


def _build_vietqr(bank_bin: str, stk: str, bad_crc: bool = False) -> str:
    import binascii

    def tlv(tag: str, val: str) -> str:
        return f"{tag}{len(val):02d}{val}"

    acct = tlv("00", bank_bin) + tlv("01", stk)
    guid = tlv("00", "A000000727") + tlv("01", acct) + tlv("02", "QRIBFTTA")
    body = (
        tlv("00", "01")
        + tlv("01", "11")
        + tlv("38", guid)
        + tlv("53", "704")
        + tlv("58", "VN")
        + "6304"
    )
    crc = binascii.crc_hqx(body.encode("ascii"), 0xFFFF)
    if bad_crc:
        crc ^= 0x00FF
    return body + f"{crc:04X}"


def _render_qr_png(payload: str, *, scale: int = 6, rotate: int = 0) -> bytes:
    qr = qrcode.QRCode(border=2, box_size=scale)
    qr.add_data(payload)
    qr.make(fit=True)
    img = qr.make_image(fill_color="black", back_color="white").convert("RGB")
    if rotate:
        img = img.rotate(rotate, expand=True, fillcolor="white")
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def _load_font(size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        Path(r"C:\Windows\Fonts\arial.ttf"),
        Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
        Path("/System/Library/Fonts/Supplemental/Arial.ttf"),
    ]
    for cand in candidates:
        if cand.exists():
            try:
                return ImageFont.truetype(str(cand), size=size)
            except OSError:
                pass
    return ImageFont.load_default()


def _render_text_png(
    lines: list[str],
    *,
    size: tuple[int, int] = (900, 320),
    blur: float = 0.0,
    rotate: int = 0,
) -> bytes:
    img = Image.new("RGB", size, "white")
    draw = ImageDraw.Draw(img)
    font = _load_font(28)
    y = 32
    for line in lines:
        draw.text((32, y), line, fill="black", font=font)
        y += 46
    if blur > 0:
        img = img.filter(ImageFilter.GaussianBlur(radius=blur))
    if rotate:
        img = img.rotate(rotate, expand=True, fillcolor="white")
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def _levenshtein(a: str, b: str) -> int:
    if len(a) < len(b):
        return _levenshtein(b, a)
    if not b:
        return len(a)
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        curr = [i]
        for j, cb in enumerate(b, 1):
            cost = 0 if ca == cb else 1
            curr.append(min(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost))
        prev = curr
    return prev[-1]


def _run_synthetic_suite(client, ocr_mod, engine_mod) -> dict:
    vcb_qr = _render_qr_png(_build_vietqr("970436", "0010000000355"))
    bad_crc_qr = _render_qr_png(_build_vietqr("970436", "0010000000355", bad_crc=True))
    rotated_qr = _render_qr_png(_build_vietqr("970422", "4338"), rotate=90)
    mb_qr = _render_qr_png(_build_vietqr("970422", "2025"))

    vi_ref_lines = [
        "Ủng hộ đồng bào vùng lũ",
        "STK: 0010000000355 - Vietcombank",
    ]
    vi_img = _render_text_png(vi_ref_lines)
    small_img = _render_text_png(["STK: 4338 MB"], size=(320, 140))
    blurry_img = _render_text_png(["STK 0011007300602 Vietcombank"], blur=1.2)
    no_qr_img = _render_text_png(["Chung tay hỗ trợ học sinh vùng cao"])

    large_im = Image.new("RGB", (3900, 3900), "white")
    draw = ImageDraw.Draw(large_im)
    draw.text((80, 80), "STK: 73007300602 TPBank", fill="black", font=_load_font(44))
    large_buf = io.BytesIO()
    large_im.save(large_buf, format="PNG")
    large_img = large_buf.getvalue()

    t2_vi = ocr_mod.recognize_rapidocr(vi_img) or ""
    ref_norm = " ".join(" ".join(vi_ref_lines).split())
    hyp_norm = " ".join(t2_vi.split())
    vi_cer = round(_levenshtein(ref_norm, hyp_norm) / max(len(ref_norm), 1), 4)

    multi_bank_text = (
        "• STK: 4338 - QUY TU THIEN\n"
        "• Tại Ngân hàng TMCP Quân Đội (MB Bank)\n"
        "• STK: 0010000000355 - QUY TRE EM\n"
        "• Tại Ngân hàng TMCP Ngoại thương (Vietcombank)"
    )

    cases = {}
    r_multi = client.post("/v1/extract", data={"text": multi_bank_text}).json()
    cases["multi_bank_leading_zero_text"] = {
        "status": "ok",
        "text_stk_count": len(r_multi["text_stks"]),
        "bins": [x["bank_bin"] for x in r_multi["text_stks"]],
        "leading_zero_preserved": any(
            x["normalized_stk"].startswith("0010") for x in r_multi["text_stks"]
        ),
    }

    r_bad = client.post(
        "/v1/extract",
        files=[("images", ("bad.png", bad_crc_qr, "image/png"))],
    ).json()
    cases["bad_crc_qr"] = {
        "qr_count": len(r_bad["qr_results"]),
        "has_warning": bool(r_bad["warnings"]),
    }

    r_rot = client.post(
        "/v1/extract",
        files=[("images", ("rot.png", rotated_qr, "image/png"))],
    ).json()
    cases["rotated_qr"] = {"qr_count": len(r_rot["qr_results"])}

    r_small_blur = client.post(
        "/v1/extract",
        files=[
            ("images", ("small.png", small_img, "image/png")),
            ("images", ("blur.png", blurry_img, "image/png")),
            ("images", ("noqr.png", no_qr_img, "image/png")),
        ],
    ).json()
    cases["small_blur_noqr_3imgs"] = {
        "text_stk_count": len(r_small_blur["text_stks"]),
        "hash_count": len(r_small_blur["image_hashes"]),
    }

    r_multi_qr = client.post(
        "/v1/extract",
        files=[
            ("images", ("vcb.png", vcb_qr, "image/png")),
            ("images", ("mb.png", mb_qr, "image/png")),
        ],
    ).json()
    cases["multi_qr_2imgs"] = {"qr_count": len(r_multi_qr["qr_results"])}

    r_mismatch = client.post(
        "/v1/extract",
        data={"text": "STK: 4338 MB Bank"},
        files=[("images", ("vcb.png", vcb_qr, "image/png"))],
    ).json()
    cases["qr_text_mismatch"] = {
        "text_count": len(r_mismatch["text_stks"]),
        "qr_count": len(r_mismatch["qr_results"]),
    }

    r_large = client.post(
        "/v1/extract",
        files=[("images", ("near16mp.png", large_img, "image/png"))],
    )
    cases["near_16mp"] = {
        "http_status": r_large.status_code,
        "text_stk_count": (
            len(r_large.json()["text_stks"]) if r_large.status_code == 200 else 0
        ),
    }

    r_check_mismatch = engine_mod.analyze("Ủng hộ Quỹ Hy vọng STK 4338 MB")
    cases["text_only_analyze"] = {"status": r_check_mismatch["status"]}

    return {"synthetic_vi_rapidocr_cer": vi_cer, "cases": cases}


def _collect_ort_sessions(obj, seen=None, prefix="root") -> list[tuple[str, object]]:
    if seen is None:
        seen = set()
    if obj is None or id(obj) in seen:
        return []
    seen.add(id(obj))
    out: list[tuple[str, object]] = []
    if type(obj).__name__ == "InferenceSession" and hasattr(obj, "get_providers"):
        out.append((prefix, obj))
        return out
    if isinstance(obj, dict):
        for k, v in obj.items():
            out.extend(_collect_ort_sessions(v, seen, f"{prefix}.{k}"))
    elif hasattr(obj, "__dict__"):
        for k, v in vars(obj).items():
            if not k.startswith("__"):
                out.extend(_collect_ort_sessions(v, seen, f"{prefix}.{k}"))
    return out


def _ort_profile_worker(cache_dir: Path, device: str, batch_size: int) -> int:
    """Isolated subprocess profiling pass so duplicate ORT sessions never double VRAM."""
    import numpy as np
    import onnxruntime as ort

    os.environ["DG_OCR_DEVICE"] = device
    os.environ["DG_DEVICE"] = device
    os.environ["DG_OCR_BATCH_SIZE"] = str(batch_size)

    from app import ocr as ocr_mod

    ocr_mod.warmup_ocr()
    engine = ocr_mod._get_rapidocr()
    sessions = _collect_ort_sessions(engine)

    stage_providers = {}
    profile_targets = []
    for label, sess in sessions:
        provs = sess.get_providers()
        prov_opts = sess.get_provider_options() if hasattr(sess, "get_provider_options") else {}
        stage_providers[label] = {"providers": provs, "provider_options": prov_opts}
        model_path = getattr(sess, "_model_path", None)
        if model_path and Path(str(model_path)).exists():
            # Preserve exact provider options from the existing session before releasing it.
            if provs and provs[0] == "CUDAExecutionProvider" and "CUDAExecutionProvider" in prov_opts:
                ep_spec: list = [("CUDAExecutionProvider", prov_opts["CUDAExecutionProvider"]), ("CPUExecutionProvider", {})]
            else:
                ep_spec = list(provs)
            profile_targets.append((label, str(model_path), ep_spec))

    # Release original sessions BEFORE opening profiled sessions so VRAM never doubles.
    ocr_mod.reset_runtime()
    for _, attr in (("det", "text_det"), ("cls", "text_cls"), ("rec", "text_rec")):
        if hasattr(engine, attr):
            setattr(engine, attr, None)
    del engine, sessions
    gc.collect()

    blobs, _ = _load_public_images(cache_dir, skip_network=True)
    # Build a single fresh engine cleanly and replace one stage at a time for profiling.
    node_stats: dict[str, dict[str, int]] = {}
    with tempfile.TemporaryDirectory() as tmpdir:
        for label, model_path, ep_spec in profile_targets:
            stage_name = "text_det" if "text_det" in label else ("text_cls" if "text_cls" in label else "text_rec")
            temp_eng = ocr_mod._get_rapidocr()
            comp = getattr(temp_eng, stage_name, None)
            holder = getattr(comp, "session", None) or getattr(comp, "infer", None)
            if holder is not None and hasattr(holder, "session"):
                del holder.session
                holder.session = None
                gc.collect()
                opts = ort.SessionOptions()
                opts.enable_profiling = True
                opts.profile_file_prefix = str(Path(tmpdir) / stage_name)
                holder.session = ort.InferenceSession(model_path, sess_options=opts, providers=ep_spec)
                for _name, blob, _ in blobs:
                    with Image.open(io.BytesIO(blob)) as im:
                        rgb = im.convert("RGB")
                        rgb.thumbnail((2200, 2200))
                        temp_eng(np.asarray(rgb))
                prof_file = holder.session.end_profiling()
                counts: dict[str, int] = {}
                try:
                    events = json.loads(Path(prof_file).read_text(encoding="utf-8"))
                    for ev in events:
                        if ev.get("cat") == "Node":
                            prov = (ev.get("args") or {}).get("provider", "Unknown")
                            counts[prov] = counts.get(prov, 0) + 1
                except (OSError, json.JSONDecodeError):
                    counts["parse_error"] = 1
                node_stats[label] = counts
            ocr_mod.reset_runtime()
            del temp_eng
            gc.collect()

    mem_after_prof = _gpu_memory_snapshot()
    print(
        json.dumps(
            {
                "sessions": stage_providers,
                "node_execution_counts": node_stats,
                "vram_during_isolated_profile_exit": mem_after_prof,
            }
        )
    )
    return 0


def _run_ort_profile_subprocess(cache_dir: Path, device: str, batch_size: int) -> dict:
    proc = subprocess.run(
        [
            sys.executable,
            __file__,
            "--ort-profile-worker",
            "--cache-dir",
            str(cache_dir),
            "--device",
            device,
            "--batch-size",
            str(batch_size),
        ],
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return {"error": (proc.stderr or f"exit {proc.returncode}")[-400:]}
    return json.loads(proc.stdout.strip().splitlines()[-1])


def _benchmark_e5() -> dict:
    from app import embeddings

    t0 = time.perf_counter()
    model = embeddings.get_model()
    load_ms = round((time.perf_counter() - t0) * 1000, 2)
    device = str(getattr(model, "device", "cpu"))

    queries = [
        "Ủng hộ đồng bào vùng lũ lụt miền Trung qua Mặt trận Tổ quốc",
        "Chung tay xây điểm trường Ánh sáng học đường cho trẻ em vùng cao",
    ]
    passages = [
        "Ủy ban Trung ương Mặt trận Tổ quốc Việt Nam kêu gọi ủng hộ đồng bào khắc phục bão lũ.",
        "Quỹ Hy Vọng triển khai chương trình Ánh sáng học đường xây trường cho học sinh.",
    ] * 6

    for _ in range(2):
        embeddings.embed_query(queries[0])
        embeddings.embed_passages(passages)

    q_samples = []
    for i in range(10):
        s = time.perf_counter()
        embeddings.embed_query(queries[i % len(queries)])
        q_samples.append((time.perf_counter() - s) * 1000)

    p_samples = []
    for _ in range(10):
        embeddings._PASSAGE_CACHE.clear()
        s = time.perf_counter()
        embeddings.embed_passages(passages)
        p_samples.append((time.perf_counter() - s) * 1000)

    return {
        "model": embeddings.MODEL_NAME,
        "device": device,
        "cold_load_ms": load_ms,
        "query_encode": _summarize(q_samples),
        "passage_batch12_encode": _summarize(p_samples),
    }


def _run_inner_benchmark(args: argparse.Namespace) -> int:
    os.environ["DATABASE_URL"] = ""
    os.environ["DG_DEVICE"] = args.device
    os.environ["DG_OCR_DEVICE"] = args.device
    os.environ["DG_EMBEDDING_DEVICE"] = args.embedding_device
    os.environ["DG_OCR_BATCH_SIZE"] = str(args.batch_size)
    if args.concurrency_limit:
        os.environ["DG_OCR_CONCURRENCY"] = str(args.concurrency_limit)

    cache_dir = Path(args.cache_dir)
    public_blobs, net_notes = _load_public_images(cache_dir, args.skip_network)

    vram_timeline: dict[str, dict] = {}
    vram_timeline["1_before_model_load"] = _gpu_memory_snapshot()

    t_import = time.perf_counter()
    from fastapi.testclient import TestClient

    from app import engine as engine_mod
    from app import image_hash as hash_mod
    from app import main as main_mod
    from app import ocr as ocr_mod

    import_ms = round((time.perf_counter() - t_import) * 1000, 2)

    # Load model & capture VRAM after init + warmup separately
    ocr_mod.warmup_ocr()
    vram_timeline["2_after_model_load_and_init_warmup"] = _gpu_memory_snapshot()

    client = TestClient(main_mod.app)
    files_payload = [
        (
            "images",
            (
                f"{name}.png" if name.startswith("redcross") else f"{name}.jpg",
                blob,
                "image/png" if name.startswith("redcross") else "image/jpeg",
            ),
        )
        for name, blob, _ in public_blobs
    ]

    # Single-image inference peak VRAM checkpoint
    r1 = client.post("/v1/extract", files=[files_payload[0]])
    assert r1.status_code == 200
    vram_timeline["3_after_1_image_inference"] = _gpu_memory_snapshot()

    # 3-image first request + warmup checkpoint
    t_cold = time.perf_counter()
    cold_resp = client.post("/v1/extract", files=files_payload)
    cold_first_req_ms = round((time.perf_counter() - t_cold) * 1000, 2)
    assert cold_resp.status_code == 200, cold_resp.text
    cold_body = cold_resp.json()

    print(
        f"[BENCH:{args.label}] Warmup ({args.warmup}) + {args.runs} measured /v1/extract runs...",
        file=sys.stderr,
        flush=True,
    )
    for _ in range(args.warmup):
        r = client.post("/v1/extract", files=files_payload)
        assert r.status_code == 200
    vram_timeline["4_after_warmup"] = _gpu_memory_snapshot()

    http_3img_ms: list[float] = []
    for i in range(args.runs):
        s = time.perf_counter()
        r = client.post("/v1/extract", files=files_payload)
        elapsed = (time.perf_counter() - s) * 1000
        assert r.status_code == 200
        http_3img_ms.append(elapsed)
        if i == args.runs - 1:
            vram_timeline["5_peak_3_images_steady"] = _gpu_memory_snapshot()

    print(
        f"[BENCH:{args.label}] Stage breakdown + concurrency sweep ({args.concurrency})...",
        file=sys.stderr,
        flush=True,
    )
    qr_ms, hash_ms, tess_ms, rapid_ms = [], [], [], []
    for _ in range(min(args.runs, 10)):
        t0 = time.perf_counter()
        for _, blob, _ in public_blobs:
            engine_mod.decode(blob)
        qr_ms.append((time.perf_counter() - t0) * 1000)

        t0 = time.perf_counter()
        for _, blob, _ in public_blobs:
            hash_mod.compute_hashes(blob)
        hash_ms.append((time.perf_counter() - t0) * 1000)

        t0 = time.perf_counter()
        for _, blob, _ in public_blobs:
            ocr_mod.recognize(blob)
        tess_ms.append((time.perf_counter() - t0) * 1000)

        t0 = time.perf_counter()
        for _, blob, _ in public_blobs:
            ocr_mod.recognize_rapidocr(blob)
        rapid_ms.append((time.perf_counter() - t0) * 1000)

    conc_results = {}
    for c_level in [int(x) for x in args.concurrency.split(",") if x.strip()]:
        total_reqs = max(8, c_level * 4)

        def _one(_idx: int) -> tuple[bool, float]:
            s = time.perf_counter()
            resp = client.post("/v1/extract", files=files_payload)
            return resp.status_code == 200, (time.perf_counter() - s) * 1000

        t_start = time.perf_counter()
        with ThreadPoolExecutor(max_workers=c_level) as pool:
            outcomes = list(pool.map(_one, range(total_reqs)))
        wall_s = time.perf_counter() - t_start
        ok_lat = [lat for ok, lat in outcomes if ok]
        errors = sum(1 for ok, _ in outcomes if not ok)
        snap = _gpu_memory_snapshot()
        vram_timeline[f"6_concurrency_{c_level}"] = snap
        conc_results[str(c_level)] = {
            "requests": total_reqs,
            "errors": errors,
            "wall_s": round(wall_s, 3),
            "throughput_req_s": round(len(ok_lat) / max(wall_s, 1e-6), 3),
            "latency": _summarize(ok_lat) if ok_lat else None,
            "vram": snap,
        }

    # 100-request soak test for arena stability vs leak detection
    soak_summary = None
    if args.soak_requests > 0:
        print(
            f"[BENCH:{args.label}] Running {args.soak_requests}-request soak check...",
            file=sys.stderr,
            flush=True,
        )
        soak_lat: list[float] = []
        soak_errors = 0
        soak_checkpoints: list[dict] = []
        for idx in range(1, args.soak_requests + 1):
            s = time.perf_counter()
            r = client.post("/v1/extract", files=files_payload)
            soak_lat.append((time.perf_counter() - s) * 1000)
            if r.status_code != 200:
                soak_errors += 1
            if idx in {1, 25, 50, 75, args.soak_requests}:
                soak_checkpoints.append({"request": idx, **_gpu_memory_snapshot()})
        vram_timeline["7_after_100_requests"] = soak_checkpoints[-1]
        soak_summary = {
            "requests": args.soak_requests,
            "errors": soak_errors,
            "latency": _summarize(soak_lat),
            "checkpoints": soak_checkpoints,
        }

    extracted_account_sigs = sorted(
        hashlib.sha256(
            f"{x.get('bank_bin') or ''}:{x.get('normalized_stk') or ''}".encode()
        ).hexdigest()[:12]
        for x in cold_body.get("text_stks", [])
    )
    qr_account_sigs = sorted(
        hashlib.sha256(
            f"{x.get('bank_bin') or ''}:{x.get('normalized_stk') or ''}".encode()
        ).hexdigest()[:12]
        for x in cold_body.get("qr_results", [])
    )
    ocr_digest = hashlib.sha256(
        (cold_body.get("ocr_extracted_text") or "").encode("utf-8")
    ).hexdigest()[:16]

    synthetic = _run_synthetic_suite(client, ocr_mod, engine_mod)
    e5_bench = _benchmark_e5() if args.include_e5 else None
    runtime_status = ocr_mod.runtime_status()

    # Release main OCR singleton BEFORE launching isolated ORT profiling subprocess.
    ort_profile = None
    if args.profile_ort:
        ocr_mod.reset_runtime()
        gc.collect()
        ort_profile = _run_ort_profile_subprocess(cache_dir, args.device, args.batch_size)

    report = {
        "label": args.label,
        "meta": {
            "os": f"{platform.system()} {platform.release()} ({platform.machine()})",
            "python": platform.python_version(),
            "sys_prefix": sys.prefix,
            "cpu_count": os.cpu_count(),
            "dg_device": args.device,
            "dg_ocr_device": args.device,
            "dg_embedding_device": args.embedding_device,
            "dg_ocr_batch_size": args.batch_size,
            "packages": {
                "onnxruntime": _pkg_version("onnxruntime"),
                "onnxruntime_gpu": _pkg_version("onnxruntime-gpu"),
                "rapidocr": _pkg_version("rapidocr"),
                "rapidocr_onnxruntime": _pkg_version("rapidocr-onnxruntime"),
                "tesserocr": _pkg_version("tesserocr"),
                "torch": _pkg_version("torch"),
                "sentence_transformers": _pkg_version("sentence-transformers"),
            },
            "gpu": _nvidia_info(),
            "dataset_sha256": {name: sha for name, _, sha in public_blobs},
            "network_notes": net_notes,
        },
        "cold_start": {
            "import_ms": import_ms,
            "first_extract_3imgs_ms": cold_first_req_ms,
        },
        "warm_extract_3imgs": _summarize(http_3img_ms),
        "stage_breakdown_3imgs": {
            "qr_decode": _summarize(qr_ms),
            "image_hash": _summarize(hash_ms),
            "tier1_tesserocr": _summarize(tess_ms),
            "tier2_rapidocr": _summarize(rapid_ms),
        },
        "concurrency": conc_results,
        "soak_test": soak_summary,
        "vram_timeline": vram_timeline,
        "memory": {
            "peak_rss_mib": _peak_rss_mib(),
            "gpu_end_of_worker": _gpu_memory_snapshot(),
        },
        "accuracy_parity": {
            "text_stk_count": len(cold_body.get("text_stks", [])),
            "text_stk_hashes": extracted_account_sigs,
            "qr_count": len(cold_body.get("qr_results", [])),
            "qr_hashes": qr_account_sigs,
            "ocr_char_len": len(cold_body.get("ocr_extracted_text") or ""),
            "ocr_sha256_prefix": ocr_digest,
            "warnings": cold_body.get("warnings", []),
            "synthetic": synthetic,
        },
        "ocr_runtime_status": runtime_status,
        "ort_profile": ort_profile,
        "e5_benchmark": e5_bench,
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _resolve_worker_pid(pid: int) -> int:
    """On Windows venv, Scripts/python.exe is a stub launcher that spawns base python.exe."""
    if os.name != "nt":
        return pid
    ps_cmd = (
        f"$c=Get-CimInstance Win32_Process -Filter 'ParentProcessId={pid}' "
        "| Select-Object -ExpandProperty ProcessId; if($c){$c[0]}"
    )
    try:
        r = subprocess.run(
            ["powershell", "-NoProfile", "-Command", ps_cmd],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        out = r.stdout.strip().splitlines()
        if out and out[0].strip().isdigit():
            return int(out[0].strip())
    except (OSError, subprocess.SubprocessError, ValueError):
        pass
    return pid


def _process_rss_mib(pid: int) -> float | None:
    if os.name != "nt":
        return None
    class PROCESS_MEMORY_COUNTERS(ctypes.Structure):
        _fields_ = [
            ("cb", ctypes.c_ulong),
            ("PageFaultCount", ctypes.c_ulong),
            ("PeakWorkingSetSize", ctypes.c_size_t),
            ("WorkingSetSize", ctypes.c_size_t),
            ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
            ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
            ("PagefileUsage", ctypes.c_size_t),
            ("PeakPagefileUsage", ctypes.c_size_t),
        ]

    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    PROCESS_VM_READ = 0x0010
    kernel32 = ctypes.windll.kernel32
    psapi = ctypes.windll.psapi
    kernel32.OpenProcess.restype = ctypes.c_void_p
    kernel32.OpenProcess.argtypes = [ctypes.c_ulong, ctypes.c_bool, ctypes.c_ulong]
    kernel32.CloseHandle.argtypes = [ctypes.c_void_p]
    psapi.GetProcessMemoryInfo.argtypes = [
        ctypes.c_void_p,
        ctypes.POINTER(PROCESS_MEMORY_COUNTERS),
        ctypes.c_ulong,
    ]
    handle = kernel32.OpenProcess(
        PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ, False, pid
    )
    if not handle:
        return None
    try:
        counters = PROCESS_MEMORY_COUNTERS()
        counters.cb = ctypes.sizeof(PROCESS_MEMORY_COUNTERS)
        if psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
            return round(counters.WorkingSetSize / (1024 * 1024), 1)
        return None
    finally:
        kernel32.CloseHandle(handle)


class _VramSampler:
    """Lightweight 200ms GPU-wide VRAM + process RSS sampler (zero PowerShell overhead)."""

    def __init__(self, pid: int, interval_s: float = 0.2):
        self.pid = pid
        self.interval_s = interval_s
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.samples: list[dict] = []

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def _run(self) -> None:
        while not self._stop.is_set():
            info = _nvidia_info()
            self.samples.append(
                {
                    "gpu_total_vram_used_mib": info.get("vram_used_mib"),
                    "rss_mib": _process_rss_mib(self.pid),
                    "t": round(time.monotonic(), 3),
                }
            )
            self._stop.wait(self.interval_s)

    def stop(self) -> dict:
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=3.0)
        if not self.samples:
            return {"count": 0}

        def _max_of(key: str):
            vals = [s[key] for s in self.samples if s.get(key) is not None]
            return max(vals) if vals else None

        return {
            "count": len(self.samples),
            "peak_gpu_total_vram_used_mib": _max_of("gpu_total_vram_used_mib"),
            "peak_process_rss_mib": _max_of("rss_mib"),
        }


_EXPECTED_QR_SIGS = frozenset({"46066c28e60e", "4e85fc3a79be", "823fce410aca", "da50492751b1"})
_EXPECTED_OCR_NUMERIC_SIGS = frozenset({"4e85fc3a79be", "823fce410aca", "da50492751b1"})


def _pair_sig(item: dict) -> str:
    return hashlib.sha256(
        f"{item.get('bank_bin') or ''}:{item.get('normalized_stk') or ''}".encode()
    ).hexdigest()[:12]


def _evaluate_extract_accuracy(body: dict) -> dict:
    qr_sigs = {_pair_sig(x) for x in body.get("qr_results") or []}
    ocr_sigs = {_pair_sig(x) for x in body.get("text_stks") or []}
    qr_missing = sorted(_EXPECTED_QR_SIGS - qr_sigs)
    qr_extra = sorted(qr_sigs - _EXPECTED_QR_SIGS)
    ocr_missing = sorted(_EXPECTED_OCR_NUMERIC_SIGS - ocr_sigs)
    ocr_extra = sorted(ocr_sigs - _EXPECTED_OCR_NUMERIC_SIGS)
    overlap = qr_sigs & ocr_sigs
    return {
        "image_hash_count": len(body.get("image_hashes") or []),
        "qr_independent": {
            "expected": len(_EXPECTED_QR_SIGS),
            "decoded": len(qr_sigs),
            "matched": len(_EXPECTED_QR_SIGS & qr_sigs),
            "missing_count": len(qr_missing),
            "extra_count": len(qr_extra),
            "hashes": sorted(qr_sigs),
        },
        "ocr_independent": {
            "expected_numeric": len(_EXPECTED_OCR_NUMERIC_SIGS),
            "extracted": len(ocr_sigs),
            "matched": len(_EXPECTED_OCR_NUMERIC_SIGS & ocr_sigs),
            "missing_count": len(ocr_missing),
            "extra_count": len(ocr_extra),
            "hashes": sorted(ocr_sigs),
        },
        "reconciliation": {
            "qr_in_text_matched": len(overlap),
            "qr_only_count": len(qr_sigs - ocr_sigs),
            "text_only_extra_count": len(ocr_sigs - qr_sigs),
        },
    }


def _validate_extract_body(body: dict) -> bool:
    acc = _evaluate_extract_accuracy(body)
    return (
        acc["image_hash_count"] == 3
        and acc["qr_independent"]["missing_count"] == 0
        and acc["qr_independent"]["extra_count"] == 0
        and acc["ocr_independent"]["missing_count"] == 0
        and acc["ocr_independent"]["extra_count"] == 0
    )


def _run_http_benchmark(args: argparse.Namespace) -> int:
    cache_dir = Path(args.cache_dir)
    public_blobs, net_notes = _load_public_images(cache_dir, args.skip_network)

    port = _free_port()
    base_url = f"http://127.0.0.1:{port}"
    srv_env = dict(os.environ)
    srv_env.update(
        {
            "DATABASE_URL": "",
            "DG_DEVICE": args.device,
            "DG_OCR_DEVICE": args.device,
            "DG_EMBEDDING_DEVICE": args.embedding_device,
            "DG_OCR_BATCH_SIZE": str(args.batch_size),
            "AI_HOST": "127.0.0.1",
            "AI_PORT": str(port),
        }
    )
    if args.concurrency_limit:
        srv_env["DG_OCR_CONCURRENCY"] = str(args.concurrency_limit)

    before_gpu = _nvidia_info()
    t_start = time.perf_counter()
    proc = subprocess.Popen(
        [sys.executable, str(AI_DIR / "run.py")],
        cwd=str(AI_DIR),
        env=srv_env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    vram_timeline: dict[str, dict] = {
        "1_before_server_start": {
            "gpu_total_vram_used_mib": before_gpu.get("vram_used_mib"),
        }
    }
    sampler = None
    try:
        ready_body = None
        deadline = time.monotonic() + 90.0
        with httpx.Client(timeout=5.0) as probe_client:
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    out = proc.stdout.read() if proc.stdout else ""
                    raise RuntimeError(f"AI server exited early ({proc.returncode}): {out[-400:]}")
                try:
                    r = probe_client.get(f"{base_url}/ready")
                    if r.status_code == 200 and r.json().get("status") == "ready":
                        ready_body = r.json()
                        break
                    if r.status_code == 503:
                        raise RuntimeError(f"Server degraded at startup: {r.text}")
                except httpx.HTTPError:
                    pass
                time.sleep(0.25)
        if ready_body is None:
            raise TimeoutError("Timed out waiting for AI server /ready")
        start_to_ready_ms = round((time.perf_counter() - t_start) * 1000, 2)
        worker_pid = _resolve_worker_pid(proc.pid)
        sampler = _VramSampler(worker_pid, interval_s=0.2)
        vram_timeline["2_after_lifespan_warmup_ready"] = {
            **_gpu_memory_snapshot(worker_pid),
            "rss_mib": _process_rss_mib(worker_pid),
        }

        files_payload = [
            (
                "images",
                (
                    f"{name}.png" if name.startswith("redcross") else f"{name}.jpg",
                    blob,
                    "image/png" if name.startswith("redcross") else "image/jpeg",
                ),
            )
            for name, blob, _ in public_blobs
        ]

        sampler.start()
        with httpx.Client(base_url=base_url, timeout=30.0) as client:
            # First request directly after /ready (no primer image run before this!)
            t_first = time.perf_counter()
            r_first = client.post("/v1/extract", files=files_payload)
            first_after_ready_ms = round((time.perf_counter() - t_first) * 1000, 2)
            assert r_first.status_code == 200, r_first.text
            first_body = r_first.json()
            assert _validate_extract_body(first_body), first_body
            vram_timeline["3_after_first_request"] = {
                **_gpu_memory_snapshot(worker_pid),
                "rss_mib": _process_rss_mib(worker_pid),
            }

            print(
                f"[HTTP-BENCH:{args.label}] Warmup ({args.warmup}) + {args.runs} sequential runs...",
                file=sys.stderr,
                flush=True,
            )
            for _ in range(args.warmup):
                rw = client.post("/v1/extract", files=files_payload)
                assert rw.status_code == 200 and _validate_extract_body(rw.json())

            seq_lat: list[float] = []
            seq_errors = 0
            for _ in range(args.runs):
                s = time.perf_counter()
                try:
                    rs = client.post("/v1/extract", files=files_payload)
                    ok = rs.status_code == 200 and _validate_extract_body(rs.json())
                except httpx.HTTPError:
                    ok = False
                if ok:
                    seq_lat.append((time.perf_counter() - s) * 1000)
                else:
                    seq_errors += 1
            vram_timeline["4_after_sequential"] = {
                **_gpu_memory_snapshot(worker_pid),
                "rss_mib": _process_rss_mib(worker_pid),
            }

            conc_results = {}
            for c_level in [int(x) for x in args.concurrency.split(",") if x.strip()]:
                total_reqs = max(8, c_level * 4)

                def _one(_idx: int) -> tuple[bool, float]:
                    s = time.perf_counter()
                    try:
                        rc = client.post("/v1/extract", files=files_payload)
                        ok = rc.status_code == 200 and _validate_extract_body(rc.json())
                    except httpx.HTTPError:
                        ok = False
                    return ok, (time.perf_counter() - s) * 1000

                t_c = time.perf_counter()
                with ThreadPoolExecutor(max_workers=c_level) as pool:
                    outcomes = list(pool.map(_one, range(total_reqs)))
                wall_s = time.perf_counter() - t_c
                ok_lat = [lat for ok, lat in outcomes if ok]
                errs = sum(1 for ok, _ in outcomes if not ok)
                snap = {
                    **_gpu_memory_snapshot(worker_pid),
                    "rss_mib": _process_rss_mib(worker_pid),
                }
                vram_timeline[f"5_concurrency_{c_level}"] = snap
                conc_results[str(c_level)] = {
                    "requests": total_reqs,
                    "errors": errs,
                    "wall_s": round(wall_s, 3),
                    "throughput_req_s": round(len(ok_lat) / max(wall_s, 1e-6), 3),
                    "latency": _summarize(ok_lat) if ok_lat else None,
                    "vram": snap,
                }

            soak_summary = None
            if args.soak_requests > 0:
                print(
                    f"[HTTP-BENCH:{args.label}] Running {args.soak_requests}-request soak...",
                    file=sys.stderr,
                    flush=True,
                )
                soak_lat: list[float] = []
                soak_errors = 0
                soak_checkpoints: list[dict] = []
                for idx in range(1, args.soak_requests + 1):
                    s = time.perf_counter()
                    try:
                        r_soak = client.post("/v1/extract", files=files_payload)
                        ok = r_soak.status_code == 200 and _validate_extract_body(r_soak.json())
                    except httpx.HTTPError:
                        ok = False
                    if ok:
                        soak_lat.append((time.perf_counter() - s) * 1000)
                    else:
                        soak_errors += 1
                    if idx in {1, 25, 50, 75, args.soak_requests}:
                        soak_checkpoints.append(
                            {
                                "request": idx,
                                **_gpu_memory_snapshot(worker_pid),
                                "rss_mib": _process_rss_mib(worker_pid),
                            }
                        )
                vram_timeline["6_after_soak"] = soak_checkpoints[-1]
                soak_summary = {
                    "requests": args.soak_requests,
                    "errors": soak_errors,
                    "latency": _summarize(soak_lat) if soak_lat else None,
                    "checkpoints": soak_checkpoints,
                }

            # Quality check over real HTTP endpoints (masked STKs only, no raw numbers printed)
            r_unrel1 = client.post(
                "/v1/check",
                data={"text": "Mọi người chung tay giúp gia đình em sau vụ cháy nhà ở Đà Nẵng. STK 9876543210 MB"},
            ).json()
            r_unrel2 = client.post(
                "/v1/check",
                data={"text": "Xin quyên góp sách vở cho các em học sinh miền núi. STK 9876543210 MB"},
            ).json()
            r_multi_qr = client.post(
                "/v1/check",
                files=[("image", ("chinhphu_3.jpg", public_blobs[2][1], "image/jpeg"))],
            ).json()

        sampler_peak = sampler.stop()
        ready_end = httpx.get(f"{base_url}/ready", timeout=5.0).json()
    finally:
        if sampler is not None:
            sampler.stop()
        if proc.poll() is None:
            if os.name == "nt":
                subprocess.run(
                    ["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                    capture_output=True,
                    check=False,
                )
            else:
                proc.terminate()
            try:
                proc.wait(timeout=8)
            except subprocess.TimeoutExpired:
                proc.kill()

    time.sleep(1.0)
    post_exit_gpu = _nvidia_info()
    vram_timeline["7_after_server_exit"] = {
        "gpu_total_vram_used_mib": post_exit_gpu.get("vram_used_mib"),
    }

    ort_profile = (
        _run_ort_profile_subprocess(cache_dir, args.device, args.batch_size)
        if args.profile_ort
        else None
    )
    e5_bench = _benchmark_e5() if args.include_e5 else None

    acc_eval = _evaluate_extract_accuracy(first_body)
    ocr_before = ready_body.get("ocr") or {}
    ocr_after = ready_end.get("ocr") or {}
    report = {
        "label": args.label,
        "transport": "http_uvicorn",
        "meta": {
            "os": f"{platform.system()} {platform.release()} ({platform.machine()})",
            "python": platform.python_version(),
            "sys_prefix": sys.prefix,
            "cpu_count": os.cpu_count(),
            "dg_device": args.device,
            "dg_ocr_device": args.device,
            "dg_embedding_device": args.embedding_device,
            "dg_ocr_batch_size": args.batch_size,
            "packages": {
                "onnxruntime": _pkg_version("onnxruntime"),
                "onnxruntime_gpu": _pkg_version("onnxruntime-gpu"),
                "rapidocr": _pkg_version("rapidocr"),
                "tesserocr": _pkg_version("tesserocr"),
                "torch": _pkg_version("torch"),
                "sentence_transformers": _pkg_version("sentence-transformers"),
            },
            "gpu": _nvidia_info(),
            "dataset_sha256": {name: sha for name, _, sha in public_blobs},
            "network_notes": net_notes,
        },
        "cold_start": {
            "process_start_to_ready_ms": start_to_ready_ms,
            "lifespan_warmup_included": True,
            "first_request_after_ready_3imgs_ms": first_after_ready_ms,
        },
        "warm_extract_3imgs": _summarize(seq_lat) if seq_lat else None,
        "sequential_errors": seq_errors,
        "concurrency": conc_results,
        "soak_test": soak_summary,
        "vram_timeline": vram_timeline,
        "vram_sampler_200ms": sampler_peak,
        "quality_checks": {
            "text_stk_count": len(first_body.get("text_stks", [])),
            "text_stk_hashes": acc_eval["ocr_independent"]["hashes"],
            "qr_count": len(first_body.get("qr_results", [])),
            "qr_hashes": acc_eval["qr_independent"]["hashes"],
            "qr_in_text_matched": acc_eval["reconciliation"]["qr_in_text_matched"],
            "qr_independent": acc_eval["qr_independent"],
            "ocr_independent": acc_eval["ocr_independent"],
            "reconciliation": acc_eval["reconciliation"],
            "chinhphu_3_check_status": r_multi_qr.get("status"),
            "chinhphu_3_qr_status": r_multi_qr.get("qr_status"),
            "unrelated_fire_status": r_unrel1.get("status"),
            "unrelated_books_status": r_unrel2.get("status"),
        },
        "device_tracking": {
            "active_device_before": ocr_before.get("active_device"),
            "active_device_after": ocr_after.get("active_device"),
            "fallback_reason_before": ocr_before.get("fallback_reason"),
            "fallback_reason_after": ocr_after.get("fallback_reason"),
        },
        "ocr_runtime_status": ocr_after,
        "ort_profile": ort_profile,
        "e5_benchmark": e5_bench,
    }
    text_out = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        Path(args.output).parent.mkdir(parents=True, exist_ok=True)
        Path(args.output).write_text(text_out, encoding="utf-8")
    print(text_out)
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Benchmark DonateGuard AI Worker.")
    parser.add_argument("--label", default="run", help="Benchmark run label.")
    parser.add_argument("--output", default="", help="Optional JSON report path.")
    parser.add_argument(
        "--cache-dir",
        default=str(Path(tempfile.gettempdir()) / "donateguard_bench_cache"),
        help="Cache directory outside repo for public sample images.",
    )
    parser.add_argument("--transport", choices=("http", "testclient"), default="http")
    parser.add_argument("--warmup", type=int, default=3)
    parser.add_argument("--runs", type=int, default=30)
    parser.add_argument("--soak-requests", type=int, default=100)
    parser.add_argument("--concurrency", default="1,2,4")
    parser.add_argument("--device", default=os.getenv("DG_OCR_DEVICE", os.getenv("DG_DEVICE", "auto")))
    parser.add_argument("--embedding-device", default=os.getenv("DG_EMBEDDING_DEVICE", "cpu"))
    parser.add_argument("--batch-size", type=int, default=int(os.getenv("DG_OCR_BATCH_SIZE", "4")))
    parser.add_argument("--concurrency-limit", type=int, default=0)
    parser.add_argument("--profile-ort", action="store_true")
    parser.add_argument("--include-e5", action="store_true")
    parser.add_argument("--skip-network", action="store_true")
    parser.add_argument("--inner", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--ort-profile-worker", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()

    if args.ort_profile_worker:
        return _ort_profile_worker(Path(args.cache_dir), args.device, args.batch_size)
    if args.inner:
        return _run_inner_benchmark(args)
    if args.transport == "http":
        return _run_http_benchmark(args)

    # TestClient subprocess wrapper
    child_cmd = [sys.executable, __file__, "--inner", *sys.argv[1:]]
    proc = subprocess.run(child_cmd, capture_output=True, text=True, check=False)
    if proc.stderr:
        sys.stderr.write(proc.stderr)
    if proc.returncode != 0:
        sys.stdout.write(proc.stdout)
        return proc.returncode

    report = json.loads(proc.stdout)
    time.sleep(1.0)
    post_exit_gpu = _nvidia_info()
    report.setdefault("vram_timeline", {})["8_after_benchmark_exit"] = {
        "gpu_total_vram_used_mib": post_exit_gpu.get("vram_used_mib"),
    }
    text_out = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        Path(args.output).parent.mkdir(parents=True, exist_ok=True)
        Path(args.output).write_text(text_out, encoding="utf-8")
    print(text_out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
