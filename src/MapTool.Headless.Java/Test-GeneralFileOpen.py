# SPDX-License-Identifier: AGPL-3.0-or-later
"""Focused disposable general File Open through the production launcher."""

import hashlib
import json
from pathlib import Path
from queue import Empty, Queue
import shutil
import subprocess
import sys
from threading import Thread
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[2]


def mcp_maps(session, tool="list_maps"):
    console = ROOT.parent / "Maptool MCP" / "src/MapTool.Console/bin/Release/net10.0/MapTool.Console.exe"
    pipe = "maptool-uat-" + Path(session).name
    process = subprocess.Popen([str(console), "--mcp", "--runtime-owner", pipe],
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, text=True, encoding="utf-8")
    queue = Queue()
    Thread(target=lambda: [queue.put(line) for line in process.stdout], daemon=True).start()

    def request(frame):
        process.stdin.write(json.dumps(frame) + "\n")
        process.stdin.flush()
        while True:
            reply = json.loads(queue.get(timeout=25))
            if reply.get("id") == frame["id"]:
                return reply

    try:
        initialized = request({"jsonrpc": "2.0", "id": 1, "method": "initialize",
                               "params": {"protocolVersion": "2025-03-26", "capabilities": {},
                                          "clientInfo": {"name": "hm06-5-fixture", "version": "1"}}})
        assert "result" in initialized, initialized
        process.stdin.write(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n")
        process.stdin.flush()
        result = request({"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                          "params": {"name": tool, "arguments": {}}})
        assert "result" in result, result
        return result["result"]
    finally:
        process.stdin.close()
        if process.poll() is None:
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)


def main():
    engine, source = map(Path, sys.argv[1:3])
    source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
    disposable = ROOT / "artifacts" / "hm06-5-general-open" / uuid4().hex
    disposable.mkdir(parents=True, exist_ok=True)
    campaign = disposable / "pf2eTestCampaign.cmpgn"
    malformed = disposable / "malformed.cmpgn"
    if campaign.exists():
        raise RuntimeError("Disposable destination already exists")
    shutil.copyfile(source, campaign)
    malformed.write_bytes(b"not a MapTool archive")
    assert hashlib.sha256(campaign.read_bytes()).hexdigest() == source_hash
    process = subprocess.Popen(
        [sys.executable, str(ROOT / "scripts/launch-uat.py"), "--offline", "--scenario", "blank-campaign",
         "--engine-jar", str(engine), "--verbose"], cwd=ROOT, stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8")
    queue = Queue()
    transcript = []

    def collect():
        for line in process.stdout:
            queue.put(line.strip())
        queue.put(None)

    def until(predicate):
        while True:
            try:
                line = queue.get(timeout=45)
            except Empty as exc:
                raise RuntimeError("Console response timeout: " + " | ".join(transcript[-5:])) from exc
            if line is None:
                raise RuntimeError("Console exited before expected result")
            transcript.append(line)
            if predicate(line):
                return line

    def send(command):
        process.stdin.write(command + "\n")
        process.stdin.flush()

    Thread(target=collect, daemon=True).start()
    try:
        session = until(lambda line: "Session logs: " in line).split("Session logs: ", 1)[1]
        until(lambda line: "ApplicationReady (Java)" in line)
        send(f'file_open "{campaign}"')
        outcome = until(lambda line: line.startswith('{"id":') and '"success":' in line)
        opened = json.loads(outcome)
        if not opened["success"]:
            raise RuntimeError("Native Open failed: " + json.dumps(opened.get("error", {})))
        send("get_campaign_info")
        info = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        send("list_maps")
        maps = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        send("list_library_references")
        libraries = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        send("get_current_map")
        current_map = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        send("expr library.listAddOnLibraries()")
        native_libraries = until(lambda line: "ca.pz2e" in line and not line.startswith('{"event"')
                                 and not line.startswith('{"component"'))
        send("[r, macro('isLibraryLoaded@Lib:ca.pz2e'): '[\"Lib:ca.pz2e\"]']")
        read_macro = until(lambda line: line in ("0", "1", "true", "false"))
        send("expr ca.pz2e.isLibraryLoaded('Lib:ca.pz2e')")
        defined_function = until(lambda line: line in ("0", "1", "true", "false")
                                 or "native_function_failed" in line)
        assert info["result"]["name"] == "pf2eTestCampaign"
        assert info["result"]["mapCount"] == 4
        assert len(maps["result"]) == 4
        assert current_map["result"]["mapId"] == info["result"]["landingMapId"]
        assert json.loads(native_libraries)[0]["namespace"] == "ca.pz2e"
        assert read_macro == "1" and defined_function == "1"
        mcp_result = mcp_maps(session)
        assert "Drann Quays" in json.dumps(mcp_result)
        send("get_status")
        status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert status["result"]["personalSessionState"] == "Established"
        send(f'file_open "{campaign}"')
        until(lambda line: "Continue? [y/N]" in line)
        send("")
        until(lambda line: "File Open cancelled" in line)
        send("get_campaign_info")
        after_cancel = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert after_cancel["result"]["id"] == info["result"]["id"]
        send(f'file_open "{campaign}"')
        until(lambda line: "Continue? [y/N]" in line)
        send("y")
        reopened = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert reopened["success"], reopened
        send("get_campaign_info")
        after_reopen = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert after_reopen["result"]["id"] == info["result"]["id"]
        send("expr ca.pz2e.isLibraryLoaded('Lib:ca.pz2e')")
        assert until(lambda line: line in ("0", "1") or "native_function_failed" in line) == "1"
        send(f'file_open "{malformed}"')
        decision = until(lambda line: "Continue? [y/N]" in line or
                         (line.startswith('{"id":') and '"success":false' in line))
        if "Continue? [y/N]" in decision:
            send("y")
            decision = until(lambda line: line.startswith('{"id":') and '"success":false' in line)
        assert json.loads(decision)["error"]["code"] == "archive_malformed"
        send("get_campaign_info")
        preserved = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert preserved["result"]["id"] == info["result"]["id"]
        send("detach")
        until(lambda line: "confirmed shutdown and Java exit" in line)
        assert process.wait(timeout=20) == 0
        assert hashlib.sha256(source.read_bytes()).hexdigest() == source_hash
        print(json.dumps({"result": "PASS", "archiveSha256": source_hash.upper(), "session": session,
                          "campaign": info["result"], "maps": maps["result"],
                          "libraries": libraries["result"], "currentMap": current_map["result"],
                          "nativeLibraries": native_libraries, "readMacro": read_macro,
                          "definedFunction": defined_function, "malformedRejected": True,
                          "cancelPreserved": True, "sameGuidReopened": True,
                          "mcpObserved": True}))
    finally:
        (disposable / "console-transcript.txt").write_text("\n".join(transcript), encoding="utf-8")
        if process.poll() is None:
            try:
                send("detach")
            except OSError:
                pass
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)


if __name__ == "__main__":
    main()
