# SPDX-License-Identifier: AGPL-3.0-or-later
"""Run the single authorized HM-04.3 save and safety validation on Windows."""

import argparse
import json
import os
from pathlib import Path
import re
import runpy
import stat
import subprocess

MODULE = Path(__file__).resolve().parent
APPROVED = Path(r"F:\GitHub\Headless MapTool\artifacts\hm04-3-save-validation\session")


def require_canonical_directory(path):
    for part in (path, *path.parents):
        if part.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError(f"Reparse point on approved path: {part}")
    if not path.is_dir() or str(path.resolve(strict=True)) != str(path):
        raise ValueError(f"Noncanonical approved directory: {path}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "adapter", "compatibility", "engine", "java"):
        parser.add_argument(name, type=lambda value: Path(value).resolve(strict=True))
    parser.add_argument("production_sha256")
    args = parser.parse_args()
    native = runpy.run_path(str(MODULE / "Test-NativeOfflineLifecycle.py"))
    archive = runpy.run_path(str(MODULE / "Test-NativeCampaignArchive.py"))
    digest = native["digest"]
    fixture_sha = archive["FIXTURE_SHA"]
    if args.source.name != "TestCampaign.cmpgn" or digest(args.source) != fixture_sha:
        parser.error("expected the exact reviewed source archive")
    if digest(args.adapter) != args.production_sha256.lower() or digest(args.engine) != native["STANDALONE_SHA"]:
        parser.error("expected the verified production artifact and pinned engine")
    require_canonical_directory(APPROVED.parent.parent)
    APPROVED.parent.mkdir()  # Create exclusively. Never reuse an existing validation root.
    root = APPROVED
    root.mkdir()
    require_canonical_directory(root)
    for name in ("data", "home", "logs", "tmp", "output", "negative"):
        directory = root / name
        directory.mkdir()
        require_canonical_directory(directory)
    archive["make_negative_inputs"](root)
    env = native["isolated_env"](root, args.java)
    classpath = os.pathsep.join(map(str, (args.adapter, args.engine, args.compatibility)))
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
        "net.rptools.maptool.headless.NativeCampaignActivationProbe", str(args.source), "save",
    ]
    with (root / "stderr.log").open("wb") as diagnostics:
        child = subprocess.Popen(command, cwd=root, env=env, text=True, encoding="utf-8",
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=diagnostics)
        protocol = native["Protocol"](child)
        try:
            while protocol.next().get("event") != "ready":
                pass
            report = json.loads((root / "save-validation.json").read_text(encoding="utf-8"))
            target = root / "output/hm04-3-validation.cmpgn"
            retained = Path(report["retainedStage"])
            assert Path(report["archive"]) == target and digest(target) == report["sha256"]
            archive["prove_handles_closed"]([args.source, target, retained])
            active = protocol.request("active", "get_campaign_info")
            assert active["success"] and active["result"]["id"] == report["campaignId"], active
            active_map = protocol.request("map", "get_current_map")
            assert active_map["success"] and active_map["result"]["mapId"] == report["activeMapId"], active_map
            marker = protocol.request("witness", "execute_native_line", mode="expression",
                                      text="getProperty('SaveWitness','98093D17DD6E48ABB39567D20946B2F9')")
            assert marker["success"] and marker["result"]["value"] == "HM-04.3 saved witness", marker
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
    assert digest(args.source) == fixture_sha
    report.update(sourceSha256=fixture_sha, productionSha256=digest(args.adapter),
                  closedArchiveHandles=True, noRendererOrFrameInitialization=True, jvmExit=child.returncode)
    (root / "save-validation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("PASS native save, authorization, archive inspection and graceful shutdown")
    print(root / "save-validation.json")


if __name__ == "__main__":
    main()
