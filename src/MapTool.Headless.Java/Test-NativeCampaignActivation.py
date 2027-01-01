# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify callback-free replacement of a native Headless personal GM campaign."""

import argparse
import json
import os
from pathlib import Path
import re
import runpy
import subprocess


MODULE = Path(__file__).resolve().parent
MAP_2 = "59E20205F1CC47708F318FFD00CFF984"
MAP_222 = "22B77CB4EC7A45D09BFF5F847CCBB6B9"
TOKEN = "98093D17DD6E48ABB39567D20946B2F9"


def readbacks(protocol, scenario, report):
    def query(operation, **parameters):
        response = protocol.request(operation, operation, **parameters)
        assert response["success"], response
        return response["result"]

    def expression(text):
        return query("execute_native_line", mode="expression", text=text)["value"]

    campaign = query("get_campaign_info")
    assert campaign["id"] == report["campaignId"] == "DF753520D1B24DCA9A4BF3B99628C3FA"
    assert campaign["name"] == "TestCampaign" and campaign["id"] != report["oldCampaignId"], campaign
    maps = query("list_maps")
    assert {zone["id"]: (zone["name"], zone["tokenCount"], zone["hasFog"]) for zone in maps} == {
        MAP_2: ("Map2", 3, True), MAP_222: ("222", 5, True),
    }, maps
    current = query("get_current_map")
    assert current["mapId"] == report["expectedMap"] == (MAP_2 if scenario in ("saved", "same-guid") else MAP_222)
    tokens = {zone: query("list_tokens", mapId=zone) for zone in (MAP_2, MAP_222)}
    assert list(map(len, tokens.values())) == [3, 5]
    if scenario in ("saved", "same-guid"):
        assert expression(f"getMapName('{MAP_2}')") == "Map2"
        assert set(json.loads(expression("getTokens('json')"))) == {t["id"] for t in tokens[MAP_2]}
        x = expression(f"getTokenX(1, '{TOKEN}')")
        y = expression(f"getTokenY(1, '{TOKEN}')")
        assert (int(x), int(y)) == (500, 200), (x, y)
        assert json.loads(expression("getExposedTokens('json')")) == []
        report["nativeCoordinates"] = [int(x), int(y)]
        report["nativeExposedTokens"] = []
    else:
        assert expression(f"getMapName('{MAP_222}')") == "222"
        exposed = json.loads(expression("getExposedTokens('json')"))
        assert exposed and set(exposed) <= {t["id"] for t in tokens[MAP_222]}, exposed
        report["nativeExposedTokens"] = exposed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("archive", "adapter", "report", "compatibility", "engine", "java", "evidence"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--scenarios", nargs="+",
                        choices=("saved", "fallback", "partial", "same-guid", "stale-server",
                                 "stale-server-ipc", "disconnect"),
                        default=("saved", "fallback", "partial"))
    args = parser.parse_args()
    prior = runpy.run_path(str(MODULE / "Test-NativeCampaignArchive.py"))
    native = runpy.run_path(str(MODULE / "Test-NativeOfflineLifecycle.py"))
    sha = native["digest"]
    fixture_sha = prior["FIXTURE_SHA"]
    production_sha = sha(args.adapter)
    if args.archive.name != "TestCampaign.cmpgn" or sha(args.archive) != fixture_sha:
        parser.error("select the exact reviewed TestCampaign.cmpgn")
    if (production_sha.upper() != json.loads(args.report.read_text(encoding="utf-8"))["runtime"]["sha256"]
            or sha(args.engine) != native["STANDALONE_SHA"]):
        parser.error("select the verified production build and pinned MapTool engine")
    args.evidence.mkdir(parents=True)
    classpath = os.pathsep.join(map(str, (args.adapter, args.engine, args.compatibility)))
    for scenario in args.scenarios:
        root = args.evidence / scenario
        root.mkdir()
        for name in ("data", "home", "logs", "tmp"):
            (root / name).mkdir()
        prior["make_negative_inputs"](root)
        env = native["isolated_env"](root, args.java)
        command = [
            str(args.java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
            "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED",
            "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
            "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
            f"-Duser.home={root / 'home'}", f"-Djava.io.tmpdir={root / 'tmp'}",
            f"-DMAPTOOL_DATADIR={root / 'data'}", f"-DMAPTOOL_LOGDIR={root / 'logs'}",
            "-Disolated.mode=offline", f"-Disolated.root={root}",
            "-Xlog:class+init=info:file=class-init.log", "-cp", classpath,
            "net.rptools.maptool.headless.NativeCampaignActivationProbe", str(args.archive), scenario,
        ]
        with (root / "stderr.log").open("wb") as diagnostics:
            child = subprocess.Popen(command, cwd=root, env=env, text=True, encoding="utf-8",
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=diagnostics)
            protocol = native["Protocol"](child)
            try:
                terminal = "activation_probe_failed" if scenario in ("partial", "stale-server", "disconnect") else "ready"
                while protocol.next().get("event") != terminal:
                    pass
                report = json.loads((root / "activation.json").read_text(encoding="utf-8"))
                prior["prove_handles_closed"]([args.archive, *root.glob("*.input")])
                if scenario == "partial":
                    assert report["outcome"] == "failed_after_installation", report
                    assert not any(json.loads(line).get("event") == "campaign_changed" for line in protocol.observed)
                elif scenario == "stale-server":
                    same = json.loads((root / "same-guid.json").read_text(encoding="utf-8"))
                    assert same["outcome"] == "stale_server_rejected" and same["sameCampaignGuid"]
                    assert same["clientObjectReplaced"] and not same["serverObjectReplaced"]
                elif scenario == "disconnect":
                    same = json.loads((root / "same-guid.json").read_text(encoding="utf-8"))
                    assert same["outcome"] == "disconnect_uncertain" and same["sameCampaignGuid"]
                elif scenario == "stale-server-ipc":
                    preflight = protocol.request("same-guid-preflight", "file_open_preflight")
                    assert preflight["success"], preflight
                    state = preflight["result"]
                    protocol.send("same-guid-open", "file_open",
                                  expectedCampaignId=state["campaignId"],
                                  expectedDirty=state["dirty"], path=str(args.archive))
                    while True:
                        reopened = protocol.next()
                        if reopened.get("id") == "same-guid-open":
                            break
                        assert reopened.get("event") != "campaign_changed", reopened
                    assert not reopened["success"] and reopened["error"]["code"] == "campaign_replacement_uncertain", reopened
                    assert protocol.request("stop", "shutdown")["success"]
                else:
                    assert report["outcome"] == "settled", report
                    if scenario == "same-guid":
                        same = json.loads((root / "same-guid.json").read_text(encoding="utf-8"))
                        assert same["outcome"] == "settled" and same["sameCampaignGuid"]
                        assert same["clientObjectReplaced"] and same["serverObjectReplaced"]
                        assert same["sameSession"] and same["campaignId"] == report["campaignId"]
                    readbacks(protocol, scenario, report)
                    assert protocol.request("stop", "shutdown")["success"]
                assert child.wait(timeout=20) == 0
            finally:
                child.stdin.close()
                try:
                    child.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait(timeout=10)
                protocol.reader.join(timeout=3)
                child.stdout.close()
                (root / "protocol.jsonl").write_text("".join(protocol.observed), encoding="utf-8")
        classes = re.findall(r"Initializing '([^']+)'", (root / "class-init.log").read_text(encoding="utf-8"))
        assert not any(name.endswith(("/MapToolFrame", "/ZoneRenderer", "/ZoneRendererFactory",
                                      "/ZoneViewModel", "/OverlayPanel")) for name in classes)
        assert sha(args.archive) == fixture_sha
        report.update(sourceSha256=fixture_sha, productionSha256=production_sha,
                      jvmExit=child.returncode, noRendererOrFrameInitialization=True)
        (root / "activation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        outcome = (json.loads((root / "same-guid.json").read_text(encoding="utf-8"))["outcome"]
                   if scenario in ("same-guid", "stale-server", "disconnect") else
                   "campaign_replacement_uncertain" if scenario == "stale-server-ipc" else report["outcome"])
        print(f"PASS {scenario} native activation: {outcome}", flush=True)
    print(args.evidence)


if __name__ == "__main__":
    main()
