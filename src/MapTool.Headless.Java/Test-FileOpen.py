# SPDX-License-Identifier: AGPL-3.0-or-later
"""Focused personal-GM File Open acceptance through the independent console."""

import argparse
import hashlib
import json
from pathlib import Path
from queue import Queue
import subprocess
import sys
from threading import Thread
from time import monotonic


ROOT = Path(__file__).resolve().parents[2]
ORIGINAL_SHA = "34C9BE79B41317AFE9367223905DB6B2E7FCE37CBEF6C28DEA95DB27F679091D"
SAVED_SHA = "9849C9CF99711B660E5C980731090CE7295024FF4D166CA7E03B3F879A594214"
MAP2 = "59E20205F1CC47708F318FFD00CFF984"
ELF = "98093D17DD6E48ABB39567D20946B2F9"
WITNESS = "HM-04.3 saved witness"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest().upper()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("engine", "original", "saved", "malformed", "incomplete"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    sources = {path.resolve(): digest(path) for path in
               (args.original, args.saved, args.malformed, args.incomplete)}
    assert sources[args.original.resolve()] == ORIGINAL_SHA
    assert sources[args.saved.resolve()] == SAVED_SHA

    command = [sys.executable, str(ROOT / "scripts/launch-uat.py"), "--offline",
               "--engine-jar", str(args.engine.resolve())]
    child = subprocess.Popen([*command, "--scenario", "blank-campaign"], cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, text=True, encoding="utf-8")
    output = Queue()
    transcript = []
    session = None

    def read_output():
        for line in child.stdout:
            output.put(line.rstrip())
        output.put(None)

    def until(matches):
        deadline = monotonic() + 45
        while True:
            line = output.get(timeout=max(0, deadline - monotonic()))
            if line is None:
                raise AssertionError("Console exited before the expected response")
            transcript.append(line)
            if matches(line):
                return line

    def send(command_text):
        child.stdin.write(command_text + "\n")
        child.stdin.flush()

    def reply(command_text):
        send(command_text)
        return json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))

    def expression(command_text, expected):
        send(command_text)
        return until(expected)

    def open_archive(path, confirmation=None):
        send(f'file_open "{path.resolve()}"')
        if confirmation is not None:
            until(lambda line: "File Open will discard changes" in line)
            send(confirmation)
            if confirmation.lower() != "y":
                until(lambda line: "File Open cancelled; no replacement requested." in line)
                return None
        return json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))

    Thread(target=read_output, daemon=True).start()
    try:
        session = Path(until(lambda line: "Session logs: " in line).split("Session logs: ", 1)[1])
        until(lambda line: "ApplicationReady (Java)" in line)
        initial = reply("get_campaign_info")["result"]
        assert initial["name"] == "Default" and initial["mapCount"] == 1
        assert reply("get_status")["result"]["personalSessionState"] == "Established"

        opened = open_archive(args.original)
        assert opened["success"], opened
        assert opened["result"]["fileAssociated"] and opened["result"]["recentFirst"]
        first = reply("get_campaign_info")["result"]
        assert first["id"] != initial["id"] and first["name"] == "TestCampaign"
        assert first["mapCount"] == 2
        assert MAP2 in json.dumps(reply("get_current_map"))
        assert any(zone["id"] == MAP2 and zone["tokenCount"] == 3
                   for zone in reply("list_maps")["result"])
        expression("[r: getTokens('json')]", lambda line: line.startswith("[") and ELF in line)
        expression(f"[r: getTokenX(1,'{ELF}')]", lambda line: line == "500")
        expression(f"[r: getTokenImage(100,'{ELF}')]", lambda line: "asset://" in line)
        expression("[r: getExposedTokens('json')]", lambda line: line == "[]")
        assert reply("get_status")["result"]["personalSessionState"] == "Established"

        # Reopen the same reviewed archive both unchanged and after a native in-memory edit.
        # Native dirty state can remain true after archive activation even without a user edit.
        same_identity = open_archive(args.original, "y")
        assert same_identity["success"] and same_identity["result"]["fileAssociated"]
        assert same_identity["result"]["recentFirst"]
        assert reply("get_campaign_info")["result"]["id"] == first["id"]
        expression(f"expr setProperty('HM063A','changed','{ELF}')", lambda line: line == "")
        expression(f"expr getProperty('HM063A','{ELF}')", lambda line: line == "changed")
        assert open_archive(args.original, "") is None
        assert reply("get_campaign_info")["result"]["id"] == first["id"]
        expression(f"expr getProperty('HM063A','{ELF}')", lambda line: line == "changed")
        same_identity = open_archive(args.original, "y")
        assert same_identity["success"] and same_identity["result"]["fileAssociated"]
        assert same_identity["result"]["recentFirst"]
        assert reply("get_campaign_info")["result"]["id"] == first["id"]
        expression(f"expr getProperty('HM063A','{ELF}')", lambda line: line == "")
        assert MAP2 in json.dumps(reply("get_current_map"))
        assert reply("get_status")["result"]["personalSessionState"] == "Established"

        assert open_archive(args.saved, "n") is None
        assert reply("get_campaign_info")["result"]["id"] == first["id"]
        assert open_archive(args.saved, "") is None
        assert reply("get_campaign_info")["result"]["id"] == first["id"]
        send("file_new")
        until(lambda line: "File New will replace" in line)
        send("y")
        new_campaign = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert new_campaign["success"], new_campaign
        changed = reply("get_campaign_info")["result"]
        assert changed["id"] != first["id"]
        send("expr createToken('{\"name\":\"HM06 Open Token\",\"tokenImage\":\"asset://c93660c09e3d3f9aff04df49a6c594b4\",\"x\":2,\"y\":3}')")
        until(lambda line: len(line) == 32 and all(c in "0123456789ABCDEF" for c in line))
        opened = open_archive(args.saved, "y")
        assert opened["success"], opened
        assert opened["result"]["fileAssociated"] and opened["result"]["recentFirst"]
        second = reply("get_campaign_info")["result"]
        assert second["id"] == first["id"] and second["id"] != changed["id"]
        assert second["name"] == "hm04-3-validation"
        assert MAP2 in json.dumps(reply("get_current_map"))
        expression(f"[r: getProperty('SaveWitness','{ELF}')]", lambda line: line == WITNESS)
        expression("[r: data.getData('addon:', 'hm04-3-save-witness', 'witness')]",
                   lambda line: line == WITNESS)
        expression("[r: getExposedTokens('json')]", lambda line: line == "[]")
        assert reply("get_status")["result"]["personalSessionState"] == "Established"

        expression("expr data.setData('addon:', 'hm04-3-save-witness', 'witness', 'temporary')",
                   lambda line: line == "")
        expression("[r: data.getData('addon:', 'hm04-3-save-witness', 'witness')]",
                   lambda line: line == "temporary")
        expression(f"expr setProperty('HM063A_SAVED','changed','{ELF}')", lambda line: line == "")
        reopened = open_archive(args.saved, "y")
        assert reopened["success"] and reopened["result"]["fileAssociated"]
        assert reopened["result"]["recentFirst"]
        assert reply("get_campaign_info")["result"]["id"] == second["id"]
        expression("[r: data.getData('addon:', 'hm04-3-save-witness', 'witness')]",
                   lambda line: line == WITNESS)
        expression(f"expr getProperty('HM063A_SAVED','{ELF}')", lambda line: line == "")

        send('file_open "relative.cmpgn"')
        until(lambda line: "Usage: file_open" in line)
        assert reply("get_campaign_info")["result"]["id"] == second["id"]

        for source, code in ((args.malformed, "archive_malformed"),
                             (args.incomplete, "archive_malformed"),
                             (session / "missing.cmpgn", "archive_unavailable")):
            failed = open_archive(source, "y")
            assert not failed["success"] and failed["error"]["code"] == code, failed
            assert reply("get_campaign_info")["result"]["id"] == second["id"]
        send("detach")
        until(lambda line: "confirmed shutdown and Java exit" in line)
        assert child.wait(timeout=12) == 0
        events = [json.loads(line) for log in (session / "artifacts/native-headless/lifecycle").glob("*.jsonl")
                  for line in log.read_text(encoding="utf-8").splitlines()]
        assert any(event["event"] == "java_process_exited" and event["details"]["exitCode"] == 0
                   for event in events)
        assert any(event["event"] == "adapter_cleanup_complete" and
                   event["details"]["outcome"] == "graceful_shutdown" for event in events)
        assert all(digest(path) == value for path, value in sources.items())
    finally:
        if child.poll() is None:
            child.stdin.close()
            child.wait(timeout=35)
        if session is not None:
            (session / "automated-hm06-2-transcript.log").write_text("\n".join(transcript), encoding="utf-8")

    services = subprocess.Popen([*command, "--scenario", "services-only"], cwd=ROOT,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, encoding="utf-8")
    service_output = Queue()

    def read_services():
        for line in services.stdout:
            service_output.put(line.rstrip())
        service_output.put(None)

    def service_until(matches):
        deadline = monotonic() + 45
        while True:
            line = service_output.get(timeout=max(0, deadline - monotonic()))
            if line is None:
                raise AssertionError("Services-only console exited unexpectedly")
            if matches(line):
                return line

    Thread(target=read_services, daemon=True).start()
    try:
        service_until(lambda line: "ApplicationReady (Java)" in line)
        services.stdin.write(f'file_open "{args.original.resolve()}"\n')
        services.stdin.flush()
        service_until(lambda line: '"code":"state_unavailable"' in line)
        services.stdin.write("detach\n")
        services.stdin.flush()
        service_until(lambda line: "confirmed shutdown and Java exit" in line)
        assert services.wait(timeout=12) == 0
    finally:
        if services.poll() is None:
            services.stdin.close()
            services.wait(timeout=35)
    print(f"PASS native open, dirty cancellation, rejection, services-only, identity, and shutdown: {session}")


if __name__ == "__main__":
    main()
