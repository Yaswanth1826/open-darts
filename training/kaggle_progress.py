"""Relay training output without making the trainer wait on notebook logging."""
import os
from pathlib import Path
import subprocess
import tempfile
import time


def run_logged(*cmd, cwd, heartbeat=60):
    cmd = [str(x) for x in cmd]
    label = Path(cmd[1] if len(cmd) > 1 and cmd[1].endswith(".py") else cmd[0]).name
    print("Starting", label, flush=True)
    # A regular file keeps draining even if the notebook UI stops reading.
    # YOLOX also writes its own persistent train_log.txt alongside the weights.
    with tempfile.TemporaryDirectory() as temp:
        log = Path(temp) / "process.log"
        with log.open("wb") as writer, log.open("rb") as reader, subprocess.Popen(
            cmd, cwd=cwd, stdout=writer, stderr=subprocess.STDOUT,
            env=dict(os.environ, PYTHONUNBUFFERED="1"),
        ) as process:
            last_output = last_report = time.monotonic()
            try:
                while True:
                    try:
                        process.wait(timeout=2)
                    except subprocess.TimeoutExpired:
                        pass
                    now = time.monotonic()
                    data = reader.read()
                    if data:
                        print(data.decode("utf-8", "replace"), end="", flush=True)
                        last_output = last_report = now
                    elif now - last_report >= heartbeat:
                        print(f"{label} still open, no new output for {now - last_output:.0f}s", flush=True)
                        last_report = now
                    if process.returncode is not None:
                        break
            finally:
                if process.poll() is None:
                    process.kill()
            if process.returncode:
                raise subprocess.CalledProcessError(process.returncode, cmd)
