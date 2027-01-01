# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise ordinary and explicitly reviewed archive startup through the Windows launcher."""

import argparse
import hashlib
import json
from pathlib import Path
from queue import Queue
import runpy
import shutil
import subprocess
import sys
from threading import Thread
from time import monotonic
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[2]
ORIGINAL = "34C9BE79B41317AFE9367223905DB6B2E7FCE37CBEF6C28DEA95DB27F679091D"
SAVED = "9849C9CF99711B660E5C980731090CE7295024FF4D166CA7E03B3F879A594214"
MAP2 = "59E20205F1CC47708F318FFD00CFF984"
ELF = "98093D17DD6E48ABB39567D20946B2F9"
WITNESS = "HM-04.3 saved witness"


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest().upper()


def run_session(command, scenario, source=None, mode=None):
    if source is not None:
        command = [*command, "--campaign", str(source)]
    child = subprocess.Popen([*command, "--scenario", scenario], cwd=ROOT, stdin=subprocess.PIPE,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    output = Queue()
    transcript = []
    run = None
    archive_startup = scenario in ("campaign-archive", "reviewed-campaign-archive")

    def read_output():
        for line in child.stdout:
            output.put(line.rstrip())
        output.put(None)

    def until(matches):
        deadline = monotonic() + 42
        while (line := output.get(timeout=max(0, deadline - monotonic()))) is not None:
            transcript.append(line)
            if matches(line):
                return line
        raise AssertionError("Launcher exited before the expected result")

    def send(command):
        child.stdin.write(command + "\n")
        child.stdin.flush()

    def result(command, expected):
        send(command)
        return until(expected)

    Thread(target=read_output, daemon=True).start()
    try:
        run = Path(until(lambda line: "Session logs: " in line).split("Session logs: ", 1)[1])
        if mode in ("archive_malformed", "archive_not_reviewed"):
            until(lambda line: f"Native application startup failed ({mode})" in line)
            assert child.wait(timeout=25) == 1
            transcript.extend(iter(output.get, None))
            assert not any("ApplicationReady" in line for line in transcript)
        else:
            until(lambda line: line.startswith("Commands:"))
            if mode == "cancel":
                assert not any("ApplicationReady" in line for line in transcript)
            elif archive_startup:
                early_probe = lambda line: '"success":false' in line and '"code":"state_unavailable"' in line
                if not any(early_probe(line) for line in transcript):
                    result("get_campaign_info", early_probe)
            if mode != "cancel":
                if not any("ApplicationReady (Java)" in line for line in transcript):
                    until(lambda line: "ApplicationReady (Java)" in line)
                status = result("get_status", lambda line: '"success":true' in line and '"state":"ApplicationReady"' in line)
                assert json.loads(status)["result"]["windows"] == 0
                if scenario == "blank-campaign":
                    result("get_campaign_info", lambda line: '"success":true' in line and '"Default"' in line)
                    result("[r: getTokens('json')]", lambda line: line == "[]")
                elif archive_startup:
                    assert any('"campaignState":"Activating"' in line for line in transcript)
                if mode == "pathfinder":
                    result("get_campaign_info", lambda line: '"success":true' in line and "pf2eTestCampaign" in line)
                    maps = json.loads(result("list_maps", lambda line: '"success":true' in line and "Drann Quays" in line))["result"]
                    landing = next(zone["id"] for zone in maps if zone["name"] == "Drann Quays")
                    assert len(maps) == 4
                    result("get_current_map", lambda line: landing in line and '"mapId"' in line)
                    result("expr library.listAddOnLibraries()", lambda line: line.startswith("[") and "ca.pz2e" in line)
                    result("expr ca.pz2e.isLibraryLoaded('Lib:ca.pz2e')", lambda line: line == "1")
                    mcp_maps = runpy.run_path(str(Path(__file__).with_name("Test-GeneralFileOpen.py")))["mcp_maps"]
                    observed = mcp_maps(run)
                    assert not observed.get("isError") and landing in json.dumps(observed)
                elif archive_startup:
                    result("get_campaign_info", lambda line: '"success":true' in line and "TestCampaign" in line)
                    maps = result("list_maps", lambda line: MAP2 in line and "222" in line)
                    if mode == "saved":
                        assert WITNESS in maps
                    result("get_current_map", lambda line: MAP2 in line and '"mapId"' in line)
                    result("[r: getTokens('json')]", lambda line: line.startswith("[") and ELF in line)
                    result(f"[r: getTokenX(1,'{ELF}')]", lambda line: line == "500")
                    result(f"[r: getTokenImage(100,'{ELF}')]", lambda line: "asset://" in line)
                    result("[r: getExposedTokens('json')]", lambda line: line == "[]")
                    if mode == "saved":
                        result(f"[r: getProperty('SaveWitness','{ELF}')]", lambda line: line == WITNESS)
                        result("[r: data.getData('addon:', 'hm04-3-save-witness', 'witness')]",
                               lambda line: line == WITNESS)
                    result("[r: setCurrentMap('222')]", lambda line: line == "222")
                    exposed = result("[r: getExposedTokens('json')]", lambda line: line.startswith('["'))
                    assert len(json.loads(exposed)) == 5
            send("detach")
            until(lambda line: "confirmed shutdown and Java exit" in line)
            assert child.wait(timeout=12) == 0
        files = (run / "artifacts/native-headless/lifecycle").glob("*.jsonl")
        events = [json.loads(line) for log in files for line in log.read_text(encoding="utf-8").splitlines()]
        exit_events = [event for event in events if event["event"] == "java_process_exited"]
        assert exit_events and exit_events[-1]["details"]["exitCode"] == (1 if mode in (
            "archive_malformed", "archive_not_reviewed") else 0), exit_events
        assert any(event["event"] == "adapter_cleanup_complete" and not event["details"]["fallbackInvoked"]
                   for event in events)
        if mode in (None, "saved", "pathfinder"):
            assert any(event["event"] == "java_shutdown_acknowledgment" for event in events)
        if mode == "cancel":
            assert any(event["event"] == "application_startup_failed" and
                       event["details"]["failureCode"] == "startup_cancelled" for event in events)
            assert not any("ApplicationReady" in line for line in transcript)
        assert (run / "owner.stderr.log").is_file() and (run / "logs").is_dir()
        print(f"PASS {mode or scenario} {run}", flush=True)
        return run
    finally:
        if child.poll() is None:
            child.stdin.close()
            child.wait(timeout=35)
        if run is not None:
            (run / "automated-hm04-5-transcript.log").write_text("\n".join(transcript), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("engine", "original", "saved", "malformed", "pathfinder"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    sources = {path: digest(path) for path in (args.original, args.saved, args.malformed, args.pathfinder)}
    assert sources[args.original] == ORIGINAL and sources[args.saved] == SAVED
    disposable = ROOT / "artifacts" / "hm06-8-startup" / uuid4().hex
    disposable.mkdir(parents=True)
    copies = {}
    for source, name in ((args.original, "TestCampaign.cmpgn"), (args.saved, "saved.cmpgn"),
                         (args.malformed, "malformed.cmpgn"), (args.pathfinder, "pf2eTestCampaign.cmpgn")):
        target = disposable / name
        shutil.copyfile(source, target)
        copies[source] = target
    launcher = [sys.executable, str(ROOT / "scripts/launch-uat.py")]
    command = [*launcher, "--engine-jar", str(args.engine.resolve())]
    for case, code, expected in (
        ([*launcher, "--help"], 0, "campaign-archive"),
        ([*command, "--scenario", "campaign-archive"], 2, "--campaign is required"),
        ([*command, "--campaign", str(args.original)], 2, "only valid"),
        ([*command, "--scenario", "reviewed-campaign-archive", "--campaign", str(args.original)],
         2, "requires --offline"),
        ([*command, "--scenario", "campaign-archive", "--campaign", str(args.original / "missing")],
         2, "UAT preflight failed"),
    ):
        result = subprocess.run(case, cwd=ROOT, capture_output=True, text=True, timeout=15)
        assert result.returncode == code and expected in result.stdout + result.stderr, result
    print("PASS launcher help, argument pairing and missing archive", flush=True)
    sessions = [
        run_session(command, "campaign-archive", copies[args.original], "cancel"),
        run_session(command, "campaign-archive", copies[args.original]),
        run_session(command, "campaign-archive", copies[args.pathfinder], "pathfinder"),
        run_session(command, "campaign-archive", copies[args.malformed], "archive_malformed"),
        run_session([*command, "--offline"], "reviewed-campaign-archive", copies[args.saved], "saved"),
        run_session([*command, "--offline"], "reviewed-campaign-archive", copies[args.pathfinder], "archive_not_reviewed"),
    ]
    assert len(set(sessions)) == len(sessions)
    assert all(digest(path) == value for path, value in sources.items())
    assert all(digest(copy) == sources[source] for source, copy in copies.items())
    print("PASS fresh session directories and unchanged sources", flush=True)


if __name__ == "__main__":
    main()
