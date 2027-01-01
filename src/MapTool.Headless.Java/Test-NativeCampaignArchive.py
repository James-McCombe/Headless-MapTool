# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify the reviewed TestCampaign.cmpgn with the production Headless runtime."""

import argparse
import ctypes
from ctypes import wintypes
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
from zipfile import ZipFile


MODULE = Path(__file__).resolve().parent
FIXTURE_SHA = "34c9be79b41317afe9367223905db6b2e7fce37cbef6c28dea95db27f679091d"
PRODUCTION_SHA = "4938c78c011f3c9a3fe9e9d5fc02eb402778d9de6c5be448d0a54ee017329689"


def make_negative_inputs(root):
    (root / "malformed.input").write_bytes(b"not a ZIP container")
    # Minimal decoder inputs with deliberately absent or invalid campaign content.
    for name, version, body in (
        ("unsupported", "99.0.0", None),
        ("wrong-format", "1.15.0", "<string>not a campaign</string>"),
        ("decode-failure", "1.15.0", "<string>unterminated"),
    ):
        with ZipFile(root / f"{name}.input", "x") as packed:
            packed.writestr("properties.xml",
                            "<map><entry><string>version</string><string>1.18.9</string></entry>"
                            f"<entry><string>campaignVersion</string><string>{version}</string></entry></map>")
            if body is not None:
                packed.writestr("content.xml", body)


def prove_handles_closed(paths):
    # Windows share mode 0 checks that no archive reader is still open, without
    # renaming, writing or deleting either the reviewed source or test inputs.
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    open_read = kernel.CreateFileW
    open_read.argtypes = (wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID,
                          wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE)
    open_read.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
    kernel.CloseHandle.restype = wintypes.BOOL
    for path in paths:
        handle = open_read(str(path), 0x80000000, 0, None, 3, 0x80, None)  # GENERIC_READ, OPEN_EXISTING
        if handle == ctypes.c_void_p(-1).value:
            raise ctypes.WinError(ctypes.get_last_error())
        if not kernel.CloseHandle(handle):
            raise ctypes.WinError(ctypes.get_last_error())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("archive", "adapter", "engine", "java", "evidence"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    native = runpy.run_path(str(MODULE / "Test-NativeOfflineLifecycle.py"))
    digest = native["digest"]
    if args.archive.name != "TestCampaign.cmpgn" or digest(args.archive) != FIXTURE_SHA:
        parser.error("select the exact reviewed TestCampaign.cmpgn fixture")
    if digest(args.adapter) != PRODUCTION_SHA or digest(args.engine) != native["STANDALONE_SHA"]:
        parser.error("select the accepted HM-03 production JAR and pinned MapTool 1.18.9 engine")
    root = args.evidence
    root.mkdir(parents=True)
    for name in ("data", "home", "logs", "tmp", "probe"):
        (root / name).mkdir()
    make_negative_inputs(root)
    env = native["isolated_env"](root, args.java)
    classpath = os.pathsep.join(map(str, (args.adapter, args.engine, root / "probe")))
    guard = MODULE / "src/isolatedHost/java"
    probe = MODULE / "src/test/java/net/rptools/maptool/headless/NativeCampaignArchiveProbe.java"
    subprocess.run([str(args.java / "bin/javac.exe"), "-encoding", "UTF-8", "-proc:none",
                    "-cp", classpath, "-d", str(root / "probe"), str(probe),
                    *[str(guard / f"{name}.java") for name in (
                        "IsolatedNetworkGuard", "IsolatedPreferencesFactory", "CampaignPreflight",
                        "ReviewedFixtureProfile")]], cwd=root, env=env, timeout=35, check=True)
    command = [
        str(args.java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
        "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED",
        "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
        "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
        f"-Duser.home={root / 'home'}", f"-Djava.io.tmpdir={root / 'tmp'}",
        f"-DMAPTOOL_DATADIR={root / 'data'}", f"-DMAPTOOL_LOGDIR={root / 'logs'}",
        "-Disolated.mode=offline", f"-Disolated.root={root}", f"-Dheadless.test.reviewedArchive={args.archive}",
        "-Xlog:class+init=info:file=class-init.log", "-cp", classpath,
        "net.rptools.maptool.headless.NativeCampaignArchiveProbe", "--mode", "application",
        "--startup", "blank-campaign",
    ]
    with (root / "stderr.log").open("wb") as log:
        child = subprocess.Popen(command, cwd=root, env=env, text=True, encoding="utf-8",
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log)
        protocol = native["Protocol"](child)
        try:
            while protocol.next().get("event") != "ready":
                pass
            (root / "inspect.trigger").touch()
            status = protocol.request("after-inspection", "get_status")
            assert status["success"], status
            assert not (root / "inspection-failed.txt").exists(), (root / "stderr.log").read_text(encoding="utf-8")
            report = json.loads((root / "inspection.json").read_text(encoding="utf-8"))
            prove_handles_closed([args.archive, *root.glob("*.input")])
            assert digest(args.archive) == FIXTURE_SHA
            state = protocol.request("active-after", "get_campaign_info")
            assert state["success"] and state["result"]["id"] == report["activeCampaign"], state
            assert not any(json.loads(line).get("event") in ("campaign_changed", "map_updated")
                           for line in protocol.observed)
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
    classes = re.findall(r"Initializing '([^']+)'", (root / "class-init.log").read_text(encoding="utf-8"))
    assert not any(name.endswith(("/MapToolFrame", "/ZoneRenderer", "/ZoneRendererFactory",
                                  "/ZoneViewModel", "/OverlayPanel"))
                   for name in classes)
    assert digest(args.archive) == FIXTURE_SHA
    report.update(sourceSha256=FIXTURE_SHA, productionSha256=PRODUCTION_SHA, jvmExit=child.returncode,
                  closedArchiveHandles=True, noRendererOrFrameInitialization=True)
    (root / "inspection.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("PASS native campaign decode, inspected state, error cases, isolation and native shutdown")
    print(root)


if __name__ == "__main__":
    main()
