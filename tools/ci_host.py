"""Run the API and settings suites against a fresh, headless BiglyBT installation."""
import argparse
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time


TOOLS = Path(__file__).resolve().parent
PORT = 29831  # Shared with check_primary.py and check_host_config.py.


def run(host, work):
    # The suites use paths relative to their working directory. Never reuse a
    # developer's .verification/host, even when running CI checks locally.
    root = work / ".verification/host"
    plugin = root / "profile/plugins/qbtwebui"
    for folder in ("app", "docs", "downloads", "harness", "profile/plugins/qbtwebui/state"):
        (root / folder).mkdir(parents=True)
    (root / "isolated").touch()
    (root / "pass").write_text(secrets.token_hex(24), encoding="ascii")
    settings = {"web_ui_address": "127.0.0.1", "web_ui_port": PORT, "locale": "en"}
    (plugin / "state/settings.json").write_text(json.dumps(settings), encoding="ascii")
    archive = max((TOOLS.parent / "build/libs").glob("qbtwebui_*.jar"), key=lambda p: p.stat().st_mtime_ns)
    shutil.copyfile(archive, plugin / archive.name)

    core = host / "BiglyBT.jar"
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", core,
                    "-d", root / "harness", TOOLS / "Host.java"], check=True, cwd=work)
    classpath = os.pathsep.join(map(str, (core, root / "harness", host / "commons-cli.jar")))
    command = [
        "java", "-Xmx512m", "--add-opens=java.base/java.net=ALL-UNNAMED",
        f"-Dbiglybt.config.path={root}/profile", f"-Dbiglybt.install.path={root}/app",
        f"-Dazureus.config.path={root}/profile", f"-Dazureus.install.path={root}/app",
        f"-Duser.home={root}/docs", "-DMULTI_INSTANCE=true", "-Djava.awt.headless=true",
        "-Dfile.encoding=UTF-8", "-cp", classpath, "Host", root,
    ]
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", PORT))
    # Keep host output (including temporary login details) out of Actions logs.
    log = root / "session.log"
    with log.open("wb") as output, subprocess.Popen(
        command, cwd=work, stdout=output, stderr=subprocess.STDOUT
    ) as process:
        try:
            deadline = time.monotonic() + 120
            while b"Fixture ready" not in log.read_bytes():
                if process.poll() is not None or time.monotonic() >= deadline:
                    errors = [line for line in log.read_text(encoding="utf-8", errors="replace").splitlines()
                              if line.startswith(("Exception in thread", "Caused by:"))]
                    raise RuntimeError(f"BiglyBT failed to start (exit {process.returncode}): {errors[-3:]}")
                time.sleep(0.25)
            for suite in ("check_primary.py", "check_host_config.py"):
                subprocess.run([sys.executable, "-X", "utf8", TOOLS / suite], cwd=work,
                               check=True, timeout=180)
        finally:
            if process.poll() is None:
                (root / "cmd").write_text("stop", encoding="ascii")
                try:
                    process.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    process.kill()
                    raise
        if process.returncode:
            raise RuntimeError(f"BiglyBT exited with code {process.returncode}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("host", type=Path, help="Directory containing BiglyBT.jar and commons-cli.jar")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="qbtwebui-ci-") as temp:
        run(args.host.resolve(), Path(temp).resolve())
