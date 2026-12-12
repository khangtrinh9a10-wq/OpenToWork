"""Unified cross-platform launcher for the full DonateGuard VN stack (AI + Backend + Frontend)."""

from __future__ import annotations

import argparse
import glob
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parent
AI_DIR = ROOT / "ai"
BACKEND_DIR = ROOT / "backend"
FRONTEND_DIR = ROOT / "frontend"
IS_WIN = os.name == "nt"


def load_root_env() -> dict[str, str]:
    """Load root .env into a child-environment dict without failing if missing."""
    env = dict(os.environ)
    env_file = ROOT / ".env"
    if env_file.exists():
        for raw_line in env_file.read_text(encoding="utf-8").splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            key = key.strip()
            value = value.strip().strip('"').strip("'")
            if key and key not in env:
                env[key] = value

    db_url = env.get("DATABASE_URL", "").strip()
    if db_url and (
        not env.get("SUPABASE_DB_URL")
        or not env.get("SUPABASE_DB_USER")
        or not env.get("SUPABASE_DB_PASSWORD")
    ):
        parts = urlsplit(db_url)
        if parts.hostname:
            port = parts.port or 5432
            path = parts.path or "/postgres"
            env.setdefault(
                "SUPABASE_DB_URL",
                f"jdbc:postgresql://{parts.hostname}:{port}{path}?prepareThreshold=0",
            )
        if parts.username:
            env.setdefault("SUPABASE_DB_USER", unquote(parts.username))
        if parts.password:
            env.setdefault("SUPABASE_DB_PASSWORD", unquote(parts.password))

    env.setdefault("AI_WORKER_BASE_URL", "http://127.0.0.1:8000")
    env.setdefault("NEXT_PUBLIC_API_BASE_URL", "http://localhost:8080")
    env.setdefault("INTERNAL_API_BASE_URL", "http://127.0.0.1:8080")
    env.setdefault("CORS_ALLOWED_ORIGINS", "http://localhost:3000,http://127.0.0.1:3000")
    return env


def _venv_python(venv_dir: Path) -> Path:
    return (
        venv_dir / "Scripts" / "python.exe"
        if IS_WIN
        else venv_dir / "bin" / "python"
    )


def _has_ai_runtime(venv_py: Path, env: dict[str, str]) -> bool:
    try:
        proc = subprocess.run(
            [str(venv_py), "-c", "import fastapi, uvicorn, zxingcpp"],
            check=False,
            capture_output=True,
            timeout=15,
            env=env,
        )
        return proc.returncode == 0
    except (OSError, subprocess.SubprocessError):
        return False


def ensure_ai_python(env: dict[str, str]) -> Path:
    """Return .venv, ai/.venv, or VIRTUAL_ENV python; create root .venv if missing."""
    candidates = [ROOT / ".venv", AI_DIR / ".venv"]
    if env.get("VIRTUAL_ENV"):
        candidates.append(Path(env["VIRTUAL_ENV"]))

    for venv_dir in candidates:
        venv_py = _venv_python(venv_dir)
        if venv_py.exists():
            if not _has_ai_runtime(venv_py, env):
                print(
                    f"[APP] Installing requirements.txt into {venv_dir} ...",
                    flush=True,
                )
                subprocess.run(
                    [
                        str(venv_py),
                        "-m",
                        "pip",
                        "install",
                        "-r",
                        str(ROOT / "requirements.txt"),
                    ],
                    check=True,
                    env=env,
                )
            return venv_py

    root_venv = ROOT / ".venv"
    venv_py = _venv_python(root_venv)
    print("[APP] Creating .venv and installing requirements.txt ...", flush=True)
    subprocess.run([sys.executable, "-m", "venv", str(root_venv)], check=True, env=env)
    subprocess.run(
        [str(venv_py), "-m", "pip", "install", "-r", str(ROOT / "requirements.txt")],
        check=True,
        env=env,
    )
    return venv_py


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


def find_jdk25(env: dict[str, str]) -> Path | None:
    """Locate a JDK 25+ installation on Windows/macOS/Linux."""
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

    on_path = shutil.which("java")
    if on_path and (_java_major(Path(on_path)) or 0) >= 25:
        return Path(on_path).resolve().parent.parent
    return None


def ensure_frontend_deps(env: dict[str, str]) -> str:
    npm_cmd = shutil.which("npm.cmd" if IS_WIN else "npm") or shutil.which("npm")
    if not npm_cmd:
        raise RuntimeError("Node.js / npm not found in PATH.")
    if not (FRONTEND_DIR / "node_modules").exists():
        print("[APP] Installing frontend npm dependencies ...", flush=True)
        subprocess.run([npm_cmd, "install"], cwd=str(FRONTEND_DIR), check=True, env=env)
    return npm_cmd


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
        print("[SMOKE] AI /health -> OK", flush=True)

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
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    env = load_root_env()

    run_ai = args.only in ("all", "ai")
    run_backend = args.only in ("all", "backend") and not args.no_backend
    run_frontend = args.only in ("all", "frontend") and not args.no_frontend

    procs: list[tuple[str, subprocess.Popen]] = []
    try:
        if run_ai:
            ai_py = ensure_ai_python(env)
            p_ai = spawn_service("AI", [str(ai_py), str(AI_DIR / "run.py")], AI_DIR, env)
            procs.append(("AI", p_ai))
            wait_http("AI Worker", "http://127.0.0.1:8000/health", 60, p_ai)

        if run_backend:
            jdk25 = find_jdk25(env)
            if not jdk25:
                raise RuntimeError(
                    "JDK 25+ is required for backend/ (install EclipseAdoptium.Temurin.25.JDK or set JAVA_HOME)."
                )
            backend_env = dict(env)
            backend_env["JAVA_HOME"] = str(jdk25)
            backend_env["PATH"] = f"{jdk25 / 'bin'}{os.pathsep}{env.get('PATH', '')}"
            mvnw = str(BACKEND_DIR / ("mvnw.cmd" if IS_WIN else "mvnw"))
            p_be = spawn_service("BACKEND", [mvnw, "spring-boot:run"], BACKEND_DIR, backend_env)
            procs.append(("BACKEND", p_be))
            wait_http("Backend API", "http://127.0.0.1:8080/actuator/health", 150, p_be)

        if run_frontend:
            npm_cmd = ensure_frontend_deps(env)
            p_fe = spawn_service("FRONTEND", [npm_cmd, "run", "dev"], FRONTEND_DIR, env)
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
