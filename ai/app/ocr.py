"""Local Vietnamese OCR (tesserocr Tier-1 + RapidOCR GPU/CPU Tier-2 fallback).

Never substitutes for decoding a QR. Supports independent configuration via:
DG_DEVICE, DG_OCR_DEVICE, DG_OCR_CONCURRENCY, and DG_OCR_BATCH_SIZE.
"""

from __future__ import annotations

import io
import logging
import math
import os
import re
import subprocess
import sys
import threading
import weakref
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from PIL import Image, ImageDraw, ImageOps

from .engine import LABEL, ROOT, extract, fold

log = logging.getLogger(__name__)

_LOCK = threading.RLock()
_THREAD_LOCAL = threading.local()
_RAPID_OCR = None
_RETIRED_ENGINE_REFS: list[weakref.ref[object]] = []
_RAPID_CONCURRENCY: threading.BoundedSemaphore | None = None
_CUDA_EXECUTOR: ThreadPoolExecutor | None = None
_ENGINE_GEN = 0
_CUDA_PRELOADED = False
_DLL_HANDLES: list[object] = []
_PROBED_VRAM_MIB: int | None = None
_VRAM_PROBED = False

_DET_MEM_LIMIT_BYTES = 1024 * 1024 * 1024
_REC_MEM_LIMIT_BYTES = 1536 * 1024 * 1024
_DEFAULT_BATCH_SIZE = 4
_DEFAULT_ARENA_STRATEGY = "kSameAsRequested"

try:
    from rapidocr.inference_engine.onnxruntime.main import (
        ONNXRuntimeError as _OrtWrapErr,
    )
except ImportError:  # pragma: no cover - fallback when rapidocr unavailable
    _OrtWrapErr = RuntimeError


def _collect_ort_errors() -> tuple[type[BaseException], ...]:
    errs: list[type[BaseException]] = [RuntimeError, _OrtWrapErr]
    try:
        from onnxruntime.capi import onnxruntime_pybind11_state as capi

        for name in (
            "Fail",
            "EPFail",
            "RuntimeException",
            "EngineError",
            "InvalidArgument",
            "InvalidGraph",
            "InvalidProtobuf",
            "NoSuchFile",
            "NoModel",
            "NotFound",
            "NotImplemented",
        ):
            cls = getattr(capi, name, None)
            if isinstance(cls, type) and issubclass(cls, BaseException):
                errs.append(cls)
    except ImportError:  # pragma: no cover - onnxruntime optional in degraded tests
        pass
    return tuple(dict.fromkeys(errs))


_INFER_ERRORS = _collect_ort_errors()

_STATE: dict[str, object] = {
    "ready": False,
    "requested_device": "auto",
    "active_device": "uninitialized",
    "batch_size": _DEFAULT_BATCH_SIZE,
    "concurrency": 1,
    "providers": {},
    "cuda_ep_options": {},
    "fallback_reason": None,
    "fallback_count": 0,
    "det_mem_limit_mib": None,
    "rec_mem_limit_mib": None,
    "engine": "rapidocr",
    "tesserocr_available": False,
}


def _probe_gpu_vram_mib() -> int | None:
    global _PROBED_VRAM_MIB, _VRAM_PROBED
    if _VRAM_PROBED:
        return _PROBED_VRAM_MIB
    try:
        proc = subprocess.run(
            ["nvidia-smi", "--query-gpu=memory.total", "--format=csv,noheader,nounits"],
            capture_output=True,
            text=True,
            timeout=3,
            check=False,
        )
        if proc.returncode == 0 and proc.stdout.strip():
            first = proc.stdout.strip().splitlines()[0].strip()
            _PROBED_VRAM_MIB = int(float(first))
    except (OSError, subprocess.SubprocessError, ValueError):
        _PROBED_VRAM_MIB = None
    _VRAM_PROBED = True
    return _PROBED_VRAM_MIB


def _parse_mem_env_bytes(env_name: str, default_bytes: int) -> int:
    raw = os.getenv(env_name, "").strip()
    if not raw:
        return default_bytes
    val = int(raw)
    if val < 128 or val > 16384:
        raise ValueError(f"Unsupported {env_name} value (expected 128..16384 MiB): {val!r}")
    return val * 1024 * 1024


def resolve_cuda_mem_budgets() -> tuple[int, int]:
    """Select adaptive Det/Rec CUDA arena limits (bytes) from env overrides or GPU VRAM."""
    vram_mib = _probe_gpu_vram_mib()
    if vram_mib is not None and vram_mib >= 5500:
        default_det = 1024 * 1024 * 1024
        default_rec = 1536 * 1024 * 1024
    elif vram_mib is not None and vram_mib >= 3072:
        default_det = 768 * 1024 * 1024
        default_rec = 1024 * 1024 * 1024
    else:
        default_det = 512 * 1024 * 1024
        default_rec = 1024 * 1024 * 1024
    return (
        _parse_mem_env_bytes("DG_OCR_DET_MEM_MB", default_det),
        _parse_mem_env_bytes("DG_OCR_REC_MEM_MB", default_rec),
    )


def requested_device() -> str:
    """Return requested OCR device from DG_OCR_DEVICE, falling back to DG_DEVICE."""
    raw = os.getenv("DG_OCR_DEVICE")
    if raw is None or not raw.strip():
        raw = os.getenv("DG_DEVICE", "auto")
    val = raw.strip().lower() or "auto"
    if val not in {"auto", "cpu", "cuda"}:
        raise ValueError(f"Unsupported DG_OCR_DEVICE/DG_DEVICE value: {val!r}")
    return val


def requested_batch_size() -> int:
    """Return RapidOCR recognition batch size (default 4, never 16)."""
    raw = os.getenv("DG_OCR_BATCH_SIZE", str(_DEFAULT_BATCH_SIZE)).strip()
    if not raw:
        return _DEFAULT_BATCH_SIZE
    val = int(raw)
    if val < 1 or val > 32:
        raise ValueError(f"Unsupported DG_OCR_BATCH_SIZE value: {val!r}")
    return val


def runtime_status() -> dict[str, object]:
    """Return a non-sensitive snapshot of OCR engine readiness, limits, and providers."""
    with _LOCK:
        return {
            "ready": bool(_STATE["ready"]),
            "requested_device": _STATE["requested_device"],
            "active_device": _STATE["active_device"],
            "batch_size": _STATE["batch_size"],
            "concurrency": _STATE["concurrency"],
            "providers": dict(_STATE["providers"]),  # type: ignore[arg-type]
            "cuda_ep_options": dict(_STATE["cuda_ep_options"]),  # type: ignore[arg-type]
            "fallback_reason": _STATE["fallback_reason"],
            "fallback_count": int(_STATE.get("fallback_count") or 0),
            "det_mem_limit_mib": _STATE.get("det_mem_limit_mib"),
            "rec_mem_limit_mib": _STATE.get("rec_mem_limit_mib"),
            "engine": _STATE["engine"],
            "tesserocr_available": bool(_STATE["tesserocr_available"]),
        }


def reset_runtime() -> None:
    """Reset cached OCR singleton state (intended for unit tests)."""
    global _RAPID_OCR, _RAPID_CONCURRENCY, _CUDA_EXECUTOR, _ENGINE_GEN, _PROBED_VRAM_MIB, _VRAM_PROBED
    with _LOCK:
        _RAPID_OCR = None
        _RETIRED_ENGINE_REFS.clear()
        _RAPID_CONCURRENCY = None
        _ENGINE_GEN = 0
        _PROBED_VRAM_MIB = None
        _VRAM_PROBED = False
        if _CUDA_EXECUTOR is not None:
            _CUDA_EXECUTOR.shutdown(wait=False)
            _CUDA_EXECUTOR = None
        _STATE.update(
            {
                "ready": False,
                "requested_device": requested_device(),
                "active_device": "uninitialized",
                "batch_size": _DEFAULT_BATCH_SIZE,
                "concurrency": 1,
                "providers": {},
                "cuda_ep_options": {},
                "fallback_reason": None,
                "fallback_count": 0,
                "det_mem_limit_mib": None,
                "rec_mem_limit_mib": None,
                "tesserocr_available": False,
            }
        )


def _sanitize_reason(exc: BaseException) -> str:
    raw_lines = [line.strip() for line in str(exc).splitlines() if line.strip()]
    detail = ""
    if raw_lines:
        if raw_lines[0].startswith("Traceback (most recent call last):") or len(raw_lines) > 1:
            for line in reversed(raw_lines):
                if not line.startswith(("Traceback ", 'File "', "raise ")):
                    detail = line
                    break
        if not detail:
            detail = raw_lines[0]
    if not detail and exc.__cause__ is not None:
        detail = str(exc.__cause__).splitlines()[0].strip()

    detail = re.sub(r"[A-Za-z]:\\[^\s\"']+", "[PATH]", detail)
    detail = re.sub(r"/(?:Users|home|var|tmp|opt|etc)/[^\s\"']+", "[PATH]", detail)
    detail = re.sub(r"://[^@\s]+@", "://[REDACTED]@", detail)
    detail = re.sub(r"\b\d{6,}\b", "[REDACTED_NUM]", detail)

    cls_name = type(exc).__name__
    msg = detail if detail.startswith(f"{cls_name}:") else f"{cls_name}: {detail}" if detail else cls_name
    return msg[:220]


def preload_cuda_dlls() -> None:
    """Register nvidia/*/bin directories on Windows and call ort.preload_dlls once."""
    global _CUDA_PRELOADED
    if _CUDA_PRELOADED:
        return
    with _LOCK:
        if _CUDA_PRELOADED:
            return
        import onnxruntime as ort

        if os.name == "nt":
            candidates: list[Path] = []
            for base in (
                Path(sys.prefix) / "Lib" / "site-packages" / "nvidia",
                Path(ort.__file__).resolve().parents[1] / "nvidia",
            ):
                if base.is_dir():
                    for bin_dir in sorted(base.glob("*/bin")):
                        if bin_dir.is_dir():
                            candidates.append(bin_dir)
            path_parts = os.environ.get("PATH", "").split(os.pathsep)
            added_dirs: list[str] = []
            for d in candidates:
                ds = str(d)
                if ds not in added_dirs:
                    added_dirs.append(ds)
                    if hasattr(os, "add_dll_directory"):
                        try:
                            _DLL_HANDLES.append(os.add_dll_directory(ds))
                        except OSError:
                            pass
            missing_in_path = [ds for ds in added_dirs if ds not in path_parts]
            if missing_in_path:
                os.environ["PATH"] = (
                    os.pathsep.join(missing_in_path)
                    + os.pathsep
                    + os.environ.get("PATH", "")
                )

        if hasattr(ort, "preload_dlls"):
            try:
                ort.preload_dlls(cuda=True, cudnn=True)
            except TypeError:
                ort.preload_dlls()
        _CUDA_PRELOADED = True


def _inspect_sessions(engine: object) -> tuple[dict[str, list[str]], dict[str, dict[str, str]]]:
    providers: dict[str, list[str]] = {}
    ep_opts: dict[str, dict[str, str]] = {}
    keys = (
        "arena_extend_strategy",
        "cudnn_conv_algo_search",
        "cudnn_conv_use_max_workspace",
        "gpu_mem_limit",
    )
    for stage, attr in (("det", "text_det"), ("cls", "text_cls"), ("rec", "text_rec")):
        comp = getattr(engine, attr, None)
        for holder_name in ("session", "infer"):
            holder = getattr(comp, holder_name, None)
            sess = getattr(holder, "session", None)
            if sess is not None and hasattr(sess, "get_providers"):
                providers[stage] = list(sess.get_providers())
                if hasattr(sess, "get_provider_options"):
                    cu_cfg = sess.get_provider_options().get("CUDAExecutionProvider")
                    if isinstance(cu_cfg, dict):
                        ep_opts[stage] = {k: str(cu_cfg[k]) for k in keys if k in cu_cfg}
                break
    return providers, ep_opts


def _synthetic_warmup_array():
    import numpy as np

    im = Image.new("RGB", (320, 96), "white")
    draw = ImageDraw.Draw(im)
    draw.text((24, 30), "STK 4338 MB", fill="black")
    return np.asarray(im)


def _configure_concurrency(active_device: str) -> int:
    global _RAPID_CONCURRENCY, _CUDA_EXECUTOR
    raw = os.getenv("DG_OCR_CONCURRENCY", "").strip()
    if raw.isdigit() and int(raw) > 0:
        limit = int(raw)
    else:
        limit = 1 if active_device == "cuda" else 2
    _RAPID_CONCURRENCY = threading.BoundedSemaphore(limit)
    if active_device == "cuda":
        if _CUDA_EXECUTOR is None:
            _CUDA_EXECUTOR = ThreadPoolExecutor(
                max_workers=limit, thread_name_prefix="dg-ocr-cuda"
            )
    elif _CUDA_EXECUTOR is not None:
        _CUDA_EXECUTOR.shutdown(wait=False)
        _CUDA_EXECUTOR = None
    return limit


def _build_rapidocr(*, use_cuda: bool):
    from omegaconf import OmegaConf
    from rapidocr import RapidOCR
    from rapidocr.ch_ppocr_cls import TextClassifier

    batch_size = requested_batch_size()
    cpu_threads = min(8, max(2, (os.cpu_count() or 4) // 2))
    params: dict[str, object] = {
        "Global.log_level": "warning",
        "Cls.cls_batch_num": batch_size,
        "Rec.rec_batch_num": batch_size,
    }
    det_mem_bytes, rec_mem_bytes = resolve_cuda_mem_budgets() if use_cuda else (0, 0)
    if use_cuda:
        preload_cuda_dlls()
        arena_strategy = (
            os.getenv("DG_OCR_ARENA_STRATEGY", _DEFAULT_ARENA_STRATEGY).strip()
            or _DEFAULT_ARENA_STRATEGY
        )
        params.update(
            {
                "EngineConfig.onnxruntime.use_cuda": True,
                "EngineConfig.onnxruntime.cuda_ep_cfg.arena_extend_strategy": arena_strategy,
                "EngineConfig.onnxruntime.cuda_ep_cfg.cudnn_conv_algo_search": "HEURISTIC",
                "EngineConfig.onnxruntime.cuda_ep_cfg.cudnn_conv_use_max_workspace": "0",
                "EngineConfig.onnxruntime.cuda_ep_cfg.gpu_mem_limit": det_mem_bytes,
            }
        )
    else:
        params.update(
            {
                "EngineConfig.onnxruntime.use_cuda": False,
                "EngineConfig.onnxruntime.intra_op_num_threads": cpu_threads,
                "EngineConfig.onnxruntime.inter_op_num_threads": 1,
            }
        )

    engine = RapidOCR(params=params)
    if use_cuda:
        # Keep tiny angle classifier on CPU (faster and avoids a 3rd CUDA arena).
        cls_cfg = OmegaConf.create(OmegaConf.to_container(engine.cfg.Cls, resolve=False))
        cls_cfg.engine_cfg = OmegaConf.create(
            {
                "intra_op_num_threads": cpu_threads,
                "inter_op_num_threads": 1,
                "enable_cpu_mem_arena": False,
                "cpu_ep_cfg": {"arena_extend_strategy": "kSameAsRequested"},
                "use_cuda": False,
                "use_dml": False,
                "use_cann": False,
                "use_coreml": False,
            }
        )
        cls_cfg.model_root_dir = engine.cfg.Global.model_root_dir
        engine.text_cls = TextClassifier(cls_cfg)

        # Size Det and Rec arenas separately so combined budget fits cleanly on 4-6 GB GPUs.
        engine.cfg.EngineConfig.onnxruntime.cuda_ep_cfg.gpu_mem_limit = det_mem_bytes
        engine._load_det_model()
        engine.cfg.EngineConfig.onnxruntime.cuda_ep_cfg.gpu_mem_limit = rec_mem_bytes
        engine._load_rec_model()
        _STATE["det_mem_limit_mib"] = det_mem_bytes // (1024 * 1024)
        _STATE["rec_mem_limit_mib"] = rec_mem_bytes // (1024 * 1024)
    else:
        _STATE["det_mem_limit_mib"] = None
        _STATE["rec_mem_limit_mib"] = None

    # Run one lightweight synthetic warmup image so active EPs are verified.
    engine(_synthetic_warmup_array())
    providers, ep_opts = _inspect_sessions(engine)
    if use_cuda:
        for stage in ("det", "rec"):
            stage_provs = providers.get(stage) or []
            if not stage_provs or stage_provs[0] != "CUDAExecutionProvider":
                raise RuntimeError(
                    f"CUDAExecutionProvider inactive for stage '{stage}': {stage_provs}"
                )
    return engine, providers, ep_opts, batch_size


def _probe_tesserocr() -> bool:
    try:
        from tesserocr import PyTessBaseAPI  # noqa: F401

        return (ROOT / "app/tessdata/vie.traineddata").exists()
    except (ImportError, OSError):
        return False


def _set_rapidocr_state(
    engine: object | None,
    *,
    ready: bool,
    active_device: str,
    batch_size: int,
    providers: dict[str, list[str]] | None = None,
    ep_opts: dict[str, dict[str, str]] | None = None,
    fallback_reason: str | None = None,
    increment_fallback: bool = False,
) -> None:
    global _RAPID_OCR, _ENGINE_GEN
    if _RAPID_OCR is not None and _RAPID_OCR is not engine:
        _RETIRED_ENGINE_REFS[:] = [ref for ref in _RETIRED_ENGINE_REFS if ref() is not None]
        try:
            _RETIRED_ENGINE_REFS.append(weakref.ref(_RAPID_OCR))
        except TypeError:
            pass
        if len(_RETIRED_ENGINE_REFS) > 16:
            del _RETIRED_ENGINE_REFS[:-16]
    _RAPID_OCR = engine
    _ENGINE_GEN += 1
    limit = _configure_concurrency(active_device) if ready else 1
    if increment_fallback:
        _STATE["fallback_count"] = int(_STATE.get("fallback_count") or 0) + 1
    _STATE.update(
        {
            "ready": ready,
            "active_device": active_device,
            "batch_size": batch_size,
            "concurrency": limit,
            "providers": providers or {},
            "cuda_ep_options": ep_opts or {},
            "fallback_reason": fallback_reason,
        }
    )


def _get_rapidocr():
    if _RAPID_OCR is not None:
        return _RAPID_OCR
    with _LOCK:
        if _RAPID_OCR is not None:
            return _RAPID_OCR
        req = requested_device()
        _STATE["requested_device"] = req
        _STATE["tesserocr_available"] = _probe_tesserocr()

        if req == "cpu":
            try:
                built = _build_rapidocr(use_cuda=False)
                engine, providers, ep_opts = built[0], built[1], built[2]
                batch_size = built[3] if len(built) > 3 else requested_batch_size()
                _set_rapidocr_state(
                    engine,
                    ready=True,
                    active_device="cpu",
                    batch_size=batch_size,
                    providers=providers,
                    ep_opts=ep_opts,
                )
                return _RAPID_OCR
            except (*_INFER_ERRORS, OSError, ImportError, ValueError) as exc:
                reason = _sanitize_reason(exc)
                log.warning("RapidOCR CPU initialization failed (%s).", reason)
                _set_rapidocr_state(
                    None,
                    ready=False,
                    active_device="unavailable",
                    batch_size=requested_batch_size(),
                    fallback_reason=reason,
                )
                return None

        cuda_err: BaseException | None = None
        try:
            import onnxruntime as ort

            if "CUDAExecutionProvider" not in ort.get_available_providers():
                raise RuntimeError("CUDAExecutionProvider is not installed in onnxruntime")
            built = _build_rapidocr(use_cuda=True)
            engine, providers, ep_opts = built[0], built[1], built[2]
            batch_size = built[3] if len(built) > 3 else requested_batch_size()
            _set_rapidocr_state(
                engine,
                ready=True,
                active_device="cuda",
                batch_size=batch_size,
                providers=providers,
                ep_opts=ep_opts,
            )
            return _RAPID_OCR
        except (*_INFER_ERRORS, OSError, ImportError, ValueError) as exc:
            cuda_err = exc

        if req == "cuda":
            reason = _sanitize_reason(cuda_err) if cuda_err else "CUDA initialization failed"
            _set_rapidocr_state(
                None,
                ready=False,
                active_device="error",
                batch_size=requested_batch_size(),
                fallback_reason=reason,
            )
            raise RuntimeError(f"DG_OCR_DEVICE=cuda failed: {reason}") from cuda_err

        reason = _sanitize_reason(cuda_err) if cuda_err else "CUDA unavailable"
        log.warning("RapidOCR CUDA unavailable under auto (%s); using CPU.", reason)
        try:
            built = _build_rapidocr(use_cuda=False)
            engine, providers, ep_opts = built[0], built[1], built[2]
            batch_size = built[3] if len(built) > 3 else requested_batch_size()
            _set_rapidocr_state(
                engine,
                ready=True,
                active_device="cpu",
                batch_size=batch_size,
                providers=providers,
                ep_opts=ep_opts,
                fallback_reason=reason,
                increment_fallback=True,
            )
            return _RAPID_OCR
        except (*_INFER_ERRORS, OSError, ImportError, ValueError) as cpu_exc:
            cpu_reason = _sanitize_reason(cpu_exc)
            log.warning("RapidOCR CPU fallback also failed (%s); OCR degraded.", cpu_reason)
            _set_rapidocr_state(
                None,
                ready=False,
                active_device="unavailable",
                batch_size=requested_batch_size(),
                fallback_reason=f"{reason}; cpu: {cpu_reason}"[:220],
            )
            return None


def warmup_ocr() -> dict[str, object]:
    """Initialize OCR singleton once and return active runtime status."""
    _get_rapidocr()
    return runtime_status()


def _extract_lines(reader, image):
    reader.SetImage(image)
    raw = reader.GetUTF8Text()
    return [s.strip() for s in raw.splitlines() if len(s.strip()) >= 3]


def _get_tess_reader(api_cls, psm):
    if not getattr(api_cls, "__module__", "").startswith("tesserocr"):
        return None
    cache: dict[tuple[int, str], object] = getattr(_THREAD_LOCAL, "tess", {})
    key = (id(api_cls), str(psm))
    reader = cache.get(key)
    if reader is None:
        reader = api_cls(
            path=str(ROOT / "app/tessdata"), lang="vie", psm=psm
        )
        cache[key] = reader
        _THREAD_LOCAL.tess = cache
    return reader


def _open_normalized_image(blob: bytes | None, image: Image.Image | None) -> Image.Image:
    if image is not None:
        return image
    if not blob:
        raise ValueError("Cần ảnh hợp lệ để OCR.")
    with Image.open(io.BytesIO(blob), formats=["JPEG", "PNG", "WEBP"]) as im:
        if im.width * im.height > Image.MAX_IMAGE_PIXELS:
            raise ValueError("Ảnh quá lớn.")
        return ImageOps.exif_transpose(im).copy()


def recognize(blob: bytes | None = None, *, image: Image.Image | None = None):
    """Tier-1 local Vietnamese OCR via tesserocr."""
    try:
        from tesserocr import PSM, PyTessBaseAPI

        norm = _open_normalized_image(blob, image)
        page = norm.convert("L")
        page.thumbnail((2200, 2200))

        cached = _get_tess_reader(PyTessBaseAPI, PSM.SPARSE_TEXT)
        if cached is not None:
            lines = _extract_lines(cached, page)
            if not lines:
                lines = _extract_lines(cached, ImageOps.autocontrast(page))
        else:
            with PyTessBaseAPI(
                path=str(ROOT / "app/tessdata"), lang="vie", psm=PSM.SPARSE_TEXT
            ) as reader:
                lines = _extract_lines(reader, page)
                if not lines:
                    lines = _extract_lines(reader, ImageOps.autocontrast(page))
        return "\n".join(lines)[:12000]
    except (RuntimeError, ImportError, OSError):
        return None


def _extract_rapidocr_lines(output) -> list[str]:
    if output is None:
        return []
    if hasattr(output, "txts"):
        txts = getattr(output, "txts", None) or ()
        return [str(t).strip() for t in txts if len(str(t).strip()) >= 2]
    if isinstance(output, tuple) and output:
        rows = output[0] or ()
        return [
            str(item[1]).strip()
            for item in rows
            if isinstance(item, (list, tuple)) and len(item) >= 2 and len(str(item[1]).strip()) >= 2
        ]
    return []


def _invoke_rapidocr(engine, arr, device=None, cuda_executor=None, sem=None):
    with _LOCK:
        active_dev = _STATE.get("active_device") if device is None else device
        exec_pool = _CUDA_EXECUTOR if cuda_executor is None else cuda_executor
        sem_obj = _RAPID_CONCURRENCY if sem is None else sem
    if exec_pool is not None and active_dev == "cuda":
        return exec_pool.submit(engine, arr).result()
    if sem_obj is None:
        return engine(arr)
    with sem_obj:
        return engine(arr)


def _is_uniform_blank(arr) -> bool:
    if arr.size == 0:
        return True
    return int(arr.max()) - int(arr.min()) < 8


def _prepare_rapidocr_array(arr, *, min_side: int = 736, max_upscaled_long: int = 2048):
    """Pad extreme-aspect horizontal/vertical strips so RapidOCR Det's min-side resize stays within VRAM."""
    import numpy as np

    h, w = arr.shape[:2]
    short_side = min(h, w)
    long_side = max(h, w)
    if short_side <= 0 or short_side >= min_side:
        return arr
    upscaled_long = long_side * (min_side / float(short_side))
    if upscaled_long <= max_upscaled_long:
        return arr

    target_short = min(min_side, math.ceil(long_side * min_side / float(max_upscaled_long)))
    pad_total = max(0, target_short - short_side)
    if pad_total == 0:
        return arr

    # Sample top/bottom border median so padded strips blend seamlessly into the background.
    border_pixels = np.concatenate([arr[0, :], arr[-1, :]], axis=0)
    fill_val = np.median(border_pixels, axis=0).astype(arr.dtype)
    pad_before = pad_total // 2
    if h < w:
        canvas = np.empty((h + pad_total, w, arr.shape[2]), dtype=arr.dtype)
        canvas[:] = fill_val
        canvas[pad_before : pad_before + h, :, :] = arr
    else:
        canvas = np.empty((h, w + pad_total, arr.shape[2]), dtype=arr.dtype)
        canvas[:] = fill_val
        canvas[:, pad_before : pad_before + w, :] = arr
    return canvas


def recognize_rapidocr(blob: bytes | None = None, *, image: Image.Image | None = None):
    """Tier-2 detection + recognition OCR fallback via RapidOCR (GPU/CPU)."""
    try:
        import numpy as np

        norm = _open_normalized_image(blob, image)
        rgb = norm.convert("RGB")
        rgb.thumbnail((2200, 2200))
        arr = np.asarray(rgb)
        arr = _prepare_rapidocr_array(arr)

        engine = _get_rapidocr()
        if engine is None:
            return None
        if _is_uniform_blank(arr) and getattr(type(engine), "__module__", "").startswith("rapidocr"):
            return ""
        with _LOCK:
            if engine is _RAPID_OCR:
                active_dev = str(_STATE.get("active_device") or "cpu")
                exec_pool = _CUDA_EXECUTOR if active_dev == "cuda" else None
                sem_obj = _RAPID_CONCURRENCY
                gen = _ENGINE_GEN
            elif any(ref() is engine for ref in _RETIRED_ENGINE_REFS):
                if _RAPID_OCR is None:
                    return None
                engine = _RAPID_OCR
                active_dev = str(_STATE.get("active_device") or "cpu")
                exec_pool = _CUDA_EXECUTOR if active_dev == "cuda" else None
                sem_obj = _RAPID_CONCURRENCY
                gen = _ENGINE_GEN
            else:
                active_dev = "cpu"
                exec_pool = None
                sem_obj = None
                gen = _ENGINE_GEN

        try:
            output = _invoke_rapidocr(
                engine, arr, device=active_dev, cuda_executor=exec_pool, sem=sem_obj
            )
        except _INFER_ERRORS as exc:
            if active_dev == "cuda" and requested_device() == "auto":
                reason = _sanitize_reason(exc)
                with _LOCK:
                    if _STATE.get("active_device") == "cpu" and _RAPID_OCR is not None:
                        cpu_engine = _RAPID_OCR
                        cpu_sem = _RAPID_CONCURRENCY
                    elif _ENGINE_GEN != gen and _STATE.get("active_device") == "unavailable":
                        return None
                    else:
                        log.warning(
                            "RapidOCR CUDA inference failed (%s); retrying once on CPU.",
                            reason,
                        )
                        try:
                            built = _build_rapidocr(use_cuda=False)
                        except (*_INFER_ERRORS, OSError, ImportError, ValueError) as cpu_exc:
                            cpu_reason = _sanitize_reason(cpu_exc)
                            _set_rapidocr_state(
                                None,
                                ready=False,
                                active_device="unavailable",
                                batch_size=requested_batch_size(),
                                fallback_reason=f"{reason}; cpu: {cpu_reason}"[:220],
                            )
                            return None
                        cpu_engine, providers, ep_opts = built[0], built[1], built[2]
                        batch_size = built[3] if len(built) > 3 else requested_batch_size()
                        _set_rapidocr_state(
                            cpu_engine,
                            ready=True,
                            active_device="cpu",
                            batch_size=batch_size,
                            providers=providers,
                            ep_opts=ep_opts,
                            fallback_reason=reason,
                            increment_fallback=True,
                        )
                        cpu_sem = _RAPID_CONCURRENCY
                output = _invoke_rapidocr(
                    cpu_engine, arr, device="cpu", cuda_executor=None, sem=cpu_sem
                )
            else:
                raise

        lines = _extract_rapidocr_lines(output)
        return "\n".join(lines)[:12000] if lines else ""
    except (*_INFER_ERRORS, ImportError, OSError, ValueError):
        if requested_device() == "cuda":
            raise
        return None


def _ocr_quality(text: str | None) -> tuple[int, int, int, int]:
    if not text or not text.strip():
        return (0, 0, 0, 1)
    pairs = extract(text)
    complete = sum(1 for bank, _ in pairs if bank)
    incomplete = len(pairs) - complete
    folded = fold(text)
    label_hits = len(
        re.findall(r"(?im)\b(?:" + LABEL + r")\b\s*(?:\([^)]*\))?\s*:", folded)
    )
    garbled = 1 if re.search(
        r"\b(?:" + LABEL + r")\b[^\n]{0,18}(?:\bct[il1]{2,}|\d[\d.\s]*,\d)",
        folded,
    ) else 0
    return (complete, incomplete, label_hits, garbled)


def _ocr_readability_score(text: str | None) -> tuple[int, int, int, int]:
    """Tie-breaker scoring holder label cleanliness, masked STK presence, STK labels, and VI text."""
    if not text or not text.strip():
        return (0, 0, 0, 0)
    folded = fold(text)
    clean_holder_hits = len(
        re.findall(
            r"(?im)^\s*(?:ten chu tai khoan|ten chu tk|chu tai khoan|chu tk|ten tai khoan|ten tk|nguoi thu huong|nguoi nhan|don vi thu huong)\s*[:：\-]\s*\S+",
            folded,
        )
    )
    masked_stk_hits = len(
        re.findall(r"(?:\b\d{2,6}[*xX•]{2,}\d{2,6}\b|[*xX•]{3,}\d{2,6})", text)
    )
    clean_stk_label_hits = len(
        re.findall(r"(?im)\b(?:" + LABEL + r")\b\s*(?:\([^)]*\))?\s*[:：]", folded)
    )
    vi_diacritic_words = len(re.findall(r"[^\x00-\x7f]+", text))
    return (clean_holder_hits, masked_stk_hits, clean_stk_label_hits, vi_diacritic_words)


def _needs_tier2(
    tier1: str | None, *, require_account: bool, qr_count: int
) -> bool:
    if not tier1 or not tier1.strip():
        return True
    complete, incomplete, label_hits, garbled = _ocr_quality(tier1)
    if require_account and (complete + incomplete) == 0:
        return True
    if incomplete > 0 or garbled:
        return True
    if qr_count > complete:
        return True
    return label_hits > complete


def recognize_with_fallback(
    blob: bytes | None = None,
    *,
    image: Image.Image | None = None,
    require_account: bool = False,
    qr_count: int = 0,
):
    """Run Tier-1 tesserocr and selectively run Tier-2 RapidOCR when quality/evidence is weak."""
    tier1 = recognize(blob, image=image)
    if not _needs_tier2(tier1, require_account=require_account, qr_count=qr_count):
        return tier1
    tier2 = recognize_rapidocr(blob, image=image)
    if tier2:
        if not tier1 or not tier1.strip():
            return tier2
        c1, inc1, _, g1 = _ocr_quality(tier1)
        c2, inc2, _, g2 = _ocr_quality(tier2)
        q1 = (c1, -inc1, -g1)
        q2 = (c2, -inc2, -g2)
        if q2 > q1:
            return tier2
        if q2 == q1 and _ocr_readability_score(tier2) > _ocr_readability_score(tier1):
            return tier2
        return tier1
    if tier1 and tier1.strip():
        return tier1
    return None if tier2 is None else ""
