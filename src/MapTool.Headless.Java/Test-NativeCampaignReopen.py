# SPDX-License-Identifier: AGPL-3.0-or-later
"""Open the verified HM-04.3 save in a fresh, guarded personal GM JVM."""

import argparse
import json
import os
from pathlib import Path
import re
import runpy
import subprocess

MODULE = Path(__file__).resolve().parent
HANDOFF = MODULE.parents[1] / "artifacts/hm04-3-save-validation/session"
SAVED_SHA = "9849c9cf99711b660e5c980731090ce7295024ff4d166ca7e03b3f879a594214"
PRODUCTION_SHA = "f6d4a86d62aca9421c91d1cde8a9cfbd62e32ad648332756f26a7dd248084fd6"
MAP_2 = "59E20205F1CC47708F318FFD00CFF984"
MAP_222 = "22B77CB4EC7A45D09BFF5F847CCBB6B9"
ELF = "98093D17DD6E48ABB39567D20946B2F9"
WITNESS = "HM-04.3 saved witness"


def check_native_readbacks(protocol):
    def query(operation, **params):
        result = protocol.request(operation, operation, **params)
        assert result["success"], result
        return result["result"]

    def expr(text):
        return query("execute_native_line", mode="expression", text=text)["value"]

    status = query("get_status")
    assert status["state"] == "ApplicationReady" and status["personalSessionState"] == "Established"
    campaign = query("get_campaign_info")
    assert campaign["id"] == "DF753520D1B24DCA9A4BF3B99628C3FA" and campaign["name"] == "TestCampaign"
    maps = {item["id"]: item for item in query("list_maps")}
    assert {key: (value["name"], value["tokenCount"]) for key, value in maps.items()} == {
        MAP_2: ("Map2", 3), MAP_222: ("222", 5),
    }
    assert maps[MAP_2]["playerAlias"] == WITNESS and maps[MAP_2]["hasFog"]
    assert query("get_current_map")["mapId"] == MAP_2
    tokens = query("list_tokens", mapId=MAP_2)
    assert len(query("list_tokens", mapId=MAP_222)) == 5
    assert set(json.loads(expr("getTokens('json')"))) == {token["id"] for token in tokens}
    assert (int(expr(f"getTokenX(1,'{ELF}')")), int(expr(f"getTokenY(1,'{ELF}')"))) == (500, 200)
    assert expr(f"getProperty('SaveWitness','{ELF}')") == WITNESS
    assert expr("data.getData('addon:', 'hm04-3-save-witness', 'witness')") == WITNESS
    assert json.loads(expr("getExposedTokens('json')")) == []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "adapter", "compatibility", "engine", "java", "evidence"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    native = runpy.run_path(str(MODULE / "Test-NativeOfflineLifecycle.py"))
    prior = runpy.run_path(str(MODULE / "Test-NativeCampaignArchive.py"))
    sha = native["digest"]
    archive = HANDOFF / "output/hm04-3-validation.cmpgn"
    retained = HANDOFF / "data/tmp/FE623564EE8A45C58334292CEC941DA7.pak"
    recorded = json.loads((HANDOFF / "save-validation.json").read_text(encoding="utf-8"))
    expected = {archive: SAVED_SHA, retained: SAVED_SHA, args.source: prior["FIXTURE_SHA"],
                args.adapter: PRODUCTION_SHA, args.engine: native["STANDALONE_SHA"]}
    if (recorded["sha256"] != SAVED_SHA or Path(recorded["archive"]) != archive
            or Path(recorded["retainedStage"]) != retained or recorded["retainedStageSha256"] != SAVED_SHA
            or recorded["productionSha256"] != PRODUCTION_SHA):
        parser.error("HM-04.3 handoff identity differs from the accepted record")
    if args.source.name != "TestCampaign.cmpgn" or any(sha(path) != digest for path, digest in expected.items()):
        parser.error("source, archive, retained stage, production artifact or engine hash differs")

    root = args.evidence
    if root.is_relative_to(HANDOFF.parent):
        parser.error("use a fresh evidence directory outside the save validation session")
    root.mkdir(parents=True)
    for name in ("data", "home", "logs", "tmp", "probe"):
        (root / name).mkdir()
    env = native["isolated_env"](root, args.java)
    classpath = os.pathsep.join(map(str, (args.adapter, args.engine, root / "probe", args.compatibility)))
    test_java = MODULE / "src/test/java/net/rptools/maptool/headless"
    subprocess.run([str(args.java / "bin/javac.exe"), "-encoding", "UTF-8", "-proc:none", "-cp", classpath,
                    "-d", str(root / "probe"), str(test_java / "NativeCampaignActivationProbe.java"),
                    str(test_java / "NativeCampaignReopenProbe.java")], cwd=root, env=env, timeout=35, check=True)
    command = [
        str(args.java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
        "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED",
        "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
        "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
        f"-Duser.home={root / 'home'}", f"-Djava.io.tmpdir={root / 'tmp'}",
        f"-DMAPTOOL_DATADIR={root / 'data'}", f"-DMAPTOOL_LOGDIR={root / 'logs'}",
        "-Disolated.mode=offline", f"-Disolated.root={root}", f"-Dheadless.test.reopenOriginal={args.source}",
        "-Xlog:class+init=info:file=class-init.log", "-cp", classpath,
        "net.rptools.maptool.headless.NativeCampaignActivationProbe", str(archive), "reopen",
    ]
    with (root / "stderr.log").open("wb") as diagnostics:
        child = subprocess.Popen(command, cwd=root, env=env, text=True, encoding="utf-8",
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=diagnostics)
        protocol = native["Protocol"](child)
        try:
            while protocol.next().get("event") != "ready":
                pass
            check_native_readbacks(protocol)
            fresh = json.loads((root / "fresh.json").read_text(encoding="utf-8"))
            assert fresh["pid"] == child.pid and fresh["datastoreRecords"] == 0, fresh
            prior["prove_handles_closed"]([archive, retained, args.source])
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
            if any(sha(path) != digest for path, digest in expected.items()):
                raise AssertionError("An input changed during reopen validation")
    classes = re.findall(r"Initializing '([^']+)'", (root / "class-init.log").read_text(encoding="utf-8"))
    # NativeContext.playerView uses ZoneViewModel.makePlayerView statically.
    assert not any(name.endswith(("/MapToolFrame", "/ZoneRenderer", "/ZoneRendererFactory",
                                  "/OverlayPanel")) for name in classes)
    assert not list(root.rglob("*.cmpgn")) and not list(root.rglob("*.pak"))
    report = json.loads((root / "reopen.json").read_text(encoding="utf-8"))
    report.update(archiveSha256=SAVED_SHA, retainedStageSha256=SAVED_SHA, originalSha256=prior["FIXTURE_SHA"],
                  productionSha256=PRODUCTION_SHA, pid=child.pid, closedArchiveHandles=True,
                  noRendererOrFrameInitialization=True,
                  nativePlayerViewHelperInitialized=any(name.endswith("/ZoneViewModel") for name in classes),
                  nativeReadbacksPassed=True, jvmExit=child.returncode)
    (root / "reopen.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("PASS fresh JVM, native activation and datastore import, exact persisted model, readbacks and shutdown")
    print(root)


if __name__ == "__main__":
    main()
