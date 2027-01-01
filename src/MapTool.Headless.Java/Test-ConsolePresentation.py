# SPDX-License-Identifier: AGPL-3.0-or-later
"""Focused interactive console presentation and diagnostic-preservation check."""

import argparse
import json
from pathlib import Path
from queue import Queue
import re
import subprocess
import sys
from threading import Thread
from time import monotonic


ROOT = Path(__file__).resolve().parents[2]


def run(engine, archive, output_mode):
    child = subprocess.Popen(
        [sys.executable, str(ROOT / "scripts/launch-uat.py"), "--offline", "--scenario", "blank-campaign",
         "--engine-jar", str(engine), output_mode], cwd=ROOT, stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8")
    output = Queue()
    transcript = []
    session = None

    def read_output():
        for line in child.stdout:
            output.put(line.rstrip())
        output.put(None)

    def until(predicate):
        deadline = monotonic() + 45
        while True:
            line = output.get(timeout=max(0, deadline - monotonic()))
            if line is None:
                raise AssertionError("Console exited before the expected response")
            transcript.append(line)
            if predicate(line):
                return line

    def send(value):
        child.stdin.write(value + "\n")
        child.stdin.flush()

    Thread(target=read_output, daemon=True).start()
    try:
        session = Path(until(lambda line: "Session logs: " in line).split("Session logs: ", 1)[1])
        until(lambda line: "ApplicationReady (Java)" in line)
        if output_mode == "--verbose":
            assert any(line.startswith('{"event":"controller_attached"') or
                       line.startswith('{"component":"maptool_lifecycle"') for line in transcript)
            send("verbose")
            until(lambda line: line == "Verbose output enabled.")
            send("verbose off")
            until(lambda line: line == "Verbose output disabled.")
        else:
            send("verbose")
            until(lambda line: line == "Verbose output disabled.")
        send("verbose bad")
        until(lambda line: line == "Usage: verbose [on|off]")
        send("get_campaign_info")
        initial = until(lambda line: line.startswith("Campaign: Default ("))
        initial_id = re.search(r"\(([A-F0-9]{32})\)", initial).group(1)
        send("getTokens('json')")
        until(lambda line: line == "[]")
        send("file new")
        until(lambda line: line.startswith("Usage: file_new | file_open"))
        send(f'file open "{archive}"')
        until(lambda line: line.startswith("Usage: file_new | file_open"))
        send("get_campaign_info")
        assert initial_id in until(lambda line: line.startswith("Campaign: Default ("))

        if output_mode == "--normal-output":
            assert not any(line.startswith('{"event":"runtime_event"') or
                           line.startswith('{"component":"maptool_lifecycle"') for line in transcript)
        send("verbose on")
        until(lambda line: line == "Verbose output enabled.")
        send("get_status")
        until(lambda line: line.startswith('{"id":') and '"state":"ApplicationReady"' in line)
        if not any(line.startswith('{"event":"runtime_event"') for line in transcript):
            until(lambda line: line.startswith('{"event":"runtime_event"'))
        send("verbose off")
        until(lambda line: line == "Verbose output disabled.")
        marker = len(transcript)
        send("get_campaign_info")
        until(lambda line: line.startswith("Campaign: Default ("))
        assert not any(line.startswith('{"event":"runtime_event"') or
                       line.startswith('{"component":"maptool_lifecycle"') for line in transcript[marker:])

        send("file_new")
        until(lambda line: "File New will replace" in line)
        send("")
        until(lambda line: line == "File New cancelled; no replacement requested.")
        send("get_campaign_info")
        assert initial_id in until(lambda line: line.startswith("Campaign: Default ("))
        send("file_new")
        until(lambda line: "File New will replace" in line)
        send("y")
        until(lambda line: line.startswith("Created campaign Default ("))
        send("get_campaign_info")
        assert initial_id not in until(lambda line: line.startswith("Campaign: Default ("))

        send("expr createToken('{\"name\":\"HM06 Output Token\",\"tokenImage\":\"asset://c93660c09e3d3f9aff04df49a6c594b4\",\"x\":2,\"y\":3}')")
        until(lambda line: re.fullmatch("[A-F0-9]{32}", line) is not None)
        send("getTokens('json')")
        assert len(json.loads(until(lambda line: line.startswith("[\"")))) == 1
        send(f'file_open "{archive}"')
        until(lambda line: "File Open will discard changes" in line)
        send("n")
        until(lambda line: line == "File Open cancelled; no replacement requested.")
        send(f'file_open "{archive}"')
        until(lambda line: "File Open will discard changes" in line)
        send("y")
        until(lambda line: line.startswith("Opened campaign TestCampaign ("))
        send("get_status")
        until(lambda line: line.startswith("ApplicationReady; campaign Installed; map Loaded; personal GM Established"))
        send("expr getTokens('json', '{invalid')")
        until(lambda line: line.startswith("{") and '"code":' in line)
        send("expr")
        until(lambda line: "Supply an MTScript expression" in line)
        send("verbose invalid")
        until(lambda line: line == "Usage: verbose [on|off]")
        send("detach")
        until(lambda line: "RuntimeOwner confirmed shutdown and Java exit." in line)
        assert child.wait(timeout=12) == 0
        logs = list((session / "artifacts/native-headless/lifecycle").glob("*.jsonl"))
        events = [json.loads(line) for path in logs for line in path.read_text(encoding="utf-8").splitlines()]
        assert any(event["event"] == "owner_controller_command" for event in events)
        assert any(event["event"] == "java_process_exited" and
                   event["details"]["exitCode"] == 0 for event in events)
        assert (session / "owner.stderr.log").is_file()
        (session / f"presentation-{output_mode[2:]}.log").write_text("\n".join(transcript), encoding="utf-8")
        return session
    finally:
        if child.poll() is None:
            child.stdin.close()
            child.wait(timeout=35)
        if session is not None:
            (session / f"presentation-{output_mode[2:]}.log").write_text("\n".join(transcript), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    parser.add_argument("archive", type=Path)
    args = parser.parse_args()
    for mode in ("--normal-output", "--verbose"):
        print(f"PASS {mode}: {run(args.engine.resolve(), args.archive.resolve(), mode)}")
