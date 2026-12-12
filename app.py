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
import threading
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path
from urllib.parse import unquote, urlsplit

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


def load_root_env() -> dict[str, str]:
    """Load root .env into child env, preserving pre-set OS env vars and special characters."""
    env = dict(os.environ)
    env_file = ROOT / ".env"
    if env_file.exists():
        for raw_line in env_file.read_text(encoding="utf-8-sig").splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            if line.startswith("export "):
                line = line[7:].strip()
            key, value = line.split("=", 1)
            key = key.strip()
            val = value.strip()
            if len(val) >= 2 and val[0] == val[-1] and val[0] in ('"', "'"):
                val = val[1:-1]
            if key and key not in os.environ:
                env[key] = val

    db_url = env.get("DATABASE_URL", "").strip()
    if db_url:
        parts = urlsplit(db_url)
        if not env.get("SUPABASE_DB_URL", "").strip() and parts.hostname:
            port = parts.port or 5432
            path = parts.path or "/postgres"
            env["SUPABASE_DB_URL"] = (
                f"jdbc:postgresql://{parts.hostname}:{port}{path}?prepareThreshold=0"
            )
        if not env.get("SUPABASE_DB_USER", "").strip() and parts.username:
            env["SUPABASE_DB_USER"] = unquote(parts.username)
        if not env.get("SUPABASE_DB_PASSWORD", "").strip() and parts.password:
            env["SUPABASE_DB_PASSWORD"] = unquote(parts.password)

    env.setdefault("AI_WORKER_BASE_URL", "http://127.0.0.1:8000")
    env.setdefault("NEXT_PUBLIC_API_BASE_URL", "http://localhost:8080")
    env.setdefault("INTERNAL_API_BASE_URL", "http://127.0.0.1:8080")
    env.setdefault("CORS_ALLOWED_ORIGINS", "http://localhost:3000,http://127.0.0.1:3000")
    env.setdefault("DG_DEVICE", "auto")
    env.setdefault("DG_OCR_DEVICE", env["DG_DEVICE"])
    env.setdefault("DG_EMBEDDING_DEVICE", "cpu")
    env.setdefault("DG_OCR_BATCH_SIZE", "4")
    return env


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
try:
    for m in ('fastapi', 'uvicorn', 'zxingcpp', 'rapidocr', 'PIL', 'psycopg'):
        importlib.import_module(m)
except Exception as exc:
    imp_err = f'{type(exc).__name__}: {exc}'
print(json.dumps({
    'prefix': sys.prefix,
    'mismatches': mismatches,
    'ort_cpu': ort_cpu,
    'ort_gpu': ort_gpu,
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
    worker_env = dict(base_env)
    worker_env["VIRTUAL_ENV"] = str(venv_dir)
    worker_env["PATH"] = f"{_venv_bin_dir(venv_dir)}{os.pathsep}{base_env.get('PATH', '')}"
    worker_env.pop("PYTHONHOME", None)
    return worker_env


def ensure_ai_python(env: dict[str, str]) -> Path:
    """Strictly ensure ROOT/.venv exists, matches requirements.txt, and resolves CPU/CUDA ORT."""
    venv_py = _venv_python(ROOT_VENV)
    state_file = ROOT_VENV / ".dg_env_state.json"
    lock_file = ROOT_VENV / ".dg_setup.lock"
    req_dev = _requested_device(env)
    manifest_hash = _manifest_sha256()
    py_mm = f"{sys.version_info[0]}.{sys.version_info[1]}"
    plat = f"{sys.platform}_{platform.machine().lower()}"

    # Fast path when fingerprint matches and health probe passes without invoking pip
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
        if same_manifest:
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

        # Ensure only one ONNX Runtime distribution is installed
        if health.get("both_ort"):
            subprocess.run(
                [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime", "onnxruntime-gpu"],
                check=False,
                env=env,
            )
            subprocess.run(
                [str(venv_py), "-m", "pip", "install", CPU_ORT_SPEC],
                check=True,
                env=env,
            )
            health = _inspect_venv_health(venv_py, env)

        fallback_reason: str | None = None
        active_mode = "gpu-cu12" if health.get("ort_gpu") else "cpu"

        if req_dev == "cpu":
            # Never download CUDA on CPU mode; only repair missing ORT if needed
            if not (health.get("ort_cpu") or health.get("ort_gpu")):
                subprocess.run(
                    [str(venv_py), "-m", "pip", "install", CPU_ORT_SPEC], check=True, env=env
                )
            active_mode = "cpu"
        else:
            gpu = _probe_nvidia_gpu()
            want_cuda = req_dev == "cuda" or bool(gpu.get("compatible"))
            if want_cuda:
                if not health.get("ort_gpu"):
                    print("[APP] Configuring onnxruntime-gpu (CUDA 12 / cuDNN 9) ...", flush=True)
                    subprocess.run(
                        [str(venv_py), "-m", "pip", "uninstall", "-y", "onnxruntime"],
                        check=False,
                        env=env,
                    )
                    cuda_install = subprocess.run(
                        [str(venv_py), "-m", "pip", "install", CUDA_ORT_SPEC],
                        check=False,
                        env=env,
                    )
                    if cuda_install.returncode != 0:
                        fallback_reason = "Failed to install onnxruntime-gpu[cuda,cudnn]==1.26.0"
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
                    "mode": active_mode,
                    "fallback_reason": fallback_reason,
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
    """Extract ZIP/TAR archive while rejecting absolute paths, symlinks, and path traversal."""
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
            for member in tf.getmembers():
                if member.issym() or member.islnk():
                    raise ValueError(f"Blocked link entry in tar: {member.name}")
                target = (dest_dir / member.name).resolve()
                if not target.is_relative_to(dest_resolved):
                    raise ValueError(f"Blocked unsafe tar path: {member.name}")
            tf.extractall(dest_dir)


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
            home = existing.parent.parent
            return home.parent if (IS_WIN is False and sys.platform == "darwin" and (home / "bin" / exe_name).exists()) else home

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


def ensure_frontend_deps(env: dict[str, str]) -> tuple[str, dict[str, str]]:
    node_dir = find_node_dir(env, allow_bootstrap=True)
    fe_env = dict(env)
    if node_dir:
        fe_env["PATH"] = f"{node_dir}{os.pathsep}{env.get('PATH', '')}"
    npm_cmd = shutil.which("npm.cmd" if IS_WIN else "npm", path=fe_env.get("PATH")) or shutil.which(
        "npm", path=fe_env.get("PATH")
    )
    if not npm_cmd:
        raise RuntimeError("Node.js >= 20 / npm not found and portable bootstrap failed.")

    lock_path = FRONTEND_DIR / "package-lock.json"
    lock_sha = hashlib.sha256(lock_path.read_bytes()).hexdigest() if lock_path.exists() else ""
    marker = FRONTEND_DIR / "node_modules" / ".dg_lock_sha256"
    current_marker = marker.read_text(encoding="utf-8").strip() if marker.exists() else ""

    if not (FRONTEND_DIR / "node_modules").exists() or (lock_sha and current_marker != lock_sha):
        cmd = [npm_cmd, "ci"] if lock_path.exists() else [npm_cmd, "install"]
        print(f"[APP] Running {' '.join(cmd)} in frontend/ ...", flush=True)
        subprocess.run(cmd, cwd=str(FRONTEND_DIR), check=True, env=fe_env)
        if lock_sha and (FRONTEND_DIR / "node_modules").exists():
            marker.write_text(lock_sha, encoding="utf-8")
    return npm_cmd, fe_env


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
                print(f"[{prefix}] {text}", flush=True)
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


def wait_http(name: str, url: str, timeout_s: int, proc: subprocess.Popen) -> None:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            raise RuntimeError(f"{name} exited early with code {proc.returncode}")
        try:
            with urllib.request.urlopen(url, timeout=2.0) as resp:
                if 200 <= resp.status < 400:
                    print(f"[APP] {name} ready at {url}", flush=True)
                    return
        except (urllib.error.URLError, OSError):
            pass
        time.sleep(0.75)
    raise TimeoutError(f"Timed out waiting for {name} at {url}")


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
    print("[SMOKE] Running full-stack E2E smoke checks ...", flush=True)
    if run_ai:
        with urllib.request.urlopen("http://127.0.0.1:8000/health", timeout=5.0) as r:
            assert r.status == 200 and json.loads(r.read())["status"] == "ok"
        with urllib.request.urlopen("http://127.0.0.1:8000/ready", timeout=5.0) as r:
            ready_body = json.loads(r.read())
            assert r.status == 200 and ready_body["status"] == "ready", ready_body
        print(f"[SMOKE] AI /health & /ready -> OK (device={ready_body['ocr']['active_device']})", flush=True)

    if run_backend:
        with urllib.request.urlopen("http://127.0.0.1:8080/actuator/health", timeout=5.0) as r:
            assert r.status == 200
        with urllib.request.urlopen("http://127.0.0.1:8080/api/v1/whitelists", timeout=10.0) as r:
            wl = json.loads(r.read().decode("utf-8"))
            assert len(wl) >= 10, f"Expected >=10 whitelists, got {len(wl)}"
        with urllib.request.urlopen("http://127.0.0.1:8080/api/v1/campaigns", timeout=10.0) as r:
            camps = json.loads(r.read().decode("utf-8"))
            assert len(camps) >= 4, f"Expected >=4 campaigns, got {len(camps)}"
        status, scan = _post_multipart(
            "http://127.0.0.1:8080/api/v1/scans/verify",
            {
                "text": "Quy Hy vong - Anh sang hoc duong - STK 73007300602 TPBank",
                "enable_ai": "false",
            },
        )
        assert status == 200 and scan["risk_status"] == "VERIFIED_OFFICIAL", scan
        print(
            f"[SMOKE] Backend E2E -> whitelists={len(wl)}, campaigns={len(camps)}, "
            f"verify={scan['risk_status']}",
            flush=True,
        )

    if run_frontend:
        with urllib.request.urlopen("http://localhost:3000", timeout=10.0) as r:
            assert r.status == 200
        print("[SMOKE] Frontend http://localhost:3000 -> HTTP 200 OK", flush=True)


def run_doctor(env: dict[str, str]) -> int:
    """Print non-sensitive environment diagnostics and actual OCR/runtime status."""
    venv_py = _venv_python(ROOT_VENV)
    legacy_ai_venv = (AI_DIR / ".venv").exists()
    gpu = _probe_nvidia_gpu() if _requested_device(env) != "cpu" else {"present": False, "skipped": True}
    jdk25 = find_jdk25(env, allow_bootstrap=False)
    node_dir = find_node_dir(env, allow_bootstrap=False)

    worker_ocr = None
    e5_device = "unknown"
    pip_check_ok = None
    if venv_py.exists():
        pip_check_ok, _ = _run_pip_check(venv_py, env)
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

    report = {
        "platform": f"{platform.system()} {platform.release()} ({platform.machine()})",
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
        "env_keys_configured": {
            "DATABASE_URL": bool(env.get("DATABASE_URL", "").strip()),
            "SUPABASE_DB_PASSWORD": bool(env.get("SUPABASE_DB_PASSWORD", "").strip()),
            "GEMINI_API_KEY": bool(env.get("GEMINI_API_KEY", "").strip()),
        },
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0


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
            wait_http("AI Worker", "http://127.0.0.1:8000/ready", 90, p_ai)

        if run_backend:
            jdk25 = find_jdk25(env, allow_bootstrap=True)
            if not jdk25:
                raise RuntimeError(
                    "JDK 25+ is required for backend/ and portable Temurin bootstrap failed."
                )
            backend_env = dict(env)
            backend_env["JAVA_HOME"] = str(jdk25)
            backend_env["PATH"] = f"{jdk25 / 'bin'}{os.pathsep}{env.get('PATH', '')}"
            mvnw = BACKEND_DIR / ("mvnw.cmd" if IS_WIN else "mvnw")
            if not IS_WIN and mvnw.exists():
                mvnw.chmod(mvnw.stat().st_mode | 0o111)
            p_be = spawn_service("BACKEND", [str(mvnw), "spring-boot:run"], BACKEND_DIR, backend_env)
            procs.append(("BACKEND", p_be))
            wait_http("Backend API", "http://127.0.0.1:8080/actuator/health", 150, p_be)

        if run_frontend:
            npm_cmd, fe_env = ensure_frontend_deps(env)
            p_fe = spawn_service("FRONTEND", [npm_cmd, "run", "dev"], FRONTEND_DIR, fe_env)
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
