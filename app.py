"""Unified cross-platform launcher for DonateGuard VN (AI + Backend + Frontend).

Strictly uses a single Python virtual environment at <repo_root>/.venv and manages
GPU/CPU ONNX Runtime setup, runtime checks, portable JDK/Node fallback, and --doctor.
"""

from __future__ import annotations

import argparse
import glob
import hashlib
import json
import os
import platform
import re
import shutil
import signal
import socket
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path
from urllib.parse import parse_qsl, unquote, urlencode, urlsplit

ROOT = Path(__file__).resolve().parent
AI_DIR = ROOT / "ai"
BACKEND_DIR = ROOT / "backend"
FRONTEND_DIR = ROOT / "frontend"
ROOT_VENV = ROOT / ".venv"
REQUIREMENTS_FILE = ROOT / "requirements.txt"
IS_WIN = os.name == "nt"

CPU_ORT_SPEC = "onnxruntime==1.26.0"
CUDA_ORT_SPEC = "onnxruntime-gpu[cuda,cudnn]==1.26.0"
NODE_LTS_VERSION = "22.14.0"


def _configure_safe_stdio() -> None:
    """Prevent UnicodeEncodeError on legacy Windows codepages (e.g. cp1258) during piped runs."""
    for stream in (sys.stdout, sys.stderr):
        reconf = getattr(stream, "reconfigure", None)
        if callable(reconf):
            try:
                reconf(errors="backslashreplace")
            except (OSError, ValueError):
                pass


def _safe_print(text: str, *, stream=None) -> None:
    target = sys.stdout if stream is None else stream
    try:
        print(text, file=target, flush=True)
    except UnicodeEncodeError:
        enc = getattr(target, "encoding", None) or "ascii"
        safe_text = text.encode(enc, errors="backslashreplace").decode(enc, errors="replace")
        print(safe_text, file=target, flush=True)


def _unsupported_ort_platform_reason(
    plat: str | None = None,
    machine: str | None = None,
    py_ver: tuple[int, int] | None = None,
) -> str | None:
    """Return a clear reason when requirements.txt pins an onnxruntime wheel missing for this host."""
    p = (sys.platform if plat is None else plat).lower()
    m = (platform.machine() if machine is None else machine).lower()
    ver = sys.version_info[:2] if py_ver is None else py_ver
    if p == "darwin" and m in {"x86_64", "i386"} and ver == (3, 12):
        return (
            "Unsupported platform for pinned onnxruntime==1.26.0: PyPI provides no macOS Intel "
            "(macosx_14_0_x86_64, Python 3.12) wheel (latest is 1.23.2). Use Windows x64, Linux "
            "x86_64, or Apple Silicon (arm64)."
        )
    return None


def _venv_python(venv_dir: Path | None = None) -> Path:
    base = venv_dir or ROOT_VENV
    return base / "Scripts" / "python.exe" if IS_WIN else base / "bin" / "python"


def _venv_bin_dir(venv_dir: Path | None = None) -> Path:
    base = venv_dir or ROOT_VENV
    return base / ("Scripts" if IS_WIN else "bin")


def _relative_worker_path(venv_py: Path) -> str:
    try:
        return venv_py.relative_to(ROOT).as_posix()
    except ValueError:
        return str(venv_py)


def _runtime_cache_dir() -> Path:
    if IS_WIN:
        base = Path(os.getenv("LOCALAPPDATA") or (Path.home() / "AppData" / "Local"))
        return base / "DonateGuard" / "runtimes"
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Caches" / "DonateGuard" / "runtimes"
    base = Path(os.getenv("XDG_CACHE_HOME") or (Path.home() / ".cache"))
    return base / "donateguard" / "runtimes"


_SECRET_ENV_KEYS = frozenset(
    {
        "DATABASE_URL",
        "SUPABASE_DB_URL",
        "SUPABASE_DB_USER",
        "SUPABASE_DB_PASSWORD",
        "IP_HASH_SALT",
        "GEMINI_API_KEY",
    }
)
_AI_ENV_KEYS = frozenset(
    {
        "DATABASE_URL",
        "GEMINI_API_KEY",
        "GEMINI_MODEL",
        "DG_DEVICE",
        "DG_OCR_DEVICE",
        "DG_EMBEDDING_DEVICE",
        "DG_OCR_CONCURRENCY",
        "DG_OCR_BATCH_SIZE",
        "DG_OCR_ARENA_STRATEGY",
        "DG_OCR_DET_MEM_MB",
        "DG_OCR_REC_MEM_MB",
        "DG_STRICT_OCR_STARTUP",
        "DG_DISABLE_EMBEDDINGS",
        "DG_OFFLINE",
        "DG_TEST_IMAGE",
        "HF_HOME",
        "HF_HUB_OFFLINE",
        "TRANSFORMERS_OFFLINE",
        "AI_HOST",
        "AI_PORT",
    }
)
_BACKEND_ENV_KEYS = frozenset(
    {
        "PORT",
        "SUPABASE_DB_URL",
        "SUPABASE_DB_USER",
        "SUPABASE_DB_PASSWORD",
        "AI_WORKER_BASE_URL",
        "CORS_ALLOWED_ORIGINS",
        "IP_HASH_SALT",
        "JAVA_HOME",
        "MAVEN_OPTS",
    }
)
_FRONTEND_ENV_KEYS = frozenset(
    {
        "PORT",
        "NEXT_PUBLIC_API_BASE_URL",
        "VITE_API_URL",
        "INTERNAL_API_BASE_URL",
        "NEXT_TELEMETRY_DISABLED",
    }
)


def _is_placeholder(value: str) -> bool:
    v = value.strip()
    if not v:
        return True
    return bool(re.search(r"<[A-Za-z0-9_.-]+>", v))


def _parse_dotenv_line(raw_line: str) -> tuple[str, str] | None:
    line = raw_line.strip()
    if not line or line.startswith("#") or "=" not in line:
        return None
    if line.startswith("export "):
        line = line[7:].strip()
    key, raw_val = line.split("=", 1)
    key = key.strip()
    if not key:
        return None
    val = raw_val.strip()
    if val and val[0] in ('"', "'"):
        quote = val[0]
        chars: list[str] = []
        escaped = False
        closed = False
        for ch in val[1:]:
            if escaped:
                chars.append(ch)
                escaped = False
            elif ch == "\\" and quote == '"':
                escaped = True
            elif ch == quote:
                closed = True
                break
            else:
                chars.append(ch)
        if closed:
            val = "".join(chars)
        else:
            val = val.strip(quote)
    else:
        for idx, ch in enumerate(val):
            if ch == "#" and (idx == 0 or val[idx - 1].isspace()):
                val = val[:idx].rstrip()
                break
    return key, val


def _derive_jdbc_url(db_url: str) -> tuple[str, str, str] | None:
    parts = urlsplit(db_url)
    if not parts.hostname:
        return None
    port = parts.port or 5432
    path = parts.path or "/postgres"
    query_items = dict(parse_qsl(parts.query, keep_blank_values=True))
    query_items.setdefault("prepareThreshold", "0")
    query_str = urlencode(query_items)
    jdbc_url = f"jdbc:postgresql://{parts.hostname}:{port}{path}?{query_str}"
    user = unquote(parts.username) if parts.username else ""
    password = unquote(parts.password) if parts.password else ""
    return jdbc_url, user, password


def load_root_env() -> dict[str, str]:
    """Load root .env into launcher env, preserving OS env vars and deriving JDBC settings."""
    env = dict(os.environ)
    env_file = ROOT / ".env"
    if env_file.exists():
        for raw_line in env_file.read_text(encoding="utf-8-sig").splitlines():
            parsed = _parse_dotenv_line(raw_line)
            if not parsed:
                continue
            key, val = parsed
            if key not in os.environ:
                env[key] = val

    db_url = env.get("DATABASE_URL", "").strip()
    if db_url and not _is_placeholder(db_url):
        derived = _derive_jdbc_url(db_url)
        if derived:
            jdbc_url, db_user, db_pass = derived
            cur_url = env.get("SUPABASE_DB_URL", "")
            cur_user = env.get("SUPABASE_DB_USER", "")
            cur_pass = env.get("SUPABASE_DB_PASSWORD", "")
            if _is_placeholder(cur_url) or (
                "aws-1-ap-northeast-1.pooler.supabase.com" in cur_url
                and _is_placeholder(cur_user)
            ):
                env["SUPABASE_DB_URL"] = jdbc_url
            if _is_placeholder(cur_user) and db_user:
                env["SUPABASE_DB_USER"] = db_user
            if _is_placeholder(cur_pass) and db_pass:
                env["SUPABASE_DB_PASSWORD"] = db_pass

    env.setdefault("AI_WORKER_BASE_URL", "http://127.0.0.1:8000")
    env.setdefault("NEXT_PUBLIC_API_BASE_URL", "http://localhost:8080")
    env.setdefault("INTERNAL_API_BASE_URL", "http://127.0.0.1:8080")
    env.setdefault("CORS_ALLOWED_ORIGINS", "http://localhost:3000,http://127.0.0.1:3000")
    env.setdefault("DG_DEVICE", "auto")
    if not env.get("DG_OCR_DEVICE", "").strip():
        env["DG_OCR_DEVICE"] = env["DG_DEVICE"]
    env.setdefault("DG_EMBEDDING_DEVICE", "cpu")
    env.setdefault("DG_OCR_BATCH_SIZE", "4")
    return env


def _base_system_env(base_env: dict[str, str]) -> dict[str, str]:
    """Keep OS/runtime variables while stripping DonateGuard application secrets."""
    return {k: v for k, v in base_env.items() if k not in _SECRET_ENV_KEYS}


def _frontend_service_env(base_env: dict[str, str]) -> dict[str, str]:
    fe_env = _base_system_env(base_env)
    for k in _FRONTEND_ENV_KEYS:
        if k in base_env:
            fe_env[k] = base_env[k]
    return fe_env


def _backend_service_env(base_env: dict[str, str], jdk_home: Path) -> dict[str, str]:
    be_env = _base_system_env(base_env)
    for k in _BACKEND_ENV_KEYS:
        if k in base_env:
            be_env[k] = base_env[k]
    be_env["JAVA_HOME"] = str(jdk_home)
    be_env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{base_env.get('PATH', '')}"
    return be_env


def _ai_service_env(base_env: dict[str, str], venv_dir: Path) -> dict[str, str]:
    ai_env = _base_system_env(base_env)
    for k in _AI_ENV_KEYS:
        if k in base_env:
            ai_env[k] = base_env[k]
    ai_env["VIRTUAL_ENV"] = str(venv_dir)
    ai_env["PATH"] = f"{_venv_bin_dir(venv_dir)}{os.pathsep}{base_env.get('PATH', '')}"
    ai_env.pop("PYTHONHOME", None)
    return ai_env


def _requested_device(env: dict[str, str]) -> str:
    raw = env.get("DG_OCR_DEVICE") or env.get("DG_DEVICE") or "auto"
    val = raw.strip().lower() or "auto"
    if val not in {"auto", "cpu", "cuda"}:
        raise RuntimeError(
            f"Unsupported DG_OCR_DEVICE/DG_DEVICE={val!r} (expected auto, cpu, or cuda)."
        )
    return val


def _manifest_sha256() -> str:
    if not REQUIREMENTS_FILE.exists():
        return ""
    return hashlib.sha256(REQUIREMENTS_FILE.read_bytes()).hexdigest()


def _pinned_requirements() -> dict[str, str]:
    pins: dict[str, str] = {}
    if not REQUIREMENTS_FILE.exists():
        return pins
    for raw in REQUIREMENTS_FILE.read_text(encoding="utf-8").splitlines():
        line = raw.split("#", 1)[0].strip()
        if not line or line.startswith("-"):
            continue
        pkg_part = line.split(";", 1)[0].strip()
        if ";" in line and 'sys_platform == "win32"' in line and not IS_WIN:
            continue
        if ";" in line and 'python_version == "3.12"' in line and sys.version_info[:2] != (3, 12):
            continue
        if "==" in pkg_part:
            name, ver = pkg_part.split("==", 1)
            pins[name.strip().lower().replace("_", "-")] = ver.strip()
    return pins


def _probe_nvidia_gpu() -> dict[str, object]:
    """Lightweight read-only NVIDIA GPU check via nvidia-smi."""
    try:
        proc = subprocess.run(
            [
                "nvidia-smi",
                "--query-gpu=name,driver_version,memory.total,compute_cap",
                "--format=csv,noheader,nounits",
            ],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return {"present": False, "compatible": False, "reason": "No NVIDIA GPU reported"}
        first = proc.stdout.strip().splitlines()[0]
        parts = [p.strip() for p in first.split(",")]
        name = parts[0] if len(parts) > 0 else ""
        driver = parts[1] if len(parts) > 1 else ""
        vram_mib = int(float(parts[2])) if len(parts) > 2 else 0
        cap_str = parts[3] if len(parts) > 3 else "0.0"
        drv_major = int(driver.split(".")[0]) if driver and driver.split(".")[0].isdigit() else 0
        cap_parts = tuple(int(x) for x in cap_str.split(".") if x.isdigit())
        arch_ok = (IS_WIN and platform.machine().lower() in {"amd64", "x86_64"}) or (
            sys.platform.startswith("linux") and platform.machine().lower() in {"x86_64", "amd64"}
        )
        compatible = bool(
            arch_ok and drv_major >= 525 and cap_parts >= (7, 0) and vram_mib >= 3072
        )
        reason = None if compatible else (
            f"Unsupported CUDA target (arch_ok={arch_ok}, driver={driver}, "
            f"cc={cap_str}, vram_mib={vram_mib})"
        )
        return {
            "present": True,
            "name": name,
            "driver": driver,
            "vram_mib": vram_mib,
            "compute_cap": cap_str,
            "compatible": compatible,
            "reason": reason,
        }
    except (OSError, subprocess.SubprocessError, ValueError):
        return {"present": False, "compatible": False, "reason": "nvidia-smi not found"}


def _inspect_venv_health(venv_py: Path, env: dict[str, str]) -> dict[str, object]:
    """Validate installed distributions, single-ORT invariant, and core imports in ROOT/.venv."""
    pins = _pinned_requirements()
    code = """
import importlib, importlib.metadata as md, json, sys
pins = json.loads(sys.argv[1])
installed = {d.metadata['Name'].lower().replace('_', '-'): d.version for d in md.distributions()}
mismatches = [
    f'{k}:{installed.get(k)}!={v}'
    for k, v in pins.items()
    if k != 'onnxruntime' and installed.get(k) != v
]
ort_cpu = installed.get('onnxruntime')
ort_gpu = installed.get('onnxruntime-gpu')
imp_err = None
ort_provs = []
try:
    for m in ('fastapi', 'uvicorn', 'zxingcpp', 'rapidocr', 'PIL', 'psycopg', 'onnxruntime'):
        mod = importlib.import_module(m)
        if m == 'onnxruntime':
            ort_provs = list(mod.get_available_providers())
except Exception as exc:
    imp_err = f'{type(exc).__name__}: {exc}'
print(json.dumps({
    'prefix': sys.prefix,
    'mismatches': mismatches,
    'ort_cpu': ort_cpu,
    'ort_gpu': ort_gpu,
    'ort_providers': ort_provs,
    'import_error': imp_err,
}))
"""
    try:
        proc = subprocess.run(
            [str(venv_py), "-c", code, json.dumps(pins)],
            capture_output=True,
            text=True,
            timeout=25,
            check=False,
            env=env,
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return {"ok": False, "reason": f"probe_exit_{proc.returncode}"}
        data = json.loads(proc.stdout.strip().splitlines()[-1])
        ort_cpu = data.get("ort_cpu")
        ort_gpu = data.get("ort_gpu")
        both_ort = bool(ort_cpu and ort_gpu)
        no_ort = not (ort_cpu or ort_gpu)
        ok = (
            not data.get("mismatches")
            and not data.get("import_error")
            and not both_ort
            and not no_ort
        )
        return {**data, "both_ort": both_ort, "no_ort": no_ort, "ok": ok}
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
        return {"ok": False, "reason": f"{type(exc).__name__}: {exc}"}


def _probe_cuda_ocr_subprocess(venv_py: Path, env: dict[str, str]) -> tuple[bool, str | None]:
    """Run real RapidOCR Det+Rec warmup on CUDA inside ROOT/.venv with a strict timeout."""
    probe_env = _worker_env(env, ROOT_VENV)
    probe_env["DG_DEVICE"] = "cuda"
    probe_env["DG_OCR_DEVICE"] = "cuda"
    script = (
        "import json; from app import ocr; "
        "st = ocr.warmup_ocr(); "
        "print(json.dumps(st))"
    )
    try:
        proc = subprocess.run(
            [str(venv_py), "-c", script],
            cwd=str(AI_DIR),
            env=probe_env,
            capture_output=True,
            text=True,
            timeout=60,
            check=False,
        )
        if proc.returncode != 0:
            detail = (proc.stderr or proc.stdout or f"exit {proc.returncode}").strip().splitlines()[-1]
            return False, detail[:220]
        data = json.loads(proc.stdout.strip().splitlines()[-1])
        if data.get("active_device") != "cuda":
            return False, str(data.get("fallback_reason") or "CUDA inactive in OCR probe")
        return True, None
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
        return False, f"{type(exc).__name__}: {exc}"[:220]


def _run_pip_check(venv_py: Path, env: dict[str, str]) -> tuple[bool, str]:
    proc = subprocess.run(
        [str(venv_py), "-m", "pip", "check"],
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
        env=env,
    )
    out = (proc.stdout or proc.stderr or "").strip()
    return proc.returncode == 0, out


def _acquire_setup_lock(lock_path: Path, timeout_s: float = 300.0) -> None:
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    deadline = time.monotonic() + timeout_s
    while True:
        try:
            fd = os.open(str(lock_path), os.O_CREAT | os.O_EXCL | os.O_WRONLY)
            os.write(fd, str(os.getpid()).encode("ascii"))
            os.close(fd)
            return
        except FileExistsError:
            if time.monotonic() > deadline:
                raise RuntimeError(f"Timed out waiting for setup lock {lock_path}") from None
            time.sleep(0.5)


def _worker_env(base_env: dict[str, str], venv_dir: Path) -> dict[str, str]:
    return _ai_service_env(base_env, venv_dir)


def _install_cuda_ort_safely(venv_py: Path, env: dict[str, str]) -> tuple[bool, str | None]:
    """Download CUDA ORT wheels first so a transient failure never removes working CPU ORT."""
    with tempfile.TemporaryDirectory() as wheel_dir:
        dl = subprocess.run(
            [str(venv_py), "-m", "pip", "download", "-d", wheel_dir, CUDA_ORT_SPEC],
            check=False,
            env=env,
        )
        if dl.returncode != 0:
            return False, "Failed to download onnxruntime-gpu[cuda,cudnn]==1.26.0"
        subprocess.run(
            [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime"],
            check=False,
            env=env,
        )
        inst = subprocess.run(
            [
                str(venv_py),
                "-m",
                "pip",
                "install",
                "--no-index",
                "--find-links",
                wheel_dir,
                CUDA_ORT_SPEC,
            ],
            check=False,
            env=env,
        )
        if inst.returncode != 0:
            subprocess.run(
                [str(venv_py), "-m", "pip", "install", CPU_ORT_SPEC],
                check=False,
                env=env,
            )
            return False, "Failed to install downloaded onnxruntime-gpu wheels"
    return True, None


def ensure_ai_python(env: dict[str, str]) -> Path:
    """Strictly ensure ROOT/.venv exists, matches requirements.txt, and resolves CPU/CUDA ORT."""
    plat_reason = _unsupported_ort_platform_reason()
    if plat_reason:
        raise RuntimeError(plat_reason)
    venv_py = _venv_python(ROOT_VENV)
    state_file = ROOT_VENV / ".dg_env_state.json"
    lock_file = ROOT_VENV / ".dg_setup.lock"
    req_dev = _requested_device(env)
    retry_cuda = env.get("DG_RETRY_CUDA", "").strip().lower() in {"1", "true", "yes"}
    manifest_hash = _manifest_sha256()
    py_mm = f"{sys.version_info[0]}.{sys.version_info[1]}"
    plat = f"{sys.platform}_{platform.machine().lower()}"

    # Fast path when fingerprint, requested device, and health probe match without invoking pip
    if venv_py.exists() and state_file.exists():
        try:
            state = json.loads(state_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            state = {}
        same_manifest = (
            state.get("manifest_sha256") == manifest_hash
            and state.get("python_mm") == py_mm
            and state.get("platform") == plat
            and state.get("verified") is True
        )
        state_req = state.get("requested_device")
        same_device_intent = (
            state_req == req_dev
            or (state_req is None and req_dev == "cpu" and state.get("mode") == "cpu")
            or (state_req is None and req_dev == "auto" and state.get("mode") == "gpu-cu12")
        )
        cuda_already_failed = (
            req_dev == "auto"
            and state.get("cuda_failed_manifest") == manifest_hash
            and not retry_cuda
        )
        if same_manifest and (same_device_intent or cuda_already_failed):
            health = _inspect_venv_health(venv_py, env)
            if health.get("ok"):
                if req_dev == "cuda" and not health.get("ort_gpu"):
                    pass
                else:
                    return venv_py

    _acquire_setup_lock(lock_file)
    try:
        created = False
        if not venv_py.exists():
            print(f"[APP] Creating virtual environment at {ROOT_VENV} ...", flush=True)
            subprocess.run([sys.executable, "-m", "venv", str(ROOT_VENV)], check=True, env=env)
            created = True

        health = {"ok": False} if created else _inspect_venv_health(venv_py, env)
        if created or health.get("mismatches") or health.get("import_error") or health.get("no_ort"):
            print("[APP] Installing Python dependencies from requirements.txt ...", flush=True)
            subprocess.run(
                [str(venv_py), "-m", "pip", "install", "-r", str(REQUIREMENTS_FILE)],
                check=True,
                env=env,
            )
            health = _inspect_venv_health(venv_py, env)

        fallback_reason: str | None = None
        active_mode = "gpu-cu12" if health.get("ort_gpu") else "cpu"
        cuda_failed_manifest: str | None = None
        gpu = _probe_nvidia_gpu() if req_dev != "cpu" else {"present": False, "compatible": False}
        want_cuda = req_dev == "cuda" or (req_dev == "auto" and bool(gpu.get("compatible")))

        # Ensure only one ONNX Runtime distribution occupies the namespace
        if health.get("both_ort"):
            if want_cuda:
                subprocess.run(
                    [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime"],
                    check=False,
                    env=env,
                )
                subprocess.run(
                    [
                        str(venv_py),
                        "-m",
                        "pip",
                        "install",
                        "--force-reinstall",
                        "--no-deps",
                        "onnxruntime-gpu==1.26.0",
                    ],
                    check=False,
                    env=env,
                )
            else:
                subprocess.run(
                    [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime-gpu"],
                    check=False,
                    env=env,
                )
                subprocess.run(
                    [
                        str(venv_py),
                        "-m",
                        "pip",
                        "install",
                        "--force-reinstall",
                        "--no-deps",
                        CPU_ORT_SPEC,
                    ],
                    check=True,
                    env=env,
                )
            health = _inspect_venv_health(venv_py, env)

        if req_dev == "cpu":
            if not (health.get("ort_cpu") or health.get("ort_gpu")):
                subprocess.run(
                    [str(venv_py), "-m", "pip", "install", CPU_ORT_SPEC], check=True, env=env
                )
            active_mode = "cpu"
        else:
            if want_cuda:
                if not health.get("ort_gpu"):
                    print("[APP] Configuring onnxruntime-gpu (CUDA 12 / cuDNN 9) ...", flush=True)
                    ok_dl, dl_err = _install_cuda_ort_safely(venv_py, env)
                    if not ok_dl:
                        fallback_reason = dl_err
                if fallback_reason is None:
                    pip_ok, pip_msg = _run_pip_check(venv_py, env)
                    if not pip_ok:
                        fallback_reason = f"pip check failed: {pip_msg[:180]}"
                if fallback_reason is None:
                    cuda_ok, cuda_err = _probe_cuda_ocr_subprocess(venv_py, env)
                    if cuda_ok:
                        active_mode = "gpu-cu12"
                    else:
                        fallback_reason = cuda_err or "CUDA OCR probe failed"

                if fallback_reason is not None:
                    if req_dev == "cuda":
                        raise RuntimeError(f"DG_DEVICE=cuda setup failed: {fallback_reason}")
                    print(
                        f"[APP] CUDA unavailable ({fallback_reason}); falling back to CPU ONNX Runtime.",
                        flush=True,
                    )
                    cuda_failed_manifest = manifest_hash
                    health_now = _inspect_venv_health(venv_py, env)
                    if health_now.get("ort_gpu") or not health_now.get("ort_cpu"):
                        subprocess.run(
                            [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime-gpu"],
                            check=False,
                            env=env,
                        )
                        subprocess.run(
                            [str(venv_py), "-m", "pip", "install", CPU_ORT_SPEC],
                            check=True,
                            env=env,
                        )
                    active_mode = "cpu"
            else:
                active_mode = "cpu"
                if gpu.get("present") and gpu.get("reason"):
                    fallback_reason = str(gpu["reason"])

        pip_ok, pip_msg = _run_pip_check(venv_py, env)
        if not pip_ok:
            raise RuntimeError(f"pip check failed in {ROOT_VENV}: {pip_msg}")

        state_file.write_text(
            json.dumps(
                {
                    "manifest_sha256": manifest_hash,
                    "python_mm": py_mm,
                    "platform": plat,
                    "requested_device": req_dev,
                    "mode": active_mode,
                    "fallback_reason": fallback_reason,
                    "cuda_failed_manifest": cuda_failed_manifest,
                    "verified": True,
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        return venv_py
    finally:
        lock_file.unlink(missing_ok=True)


def _java_major(java_exe: Path) -> int | None:
    try:
        proc = subprocess.run(
            [str(java_exe), "-version"],
            check=False,
            capture_output=True,
            text=True,
            timeout=5,
        )
        out = (proc.stderr or "") + (proc.stdout or "")
        match = re.search(r'version "(\d+)', out)
        return int(match.group(1)) if match else None
    except (OSError, subprocess.SubprocessError):
        return None


def _safe_extract_archive(archive_path: Path, dest_dir: Path) -> None:
    """Extract ZIP/TAR archive safely, allowing only intra-root relative symlinks (e.g. Node bin/npm)."""
    dest_resolved = dest_dir.resolve()
    dest_dir.mkdir(parents=True, exist_ok=True)

    if archive_path.suffix.lower() == ".zip":
        with zipfile.ZipFile(archive_path, "r") as zf:
            for info in zf.infolist():
                target = (dest_dir / info.filename).resolve()
                if not target.is_relative_to(dest_resolved):
                    raise ValueError(f"Blocked unsafe zip path: {info.filename}")
                mode = info.external_attr >> 16
                if (mode & 0o170000) == 0o120000:
                    raise ValueError(f"Blocked symlink entry in zip: {info.filename}")
            zf.extractall(dest_dir)
    else:
        with tarfile.open(archive_path, "r:*") as tf:
            members = tf.getmembers()
            deferred_links: list[tarfile.TarInfo] = []
            for member in members:
                if member.name.startswith("/") or member.name.startswith("\\"):
                    raise ValueError(f"Blocked absolute tar path: {member.name}")
                target = (dest_dir / member.name).resolve()
                if not target.is_relative_to(dest_resolved):
                    raise ValueError(f"Blocked unsafe tar path: {member.name}")
                if member.issym() or member.islnk():
                    link_raw = member.linkname
                    if not link_raw or link_raw.startswith(("/", "\\")):
                        raise ValueError(f"Blocked absolute tar link: {member.name} -> {link_raw}")
                    if member.issym():
                        link_target = (target.parent / link_raw).resolve()
                    else:
                        link_target = (dest_dir / link_raw).resolve()
                    if not link_target.is_relative_to(dest_resolved):
                        raise ValueError(
                            f"Blocked escaping tar link: {member.name} -> {link_raw}"
                        )
                    deferred_links.append(member)
                elif not (member.isreg() or member.isdir()):
                    raise ValueError(f"Blocked special tar entry: {member.name}")

            for member in members:
                if member.issym() or member.islnk():
                    continue
                tf.extract(member, dest_dir, filter="data")

            for link_member in deferred_links:
                try:
                    tf.extract(link_member, dest_dir, filter="fully_trusted")
                except OSError:
                    # Windows without symlink privilege uses npm-cli.js fallback cleanly.
                    if not IS_WIN:
                        raise


def _download_verified(url: str, dest: Path, expected_sha256: str) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists():
        digest = hashlib.sha256(dest.read_bytes()).hexdigest().lower()
        if digest == expected_sha256.lower():
            return dest
        dest.unlink(missing_ok=True)

    tmp = dest.with_suffix(dest.suffix + ".part")
    h = hashlib.sha256()
    with urllib.request.urlopen(url, timeout=120.0) as resp, tmp.open("wb") as out:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            h.update(chunk)
    actual = h.hexdigest().lower()
    if actual != expected_sha256.lower():
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"SHA-256 mismatch for {dest.name}: {actual} != {expected_sha256}")
    tmp.replace(dest)
    return dest


def _bootstrap_jdk25() -> Path | None:
    cache_root = _runtime_cache_dir() / "jdk25"
    exe_name = "java.exe" if IS_WIN else "java"
    for existing in cache_root.glob("**/bin/" + exe_name):
        if (_java_major(existing) or 0) >= 25:
            return existing.parent.parent

    os_name = "windows" if IS_WIN else ("mac" if sys.platform == "darwin" else "linux")
    mach = platform.machine().lower()
    arch = "aarch64" if mach in {"arm64", "aarch64"} else "x64"
    api_url = (
        f"https://api.adoptium.net/v3/assets/latest/25/hotspot"
        f"?architecture={arch}&image_type=jdk&os={os_name}&vendor=eclipse"
    )
    req = urllib.request.Request(api_url, headers={"User-Agent": "DonateGuard-Launcher/1.0"})
    with urllib.request.urlopen(req, timeout=30.0) as resp:
        assets = json.loads(resp.read().decode("utf-8"))
    if not assets:
        return None
    pkg = assets[0]["binary"]["package"]
    dl_url = pkg["link"]
    sha = pkg["checksum"]
    filename = pkg["name"]
    print(f"[APP] Downloading portable Temurin JDK 25 ({filename}) ...", flush=True)
    archive = _download_verified(dl_url, cache_root / filename, sha)
    _safe_extract_archive(archive, cache_root / "unpacked")
    for exe in (cache_root / "unpacked").glob("**/bin/" + exe_name):
        if (_java_major(exe) or 0) >= 25:
            return exe.parent.parent
    return None


def find_jdk25(env: dict[str, str], *, allow_bootstrap: bool = False) -> Path | None:
    """Locate an installed JDK 25+ or bootstrap a portable Temurin JDK 25 in user cache."""
    candidates: list[Path] = []
    if env.get("JAVA_HOME"):
        candidates.append(Path(env["JAVA_HOME"]))
    if IS_WIN:
        for pattern in (
            r"C:\Program Files\Eclipse Adoptium\jdk-25*",
            r"C:\Program Files\Java\jdk-25*",
            r"C:\Program Files\Microsoft\jdk-25*",
            r"C:\Program Files\Zulu\zulu-25*",
        ):
            candidates.extend(Path(p) for p in sorted(glob.glob(pattern), reverse=True))
    else:
        for pattern in (
            "/Library/Java/JavaVirtualMachines/*25*/Contents/Home",
            "/usr/lib/jvm/*25*",
        ):
            candidates.extend(Path(p) for p in sorted(glob.glob(pattern), reverse=True))

    exe_name = "java.exe" if IS_WIN else "java"
    for home in candidates:
        java_exe = home / "bin" / exe_name
        if java_exe.exists() and (_java_major(java_exe) or 0) >= 25:
            return home

    on_path = shutil.which("java", path=env.get("PATH"))
    if on_path and (_java_major(Path(on_path)) or 0) >= 25:
        return Path(on_path).resolve().parent.parent

    cache_root = _runtime_cache_dir() / "jdk25"
    for existing in cache_root.glob("**/bin/" + exe_name):
        if (_java_major(existing) or 0) >= 25:
            return existing.parent.parent

    if allow_bootstrap:
        return _bootstrap_jdk25()
    return None


def _node_major(node_exe: str | Path) -> int | None:
    try:
        proc = subprocess.run(
            [str(node_exe), "-v"],
            check=False,
            capture_output=True,
            text=True,
            timeout=5,
        )
        m = re.match(r"v(\d+)", (proc.stdout or "").strip())
        return int(m.group(1)) if m else None
    except (OSError, subprocess.SubprocessError):
        return None


def _bootstrap_node() -> Path | None:
    cache_root = _runtime_cache_dir() / f"node-v{NODE_LTS_VERSION}"
    node_bin = "node.exe" if IS_WIN else "node"
    for existing in cache_root.glob("**/" + node_bin):
        if (_node_major(existing) or 0) >= 20:
            return existing.parent

    mach = platform.machine().lower()
    arch = "arm64" if mach in {"arm64", "aarch64"} else "x64"
    if IS_WIN:
        filename = f"node-v{NODE_LTS_VERSION}-win-{arch}.zip"
    elif sys.platform == "darwin":
        filename = f"node-v{NODE_LTS_VERSION}-darwin-{arch}.tar.gz"
    else:
        filename = f"node-v{NODE_LTS_VERSION}-linux-{arch}.tar.xz"

    base_url = f"https://nodejs.org/dist/v{NODE_LTS_VERSION}"
    with urllib.request.urlopen(f"{base_url}/SHASUMS256.txt", timeout=20.0) as resp:
        sums = resp.read().decode("utf-8")
    expected_sha = ""
    for line in sums.splitlines():
        cols = line.split()
        if len(cols) == 2 and cols[1] == filename:
            expected_sha = cols[0]
            break
    if not expected_sha:
        return None

    print(f"[APP] Downloading portable Node.js v{NODE_LTS_VERSION} ({filename}) ...", flush=True)
    archive = _download_verified(f"{base_url}/{filename}", cache_root / filename, expected_sha)
    _safe_extract_archive(archive, cache_root / "unpacked")
    for exe in (cache_root / "unpacked").glob("**/" + node_bin):
        if (_node_major(exe) or 0) >= 20:
            return exe.parent
    return None


def find_node_dir(env: dict[str, str], *, allow_bootstrap: bool = False) -> Path | None:
    on_path = shutil.which("node", path=env.get("PATH"))
    if on_path and (_node_major(on_path) or 0) >= 20:
        return Path(on_path).resolve().parent

    cache_root = _runtime_cache_dir() / f"node-v{NODE_LTS_VERSION}"
    node_bin = "node.exe" if IS_WIN else "node"
    for existing in cache_root.glob("**/" + node_bin):
        if (_node_major(existing) or 0) >= 20:
            return existing.parent

    if allow_bootstrap:
        return _bootstrap_node()
    return None


def ensure_frontend_deps(env: dict[str, str]) -> tuple[list[str], dict[str, str]]:
    node_dir = find_node_dir(env, allow_bootstrap=True)
    fe_env = _frontend_service_env(env)
    if node_dir:
        fe_env["PATH"] = f"{node_dir}{os.pathsep}{fe_env.get('PATH', '')}"
    npm_cmd = shutil.which("npm.cmd" if IS_WIN else "npm", path=fe_env.get("PATH")) or shutil.which(
        "npm", path=fe_env.get("PATH")
    )
    if npm_cmd:
        npm_prefix = [npm_cmd]
    elif node_dir:
        node_exe = node_dir / ("node.exe" if IS_WIN else "node")
        npm_cli = node_dir.parent / "lib" / "node_modules" / "npm" / "bin" / "npm-cli.js"
        if node_exe.exists() and npm_cli.exists():
            npm_prefix = [str(node_exe), str(npm_cli)]
        else:
            raise RuntimeError("Node.js >= 20 / npm not found and portable bootstrap failed.")
    else:
        raise RuntimeError("Node.js >= 20 / npm not found and portable bootstrap failed.")

    lock_path = FRONTEND_DIR / "package-lock.json"
    lock_sha = hashlib.sha256(lock_path.read_bytes()).hexdigest() if lock_path.exists() else ""
    marker = FRONTEND_DIR / "node_modules" / ".dg_lock_sha256"
    current_marker = marker.read_text(encoding="utf-8").strip() if marker.exists() else ""

    if not (FRONTEND_DIR / "node_modules").exists() or (lock_sha and current_marker != lock_sha):
        cmd = [*npm_prefix, "ci" if lock_path.exists() else "install"]
        print(f"[APP] Running {' '.join(cmd)} in frontend/ ...", flush=True)
        subprocess.run(cmd, cwd=str(FRONTEND_DIR), check=True, env=fe_env)
        if lock_sha and (FRONTEND_DIR / "node_modules").exists():
            marker.write_text(lock_sha, encoding="utf-8")
    return npm_prefix, fe_env


def _port_in_use(host: str, port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.settimeout(0.5)
        return sock.connect_ex((host, port)) == 0


def _ensure_ports_free(run_ai: bool, run_backend: bool, run_frontend: bool) -> None:
    checks = []
    if run_ai:
        checks.append(("AI Worker", "127.0.0.1", 8000))
    if run_backend:
        checks.append(("Backend API", "127.0.0.1", 8080))
    if run_frontend:
        checks.append(("Frontend", "127.0.0.1", 3000))
    busy = [f"{name} ({host}:{port})" for name, host, port in checks if _port_in_use(host, port)]
    if busy:
        raise RuntimeError(
            "Required port(s) already in use: "
            + ", ".join(busy)
            + ". Stop the existing service cleanly and retry."
        )


def stream_output(prefix: str, pipe) -> None:
    try:
        for line in iter(pipe.readline, ""):
            text = line.rstrip("\r\n")
            if text:
                _safe_print(f"[{prefix}] {text}")
    finally:
        pipe.close()


def spawn_service(name: str, cmd: list[str], cwd: Path, env: dict[str, str]) -> subprocess.Popen:
    kwargs: dict[str, object] = {
        "cwd": str(cwd),
        "env": env,
        "stdout": subprocess.PIPE,
        "stderr": subprocess.STDOUT,
        "text": True,
        "encoding": "utf-8",
        "errors": "replace",
    }
    if IS_WIN:
        kwargs["creationflags"] = subprocess.CREATE_NEW_PROCESS_GROUP
    else:
        kwargs["start_new_session"] = True
    proc = subprocess.Popen(cmd, **kwargs)  # type: ignore[arg-type]
    t = threading.Thread(target=stream_output, args=(name, proc.stdout), daemon=True)
    t.start()
    return proc


def stop_service(name: str, proc: subprocess.Popen | None) -> None:
    if proc is None or proc.poll() is not None:
        return
    print(f"[APP] Stopping {name} (PID {proc.pid}) ...", flush=True)
    if IS_WIN:
        subprocess.run(
            ["taskkill", "/PID", str(proc.pid), "/T", "/F"],
            capture_output=True,
            check=False,
        )
    else:
        try:
            os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
        except OSError:
            proc.terminate()
    try:
        proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        proc.kill()


def _validate_ai_ready(status: int, body: bytes) -> bool:
    if status == 503:
        raise RuntimeError(f"AI Worker reported degraded readiness: {body.decode('utf-8', 'replace')}")
    if status != 200:
        return False
    data = json.loads(body.decode("utf-8"))
    if data.get("status") != "ready" or not (data.get("ocr") or {}).get("ready"):
        raise RuntimeError(f"AI Worker readiness check failed: {data}")
    return True


def _validate_backend_health(status: int, body: bytes) -> bool:
    if status != 200:
        return False
    data = json.loads(body.decode("utf-8"))
    return data.get("status") == "UP"


def wait_http(
    name: str,
    url: str,
    timeout_s: int,
    proc: subprocess.Popen,
    *,
    validator=None,
) -> None:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            raise RuntimeError(f"{name} exited early with code {proc.returncode}")
        try:
            with urllib.request.urlopen(url, timeout=2.0) as resp:
                body = resp.read()
                if validator is not None:
                    if validator(resp.status, body):
                        print(f"[APP] {name} ready at {url}", flush=True)
                        return
                elif 200 <= resp.status < 400:
                    print(f"[APP] {name} ready at {url}", flush=True)
                    return
        except urllib.error.HTTPError as exc:
            if validator is not None and exc.code == 503:
                body = exc.read()
                validator(exc.code, body)
        except (urllib.error.URLError, OSError, json.JSONDecodeError):
            pass
        time.sleep(0.75)
    raise TimeoutError(f"Timed out waiting for {name} at {url}")


def _require(cond: bool, msg: str) -> None:
    if not cond:
        raise RuntimeError(msg)


def _post_multipart(url: str, fields: dict[str, str], timeout: float = 20.0) -> tuple[int, dict]:
    boundary = "----DonateGuardSmokeBoundary7d9f"
    chunks: list[bytes] = []
    for key, val in fields.items():
        chunks.append(f"--{boundary}\r\n".encode())
        chunks.append(f'Content-Disposition: form-data; name="{key}"\r\n\r\n'.encode())
        chunks.append(val.encode("utf-8") + b"\r\n")
    chunks.append(f"--{boundary}--\r\n".encode())
    body = b"".join(chunks)
    req = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def run_smoke(run_ai: bool, run_backend: bool, run_frontend: bool) -> None:
    print("[SMOKE] Running E2E smoke checks ...", flush=True)
    if run_ai:
        with urllib.request.urlopen("http://127.0.0.1:8000/health", timeout=5.0) as r:
            health_body = json.loads(r.read().decode("utf-8"))
            _require(
                r.status == 200 and health_body.get("status") == "ok",
                f"Unexpected /health payload: {health_body}",
            )
        with urllib.request.urlopen("http://127.0.0.1:8000/ready", timeout=5.0) as r:
            ready_body = json.loads(r.read().decode("utf-8"))
            _require(
                r.status == 200 and ready_body.get("status") == "ready",
                f"Unexpected /ready payload: {ready_body}",
            )
        ext_status, ext_body = _post_multipart(
            "http://127.0.0.1:8000/v1/extract",
            {"text": "Quy Hy vong - STK 73007300602 TPBank"},
        )
        _require(
            ext_status == 200 and len(ext_body.get("text_stks") or []) >= 1,
            f"Unexpected AI /v1/extract smoke response: {ext_body}",
        )
        print(
            f"[SMOKE] AI /health, /ready & /v1/extract -> OK (device={ready_body['ocr']['active_device']})",
            flush=True,
        )

    if run_backend:
        with urllib.request.urlopen("http://127.0.0.1:8080/actuator/health", timeout=5.0) as r:
            be_health = json.loads(r.read().decode("utf-8"))
            _require(
                r.status == 200 and be_health.get("status") == "UP",
                f"Unexpected backend /actuator/health: {be_health}",
            )
        with urllib.request.urlopen("http://127.0.0.1:8080/api/v1/whitelists", timeout=10.0) as r:
            wl = json.loads(r.read().decode("utf-8"))
            _require(len(wl) >= 10, f"Expected >=10 whitelists, got {len(wl)}")
        with urllib.request.urlopen("http://127.0.0.1:8080/api/v1/campaigns", timeout=10.0) as r:
            camps = json.loads(r.read().decode("utf-8"))
            _require(len(camps) >= 4, f"Expected >=4 campaigns, got {len(camps)}")
        status, scan = _post_multipart(
            "http://127.0.0.1:8080/api/v1/scans/verify",
            {
                "text": "Quy Hy vong - Anh sang hoc duong - STK 73007300602 TPBank",
                "enable_ai": "false",
            },
        )
        _require(
            status == 200 and scan.get("risk_status") == "VERIFIED_OFFICIAL",
            f"Unexpected backend /verify result: {scan}",
        )
        print(
            f"[SMOKE] Backend E2E -> whitelists={len(wl)}, campaigns={len(camps)}, "
            f"verify={scan['risk_status']}",
            flush=True,
        )

    if run_frontend:
        with urllib.request.urlopen("http://localhost:3000", timeout=10.0) as r:
            _require(r.status == 200, f"Frontend returned HTTP {r.status}")
        print("[SMOKE] Frontend http://localhost:3000 -> HTTP 200 OK", flush=True)


def _probe_db_readonly(venv_py: Path, env: dict[str, str]) -> dict[str, object]:
    """Perform a read-only schema/seed check on DATABASE_URL without exposing connection secrets."""
    db_url = (env.get("DATABASE_URL") or "").strip()
    if not db_url or _is_placeholder(db_url):
        return {
            "configured": False,
            "reachable": None,
            "schema_ready": None,
            "missing_tables": [],
            "whitelist_count": None,
            "campaign_count": None,
            "remediation": (
                "Set DATABASE_URL in root .env for full-stack mode (AI-only mode works without DB)."
            ),
            "error": None,
        }
    if not venv_py.exists():
        return {
            "configured": True,
            "reachable": None,
            "schema_ready": False,
            "missing_tables": [],
            "whitelist_count": None,
            "campaign_count": None,
            "remediation": "Create root .venv first (run `python app.py --only ai --smoke`).",
            "error": "root .venv missing",
        }
    probe_code = """
import json, os
import psycopg

required = ("official_whitelists", "verified_campaigns", "reported_clones", "scan_audit_logs")
url = os.environ.get("DATABASE_URL", "")
try:
    with psycopg.connect(
        url,
        connect_timeout=3,
        options="-c default_transaction_read_only=on -c statement_timeout=3000",
    ) as conn:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT " + ", ".join(f"to_regclass('public.{t}') IS NOT NULL" for t in required)
            )
            row = cur.fetchone() or (False,) * len(required)
            missing = [t for t, ok in zip(required, row) if not ok]
            wl_cnt = None
            camp_cnt = None
            if not missing:
                cur.execute("SELECT COUNT(*) FROM public.official_whitelists WHERE is_active = true")
                wl_cnt = int(cur.fetchone()[0])
                cur.execute("SELECT COUNT(*) FROM public.verified_campaigns")
                camp_cnt = int(cur.fetchone()[0])
    print(json.dumps({
        "reachable": True,
        "missing_tables": missing,
        "whitelist_count": wl_cnt,
        "campaign_count": camp_cnt,
    }))
except Exception as exc:
    print(json.dumps({
        "reachable": False,
        "missing_tables": [],
        "whitelist_count": None,
        "campaign_count": None,
        "error": type(exc).__name__,
    }))
"""
    probe_env = _base_system_env(env)
    probe_env["DATABASE_URL"] = db_url
    try:
        proc = subprocess.run(
            [str(venv_py), "-c", probe_code],
            env=probe_env,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        if proc.returncode != 0 or not (proc.stdout or "").strip():
            return {
                "configured": True,
                "reachable": False,
                "schema_ready": False,
                "missing_tables": [],
                "whitelist_count": None,
                "campaign_count": None,
                "remediation": (
                    "Ensure PostgreSQL is reachable and psycopg is installed in root .venv."
                ),
                "error": f"probe_exit_{proc.returncode}",
            }
        data = json.loads(proc.stdout.strip().splitlines()[-1])
        reachable = bool(data.get("reachable"))
        missing = list(data.get("missing_tables") or [])
        wl_cnt = data.get("whitelist_count")
        camp_cnt = data.get("campaign_count")
        schema_ready = reachable and not missing
        remediation = None
        if not reachable:
            remediation = (
                "Check PostgreSQL connectivity/credentials in .env or ask DB admin for a seeded test URL."
            )
        elif missing:
            remediation = (
                "Missing tables ("
                + ", ".join(missing)
                + "). Ask DB admin to apply backend/database/schema.sql then backend/database/seed/seed.sql once on a test DB."
            )
        elif (wl_cnt or 0) < 10 or (camp_cnt or 0) < 4:
            remediation = (
                "Schema exists but demo seed rows are incomplete (expected >=10 whitelists and >=4 campaigns); "
                "ask DB admin to run backend/database/seed/seed.sql once on the test DB."
            )
        return {
            "configured": True,
            "reachable": reachable,
            "schema_ready": schema_ready,
            "missing_tables": missing,
            "whitelist_count": wl_cnt,
            "campaign_count": camp_cnt,
            "remediation": remediation,
            "error": data.get("error"),
        }
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
        return {
            "configured": True,
            "reachable": False,
            "schema_ready": False,
            "missing_tables": [],
            "whitelist_count": None,
            "campaign_count": None,
            "remediation": "Database read-only check failed; verify test PostgreSQL connection.",
            "error": type(exc).__name__,
        }


def run_doctor(env: dict[str, str]) -> int:
    """Print non-sensitive environment diagnostics and return non-zero on required failures."""
    plat_reason = _unsupported_ort_platform_reason()
    venv_py = _venv_python(ROOT_VENV)
    req_dev = _requested_device(env)
    legacy_ai_venv = (AI_DIR / ".venv").exists()
    gpu = _probe_nvidia_gpu() if req_dev != "cpu" else {"present": False, "skipped": True}
    jdk25 = find_jdk25(env, allow_bootstrap=False)
    node_dir = find_node_dir(env, allow_bootstrap=False)
    db_status = _probe_db_readonly(venv_py, env)

    worker_ocr = None
    e5_device = "unknown"
    pip_check_ok = None
    health = {"ok": False, "both_ort": False, "no_ort": True}
    if venv_py.exists():
        pip_check_ok, _ = _run_pip_check(venv_py, env)
        health = _inspect_venv_health(venv_py, env)
        probe_env = _worker_env(env, ROOT_VENV)
        code = (
            "import json, sys; from app import embeddings, ocr; "
            "st = ocr.warmup_ocr(); "
            "print(json.dumps({'sys_prefix': sys.prefix, 'ocr': st, 'e5_target': embeddings._target_device()}))"
        )
        proc = subprocess.run(
            [str(venv_py), "-c", code],
            cwd=str(AI_DIR),
            env=probe_env,
            capture_output=True,
            text=True,
            timeout=60,
            check=False,
        )
        if proc.returncode == 0 and proc.stdout.strip():
            parsed = json.loads(proc.stdout.strip().splitlines()[-1])
            worker_ocr = parsed.get("ocr")
            e5_device = str(parsed.get("e5_target"))

    ocr_ready = bool(worker_ocr and worker_ocr.get("ready"))
    cuda_satisfied = req_dev != "cuda" or bool(
        worker_ocr and worker_ocr.get("active_device") == "cuda"
    )
    required_checks = {
        "supported_platform": plat_reason is None,
        "root_venv_exists": venv_py.exists(),
        "pip_check_ok": pip_check_ok is True,
        "venv_imports_and_single_ort": bool(health.get("ok")) and not bool(health.get("both_ort")),
        "ocr_ready": ocr_ready,
        "requested_device_satisfied": cuda_satisfied,
    }
    full_stack_checks = {
        "jdk25_ready": jdk25 is not None,
        "node20_plus_ready": node_dir is not None,
        "database_url_configured": not _is_placeholder(env.get("DATABASE_URL", "")),
        "supabase_db_password_configured": not _is_placeholder(env.get("SUPABASE_DB_PASSWORD", "")),
        "db_schema_ready": bool(db_status.get("schema_ready")),
    }
    optional_checks = {
        "gemini_api_key_configured": not _is_placeholder(env.get("GEMINI_API_KEY", "")),
    }
    ok = all(required_checks.values())

    report = {
        "ok": ok,
        "platform": f"{platform.system()} {platform.release()} ({platform.machine()})",
        "unsupported_platform_reason": plat_reason,
        "launcher_python": platform.python_version(),
        "root_venv_exists": ROOT_VENV.exists(),
        "worker_interpreter": _relative_worker_path(venv_py),
        "legacy_ai_venv_present": legacy_ai_venv,
        "pip_check_ok": pip_check_ok,
        "device_config": {
            "DG_DEVICE": env.get("DG_DEVICE", "auto"),
            "DG_OCR_DEVICE": env.get("DG_OCR_DEVICE", "auto"),
            "DG_EMBEDDING_DEVICE": env.get("DG_EMBEDDING_DEVICE", "cpu"),
            "DG_OCR_CONCURRENCY": env.get("DG_OCR_CONCURRENCY") or "auto(1 cuda / 2 cpu)",
            "DG_OCR_BATCH_SIZE": env.get("DG_OCR_BATCH_SIZE", "4"),
        },
        "nvidia_gpu": gpu,
        "ocr": worker_ocr,
        "e5_target_device": e5_device,
        "jdk25_ready": jdk25 is not None,
        "node20_plus_ready": node_dir is not None,
        "db": db_status,
        "env_keys_configured": {
            "DATABASE_URL": full_stack_checks["database_url_configured"],
            "SUPABASE_DB_PASSWORD": full_stack_checks["supabase_db_password_configured"],
            "GEMINI_API_KEY": optional_checks["gemini_api_key_configured"],
        },
        "checks": {
            "required": required_checks,
            "full_stack": full_stack_checks,
            "optional": optional_checks,
        },
    }
    _safe_print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if ok else 1


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run DonateGuard VN full stack from repo root.")
    parser.add_argument(
        "--only",
        choices=("all", "ai", "backend", "frontend"),
        default="all",
        help="Run only one service or all services (default: all).",
    )
    parser.add_argument("--no-backend", action="store_true", help="Skip Java Spring Backend.")
    parser.add_argument("--no-frontend", action="store_true", help="Skip Next.js Frontend.")
    parser.add_argument(
        "--smoke",
        action="store_true",
        help="Start services, run E2E smoke checks, and shut down cleanly.",
    )
    parser.add_argument(
        "--doctor",
        action="store_true",
        help="Inspect Python venv, GPU/CPU OCR status, JDK/Node, and env readiness without secrets.",
    )
    return parser.parse_args()


def main() -> int:
    _configure_safe_stdio()
    args = parse_args()
    env = load_root_env()

    if args.doctor:
        return run_doctor(env)

    run_ai = args.only in ("all", "ai")
    run_backend = args.only in ("all", "backend") and not args.no_backend
    run_frontend = args.only in ("all", "frontend") and not args.no_frontend

    _ensure_ports_free(run_ai, run_backend, run_frontend)

    procs: list[tuple[str, subprocess.Popen]] = []
    try:
        if run_ai:
            ai_py = ensure_ai_python(env)
            worker_env = _worker_env(env, ROOT_VENV)
            p_ai = spawn_service("AI", [str(ai_py), str(AI_DIR / "run.py")], AI_DIR, worker_env)
            procs.append(("AI", p_ai))
            wait_http(
                "AI Worker",
                "http://127.0.0.1:8000/ready",
                90,
                p_ai,
                validator=_validate_ai_ready,
            )

        if run_backend:
            jdk25 = find_jdk25(env, allow_bootstrap=True)
            if not jdk25:
                raise RuntimeError(
                    "JDK 25+ is required for backend/ and portable Temurin bootstrap failed."
                )
            backend_env = _backend_service_env(env, jdk25)
            mvnw = BACKEND_DIR / ("mvnw.cmd" if IS_WIN else "mvnw")
            if not IS_WIN and mvnw.exists():
                mvnw.chmod(mvnw.stat().st_mode | 0o111)
            p_be = spawn_service("BACKEND", [str(mvnw), "spring-boot:run"], BACKEND_DIR, backend_env)
            procs.append(("BACKEND", p_be))
            wait_http(
                "Backend API",
                "http://127.0.0.1:8080/actuator/health",
                150,
                p_be,
                validator=_validate_backend_health,
            )

        if run_frontend:
            npm_prefix, fe_env = ensure_frontend_deps(env)
            p_fe = spawn_service("FRONTEND", [*npm_prefix, "run", "dev"], FRONTEND_DIR, fe_env)
            procs.append(("FRONTEND", p_fe))
            wait_http("Frontend", "http://localhost:3000", 90, p_fe)

        if args.smoke:
            run_smoke(run_ai, run_backend, run_frontend)
            return 0

        print("\n=== DonateGuard VN is running ===", flush=True)
        if run_frontend:
            print("  Frontend : http://localhost:3000", flush=True)
        if run_backend:
            print("  Backend  : http://127.0.0.1:8080", flush=True)
        if run_ai:
            print("  AI Docs  : http://127.0.0.1:8000/docs", flush=True)
        print("Press Ctrl+C to stop all services.\n", flush=True)

        while True:
            for name, proc in procs:
                if proc.poll() is not None:
                    raise RuntimeError(f"{name} exited unexpectedly with code {proc.returncode}")
            time.sleep(1.0)
    except KeyboardInterrupt:
        print("\n[APP] Shutting down...", flush=True)
        return 0
    finally:
        for name, proc in reversed(procs):
            stop_service(name, proc)


if __name__ == "__main__":
    raise SystemExit(main())
