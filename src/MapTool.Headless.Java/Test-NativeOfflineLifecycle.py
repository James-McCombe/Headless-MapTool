# SPDX-License-Identifier: AGPL-3.0-or-later
"""Focused IPC checks against separately compiled production classes on pinned Java 21."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
from queue import Queue
import re
import subprocess
import tempfile
from threading import Thread


MAIN = "net.rptools.maptool.headless.OfflineLifecycleMonitor"
STANDALONE_SHA = "23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9"
GRASS_SHA = "e305a00823f88464cf284b47575b55f01346218773f97a80e2b1827b28daeb46"
MONITOR = """
package net.rptools.maptool.headless;

public final class OfflineLifecycleMonitor {
    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                    IsolatedNetworkGuard.offlineNetworkChecks(),
                    IsolatedNetworkGuard.offlineProtectedWrites());
        }));
        NativeAdapter.main(args);
    }
}
"""


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def isolated_env(stage, java):
    windows = Path(os.environ["SystemRoot"])
    return {
        "SystemRoot": str(windows), "WINDIR": str(windows),
        "PATH": os.pathsep.join(str(path) for path in (java / "bin", windows / "System32", windows)),
        **{key: str(stage / directory) for key, directory in (
            ("TMP", "tmp"), ("TEMP", "tmp"), ("USERPROFILE", "home"),
            ("APPDATA", "home"), ("LOCALAPPDATA", "home"), ("HOME", "home"))},
    }


class Protocol:
    def __init__(self, child):
        self.child = child
        self.lines = Queue()
        self.observed = []
        self.reader = Thread(target=self.read_lines, daemon=True)
        self.reader.start()

    def read_lines(self):
        for line in self.child.stdout:
            self.observed.append(line)
            self.lines.put(line)
        self.lines.put(None)

    def next(self):
        line = self.lines.get(timeout=40)
        assert line is not None, "Unexpected end of protocol output"
        return json.loads(line)

    def request(self, request_id, operation, **parameters):
        self.child.stdin.write(json.dumps(dict(id=request_id, operation=operation, parameters=parameters)) + "\n")
        self.child.stdin.flush()
        result = self.next()
        assert result["id"] == request_id, result
        return result


def run_cases(classes, standalone, java, evidence):
    assert digest(standalone) == STANDALONE_SHA
    module = Path(__file__).resolve().parent
    fixture = module / "src/isolatedHost/java/IsolatedNetworkGuard.java"
    classpath = os.pathsep.join(map(str, (classes, standalone)))
    with tempfile.TemporaryDirectory(prefix="headless-offline-support-") as support_dir:
        support = Path(support_dir)
        (support / "tmp").mkdir()
        (support / "home").mkdir()
        source = support / "OfflineLifecycleMonitor.java"
        source.write_text(MONITOR, encoding="utf-8")
        subprocess.run([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8",
                        "-cp", classpath, "-d", str(support), str(fixture), str(source)],
                       cwd=support, env=isolated_env(support, java), timeout=30, check=True)
        evidence.mkdir(parents=True, exist_ok=False)

        @contextmanager
        def session(name, arguments, *, expected_exit=0, extra_env=None, dirty_data=False):
            with tempfile.TemporaryDirectory(prefix=f"headless-offline-{name}-") as session_path:
                stage = Path(session_path)
                for directory in ("home", "tmp", "data", "logs"):
                    (stage / directory).mkdir()
                sentinel = stage / "data/owner-sentinel"
                if dirty_data:
                    sentinel.write_bytes(b"preserve")
                args = [str(java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                        "-Dmaptool.mcpObserver=true", "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
                        f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                        f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                        f"-Disolated.root={stage}", "-Disolated.mode=offline",
                        "-Disolated.traceFirstNetworkCheck=true", "-Disolated.traceProtectedWrites=true",
                        "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
                        "-Xlog:class+init=info:file=class-init.log", "-cp", classpath + os.pathsep + str(support),
                        MAIN, *arguments]
                stderr_path = evidence / f"{name}.stderr.log"
                with stderr_path.open("wb") as stderr:
                    child = subprocess.Popen(args, cwd=stage, env=isolated_env(stage, java) | (extra_env or {}),
                                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr,
                                             text=True, encoding="utf-8")
                    protocol = Protocol(child)
                    try:
                        yield protocol, stage
                        assert child.wait(timeout=10) == expected_exit, (name, child.returncode)
                        if dirty_data:
                            assert sentinel.read_bytes() == b"preserve"
                        if expected_exit:
                            assert not (stage / "data/resource").exists()
                    finally:
                        if child.poll() is None:
                            child.kill()
                            child.wait(timeout=5)
                        protocol.reader.join(timeout=5)
                        child.stdin.close()
                        child.stdout.close()
                        (evidence / f"{name}.jsonl").write_text("".join(protocol.observed), encoding="utf-8")
                        trace = stage / "class-init.log"
                        if trace.exists():
                            (evidence / f"{name}.class-init.log").write_bytes(trace.read_bytes())
                diagnostics = stderr_path.read_text(encoding="utf-8")
                assert "GUARD networkChecks=0 protectedWrites=0" in diagnostics, diagnostics
                initialized = re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8"))
                forbidden = ("MapToolClient", "MapToolServer", "ConnectionFactory", "DirectConnection",
                             "SocketConnection", "MapToolFrame", "ZoneRenderer", "WindowsPreferences",
                             "FileSystemPreferences", "AssetLoader$ImageRetrievalRequest")
                assert not any(cls.rsplit("/", 1)[-1] in forbidden for cls in initialized)
                if not expected_exit:
                    assert "net/rptools/maptool/model/CampaignFactory" in initialized
                    assert "net/rptools/maptool/headless/OfflinePreferencesFactory" in initialized
                    assert "Resolved native Grasslands texture c93660c09e3d3f9aff04df49a6c594b4" in diagnostics
                else:
                    assert "net/rptools/maptool/model/CampaignFactory" not in initialized
            assert not stage.exists(), stage
            print(f"PASS {name} exit={expected_exit} guarded network=0 protected writes=0 cleanup=verified")

        mode = ["--mode", "offline"]

        def ready(protocol):
            initialized = protocol.next()
            readiness = protocol.next()
            assert initialized["event"] == "campaign_initialized" and initialized["version"] == 1
            assert readiness["event"] == "ready" and readiness["version"] == 1
            status = dict(mode="offline", state="OfflineReady", connected=False, synchronizing=False,
                          executionReady=False, windows=0)
            assert readiness["data"] == status
            return initialized["data"], status

        with session("offline-shutdown", mode) as (protocol, stage):
            campaign, status = ready(protocol)
            assert campaign["id"] and campaign["mapCount"] == 1 and campaign["landingMapId"] == ""
            assert protocol.request("status", "get_status")["result"] == status
            assert protocol.request("campaign", "get_campaign_info")["result"] == campaign
            grass, = protocol.request("maps", "list_maps")["result"]
            assert grass["id"] and grass == dict(id=grass["id"], name="Grasslands", tokenCount=0, visible=True,
                                               playerAlias="", hasFog=False, vision="OFF", gridSize=100)
            assert protocol.request("tokens", "list_tokens", mapId=grass["id"])["result"] == []
            assert protocol.request("missing-map", "list_tokens")["error"]["code"] == "invalid_request"
            assert protocol.request("unknown-map", "list_tokens", mapId="0" * 32)["error"]["code"] == "invalid_request"
            for op in ("prepare_mutation", "advance_initiative", "set_current_map", "save_campaign",
                       "load_campaign", "export_campaign", "import_add_on_library", "execute_macro",
                       "initialize_framework", "get_observer_status"):
                denied = protocol.request(op, op)
                assert denied["success"] is False and denied["error"]["code"] == "unsupported_operation", denied
            assert protocol.request("campaign-after", "get_campaign_info")["result"] == campaign
            assert digest(stage / "data/resource/Default/Textures/Grass.png") == GRASS_SHA
            assert protocol.request("shutdown", "shutdown")["result"] == {"accepted": True}
        assert [m["event"] for m in map(json.loads, protocol.observed) if "event" in m] == ["campaign_initialized", "ready"]

        with session("offline-eof", mode) as (protocol, _):
            ready(protocol)
            protocol.child.stdin.close()
        assert len(protocol.observed) == 2

        failures = {
            "connected-config-required": ([], {}),
            "mixed-host": (mode + ["--host", "rejected.invalid"], {}),
            "mixed-port": (mode + ["--port", "1"], {}),
            "mixed-username": (mode + ["--username", "rejected"], {}),
            "mixed-credential": (mode, {"MAPTOOL_GM_PASSWORD": "synthetic-test-only"}),
            "mixed-remote-env": (mode, {"MAPTOOL_HOST": "rejected.invalid", "MAPTOOL_PORT": "1",
                                       "MAPTOOL_USERNAME": "rejected"}),
            "mixed-mutation": (mode + ["--mutation-control", "rejected"], {}),
            "mixed-campaign": (mode + ["--campaign", "rejected"], {}),
            "dirty-startup": (mode, {}),
        }
        for name, (args, overrides) in failures.items():
            with session(name, args, expected_exit=1, extra_env=overrides, dirty_data=name == "dirty-startup") as (protocol, _):
                assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)
            assert len(protocol.observed) == 1
    assert not support.exists() and digest(standalone) == STANDALONE_SHA


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ("classes", "standalone", "java-home", "evidence-dir"):
        parser.add_argument("--" + argument, type=Path, required=True)
    args = parser.parse_args()
    run_cases(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(), args.evidence_dir.resolve())


if __name__ == "__main__":
    main()
