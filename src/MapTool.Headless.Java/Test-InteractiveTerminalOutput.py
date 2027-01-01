# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise the production console's concurrent writers on one real terminal.

Run with stdout and stderr attached to the same Windows terminal. The caller
must validate each displayed JSON record from the terminal capture; this
fixture also checks command completion and retained lifecycle records.
"""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / "artifacts/interactive-uat"
CONSOLE = ROOT.with_name("Maptool MCP") / "src/MapTool.Console/bin/Release/net10.0/MapTool.Console.exe"


def lifecycle_records(session):
    return [json.loads(line) for path in (session / "artifacts/native-headless/lifecycle").glob("*.jsonl")
            for line in path.read_text(encoding="utf-8").splitlines()]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    parser.add_argument("--count", type=int, default=24)
    args = parser.parse_args()
    if not (sys.stdout.isatty() and sys.stderr.isatty()):
        parser.error("stdout and stderr must share a real interactive terminal")
    if not 1 <= args.count <= 100:
        parser.error("--count must be between 1 and 100")

    before = {path.name for path in SESSIONS.iterdir()} if SESSIONS.is_dir() else set()
    child = subprocess.Popen(
        [sys.executable, str(ROOT / "scripts/launch-uat.py"), "--offline", "--scenario", "services-only",
         "--engine-jar", str(args.engine.resolve()), "--verbose"],
        cwd=ROOT, stdin=subprocess.PIPE, text=True, encoding="utf-8")
    session = None
    try:
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            created = [path for path in SESSIONS.iterdir() if path.is_dir() and path.name not in before]
            if len(created) == 1:
                session = created[0]
                try:
                    subscribed = any(event["event"] == "owner_controller_command" and
                                     event["details"].get("operation") == "subscribe_runtime"
                                     for event in lifecycle_records(session))
                except (OSError, json.JSONDecodeError):
                    subscribed = False  # A writer may still be appending its current record.
                if subscribed:
                    break
            if child.poll() is not None:
                raise AssertionError(f"Launcher exited before console subscription: {child.returncode}")
            time.sleep(0.05)
        else:
            raise AssertionError("Console did not subscribe to runtime events")

        # Observe readiness through the existing concurrent controller contract.
        # This avoids timing assumptions before the scripted detach.
        while time.monotonic() < deadline:
            probe = subprocess.run([str(CONSOLE), "-status", "maptool-uat-" + session.name],
                                   capture_output=True, text=True, encoding="utf-8", timeout=8,
                                   env={**os.environ, "MAPTOOL_REPO": str(session)})
            replies = [json.loads(line) for line in probe.stdout.splitlines() if line.startswith('{"id":')]
            if any(reply.get("success") and reply.get("result", {}).get("state") == "ApplicationReady"
                   for reply in replies):
                break
            if child.poll() is not None:
                raise AssertionError(f"Launcher exited before native readiness: {child.returncode}")
            time.sleep(0.05)
        else:
            raise AssertionError("Native application did not become ready")

        child.stdin.write("get_status\n" * args.count + "detach\n")
        child.stdin.flush()
        assert child.wait(timeout=40) == 0
        records = lifecycle_records(session)
        completed = sum(event["event"] == "owner_controller_command" and
                        event["details"].get("operation") == "get_status" and
                        event["details"].get("outcome") == "succeeded" for event in records)
        assert completed >= args.count, f"Only {completed} of {args.count} status commands completed"
        assert any(event["event"] == "java_process_exited" and event["details"].get("exitCode") == 0
                   for event in records)
        print(f"PASS interactive terminal output: {args.count} requests; retained logs valid: {session}")
    finally:
        if child.poll() is None:
            child.stdin.close()
            child.wait(timeout=40)


if __name__ == "__main__":
    main()
