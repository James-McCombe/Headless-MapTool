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
import secrets
import subprocess
import tempfile
from threading import Thread


MAIN = "net.rptools.maptool.headless.OfflineLifecycleMonitor"
STANDALONE_SHA = "23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9"
GRASS_SHA = "e305a00823f88464cf284b47575b55f01346218773f97a80e2b1827b28daeb46"
LIBRARY_SHA = "7DAF9302401D02C50DB07EA5954570E043DDB7CECE0595F103C93DFF3981747A"
LIBRARY_ASSET = "7e082385d9de6358d65128705e39244b"
LIBRARY_NAMESPACE = "org.headless.preparation"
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
        if (Boolean.getBoolean("headless.test.inspectPreparedLibrary")) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    var data = new net.rptools.maptool.model.gamedata.DataStoreManager()
                            .toDto().get(5, java.util.concurrent.TimeUnit.SECONDS);
                    var archive = new net.rptools.lib.MD5Key("7e082385d9de6358d65128705e39244b");
                    var macro = new net.rptools.lib.MD5Key("[r: \\"headless-preparation-marker\\"]\\n"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    System.err.printf("LIBRARY datastore=%d archiveGlobal=%b macroGlobal=%b%n", data.getDataCount(),
                            net.rptools.maptool.model.AssetManager.hasAssetInMemory(archive),
                            net.rptools.maptool.model.AssetManager.hasAssetInMemory(macro));
                } catch (Exception failure) {
                    failure.printStackTrace(System.err);
                }
            }));
        }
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

    def send(self, request_id, operation, **parameters):
        self.child.stdin.write(json.dumps(dict(id=request_id, operation=operation, parameters=parameters)) + "\n")
        self.child.stdin.flush()

    def request(self, request_id, operation, **parameters):
        self.send(request_id, operation, **parameters)
        result = self.next()
        assert result["id"] == request_id, result
        return result


def library_cases(session, ready, mode, fixture):
    assert digest(fixture).upper() == LIBRARY_SHA

    def startup(path):
        return mode + ["--library-input", str(path), "--library-sha256", LIBRARY_SHA,
                       "--library-namespace", LIBRARY_NAMESPACE, "--library-version", "1.0.0"]

    def identity(campaign):
        return dict(campaignId=campaign["id"], sha256=LIBRARY_SHA, namespace=LIBRARY_NAMESPACE, version="1.0.0")

    def result(protocol, request_id, operation, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is True, response
        return response["result"]

    def reject(protocol, request_id, operation, code, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is False and response["error"]["code"] == code, response

    def shutdown(protocol):
        assert result(protocol, "shutdown", "shutdown") == {"accepted": True}

    def only_offline_events(protocol):
        assert [m["event"] for m in map(json.loads, protocol.observed) if "event" in m] == [
            "campaign_initialized", "ready"]

    with session("no-library-authorization", mode, inspect_library=True) as (protocol, _):
        campaign, status = ready(protocol)
        assert campaign["name"] == "Default" and campaign["mapCount"] == 1
        assert result(protocol, "status", "get_status") == status
        assert result(protocol, "empty", "list_prepared_libraries") == []
        reject(protocol, "unauthorized", "prepare_library", "library_not_authorized", **identity(campaign))
        shutdown(protocol)
    only_offline_events(protocol)

    for name, args in {
        "incomplete-authorization": mode + ["--library-input", str(fixture)],
        "invalid-local-path": startup(fixture.with_name("invalid|archive.mtlib")),
        "remote-authorization": startup("https://example.invalid/reviewed.mtlib"),
        "file-uri-authorization": startup(fixture.as_uri()),
        "connected-rejects-library-options": startup(fixture)[2:],
    }.items():
        with session(name, args, expected_exit=1) as (protocol, _):
            assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)
        assert len(protocol.observed) == 1

    with session("prepare-and-inspect", startup(fixture), inspect_library=True, expect_release=True) as (protocol, stage):
        campaign, status = ready(protocol)
        reviewed = identity(campaign)
        maps = result(protocol, "maps-before", "list_maps")
        grass, = maps
        assert grass["name"] == "Grasslands" and grass["tokenCount"] == 0 and grass["id"]
        assert result(protocol, "tokens-before", "list_tokens", mapId=grass["id"]) == []
        assert result(protocol, "list-before", "list_prepared_libraries") == []
        reject(protocol, "get-before", "get_prepared_library", "library_not_prepared", **reviewed)
        for name, changes in {
            "sha": {"sha256": "0" * 64}, "campaign": {"campaignId": "0" * 32},
            "version": {"version": "2.0.0"}, "namespace": {"namespace": "org.headless.other"},
        }.items():
            reject(protocol, "wrong-" + name, "prepare_library", "library_not_authorized", **(reviewed | changes))
        for key, value in {"path": str(fixture), "url": "https://example.invalid/reviewed.mtlib"}.items():
            reject(protocol, key, "prepare_library", "invalid_request", **(reviewed | {key: value}))
        assert result(protocol, "still-empty", "list_prepared_libraries") == []

        prepared = result(protocol, "prepare", "prepare_library", **reviewed)
        assert prepared == dict(**reviewed, state="prepared", prepared=True, registered=False, initialized=False,
                                name="Headless preparation fixture", assetKey=LIBRARY_ASSET, storedMacros=["probe"])
        assert result(protocol, "list-after", "list_prepared_libraries") == [prepared]
        assert result(protocol, "get-after", "get_prepared_library", **reviewed) == prepared
        assert result(protocol, "reuse", "prepare_library", **reviewed) == prepared
        reject(protocol, "conflict", "prepare_library", "library_not_authorized", **(reviewed | {"version": "2.0.0"}))
        reject(protocol, "other-get", "get_prepared_library", "library_not_authorized",
               **(reviewed | {"namespace": "org.headless.other"}))
        for operation in ("register_library", "import_add_on_library", "initialize_framework",
                          "execute_macro", "execute_javascript", "set_game_data", "save_campaign", "advance_initiative"):
            reject(protocol, operation, operation, "unsupported_operation")
        assert result(protocol, "status-after", "get_status") == status
        assert result(protocol, "campaign-after", "get_campaign_info") == campaign
        assert result(protocol, "maps-after", "list_maps") == maps
        assert result(protocol, "tokens-after", "list_tokens", mapId=grass["id"]) == []
        assert not list((stage / "data").glob("offline-library-*"))
        shutdown(protocol)
    only_offline_events(protocol)

    with tempfile.TemporaryDirectory(prefix="headless-mismatched-library-") as input_dir:
        altered = Path(input_dir) / "altered.mtlib"
        altered.write_bytes(fixture.read_bytes() + b"changed")
        with session("changed-archive", startup(altered), inspect_library=True) as (protocol, stage):
            campaign, _ = ready(protocol)
            reject(protocol, "changed", "prepare_library", "preparation_failed", **identity(campaign))
            assert result(protocol, "not-published", "list_prepared_libraries") == []
            assert not list((stage / "data").glob("offline-library-*"))
            shutdown(protocol)
    assert not altered.exists()

    with session("shutdown-with-pending-preparation", startup(fixture), inspect_library=True) as (protocol, _):
        campaign, _ = ready(protocol)
        for request_id, op, params in (("queued", "prepare_library", identity(campaign)), ("stop", "shutdown", {})):
            protocol.child.stdin.write(json.dumps(dict(id=request_id, operation=op, parameters=params)) + "\n")
        protocol.child.stdin.flush()
        response = protocol.next()
        if response["id"] == "queued":
            assert response["success"] is True, response
            response = protocol.next()
        assert response == dict(id="stop", success=True, result={"accepted": True})
    assert json.loads(protocol.observed[-1])["id"] == "stop"
    only_offline_events(protocol)
    assert digest(fixture).upper() == LIBRARY_SHA


def activation_cases(session, ready, mode, fixture):
    sha = "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40"
    asset = "61c47033f8061a6507529515d5eeac7c"
    namespace = "org.headless.activation"
    assert digest(fixture).upper() == sha
    assert hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest() == asset
    args = ["--library-input", str(fixture), "--library-sha256", sha,
            "--library-namespace", namespace, "--library-version", "1.0.0"]
    activation = "activate_prepared_library"

    def respond(protocol, request_id, operation, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is True, response
        return response["result"]

    def reject(protocol, request_id, operation, code, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is False and response["error"]["code"] == code, response

    def identity(campaign):
        return dict(campaignId=campaign["id"], sha256=sha, namespace=namespace, version="1.0.0")

    def shutdown(protocol):
        assert respond(protocol, "shutdown", "shutdown") == {"accepted": True}

    def disposal(protocol):
        event = protocol.next()
        assert event["event"] == "library_disposal" and event["version"] == 1
        result = event["data"]
        assert result["state"] == "disposed" and not result["prepared"] and not result["registered"], result
        return result

    with session("activation-without-approval", mode + args, expect_release=True) as (protocol, _):
        campaign, ready_state = ready(protocol)
        base = identity(campaign)
        target = base | dict(assetKey=asset)
        reject(protocol, "before-preparation", "get_library_status", "library_not_prepared", **target)
        prepared = respond(protocol, "prepare", "prepare_library", **base)
        assert prepared["assetKey"] == asset and prepared["state"] == "prepared"
        reject(protocol, "missing-approval", activation, "activation_not_authorized", **target)
        reject(protocol, "no-trusted-grant", activation, "activation_not_authorized",
               **target, approval=secrets.token_hex(32))
        assert respond(protocol, "readiness", "get_status") == ready_state
        shutdown(protocol)

    approval = secrets.token_hex(32)
    trusted = ["--library-activation-asset-key", asset]
    env = {"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": approval}
    with session("connected-rejects-activation-options", args + trusted, expected_exit=1,
                 extra_env=env) as (protocol, _):
        assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)

    with session("activation-success", mode + args + trusted, extra_env=env, expect_release=True) as (protocol, _):
        campaign, ready_state = ready(protocol)
        base = identity(campaign)
        target = base | dict(assetKey=asset)
        maps = respond(protocol, "maps-before", "list_maps")
        assert len(maps) == 1 and maps[0]["tokenCount"] == 0
        respond(protocol, "prepare", "prepare_library", **base)
        assert respond(protocol, "prepared-status", "get_library_status", **target)["state"] == "prepared"
        reject(protocol, "wrong-token", activation, "activation_not_authorized", **target, approval=secrets.token_hex(32))
        reject(protocol, "wrong-campaign", activation, "library_not_authorized",
               **(target | {"campaignId": "0"*32}), approval=approval)
        reject(protocol, "wrong-version", activation, "library_not_authorized",
               **(target | {"version": "2.0.0"}), approval=approval)
        reject(protocol, "wrong-asset", activation, "library_not_authorized",
               **(target | {"assetKey": "0"*32}), approval=approval)
        reject(protocol, "path-in-activation", activation, "invalid_request", **target, approval=approval, path=str(fixture))

        protocol.send("activate", activation, **target, approval=approval)
        interim = respond(protocol, "initializing-status", "get_library_status", **target)
        assert interim["state"] in {"activating", "registered", "initializing"} and not interim["initialized"], interim
        assert respond(protocol, "offline-readiness", "get_status") == ready_state
        completed = protocol.next()
        assert completed["id"] == "activate" and completed["success"] is True, completed
        assert completed["result"]["state"] == "initialized" and completed["result"]["initialized"], completed
        assert completed["result"]["registered"] and completed["result"]["activationOutcome"] == "initialized"
        assert respond(protocol, "initialized-status", "get_library_status", **target) == completed["result"]
        assert respond(protocol, "get-prepared", "get_prepared_library", **base)["initialized"]
        reject(protocol, "duplicate", activation, "activation_consumed", **target, approval=approval)
        reject(protocol, "no-macro", "execute_macro", "unsupported_operation")
        assert respond(protocol, "campaign-after", "get_campaign_info") == campaign
        assert respond(protocol, "maps-after", "list_maps") == maps
        assert respond(protocol, "tokens-after", "list_tokens", mapId=maps[0]["id"]) == []
        shutdown(protocol)
        assert disposal(protocol)["activationOutcome"] == "initialized"

    approval = secrets.token_hex(32)
    with session("activation-pipelined-shutdown", mode + args + trusted,
                 extra_env={"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": approval}, expect_release=True) as (protocol, _):
        campaign, _ = ready(protocol)
        base = identity(campaign)
        respond(protocol, "prepare", "prepare_library", **base)
        protocol.send("activate", activation, **base, assetKey=asset, approval=approval)
        shutdown(protocol)
        final = disposal(protocol)
        assert final["activationOutcome"] == "cancelled" and not final["initialized"], final
    assert digest(fixture).upper() == sha


def run_cases(classes, standalone, java, evidence, library_fixture=None, activation_fixture=None):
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
        def session(name, arguments, *, expected_exit=0, extra_env=None, dirty_data=False,
                    inspect_library=False, expect_release=False):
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
                        *(["-Dheadless.test.inspectPreparedLibrary=true"] if inspect_library else []),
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
                        assert not list((stage / "data").glob("offline-library-*"))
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
                if library_fixture is not None:
                    assert not any(cls.rsplit("/", 1)[-1] in {"LibraryManager", "AddOnLibraryManager",
                                                               "JSScriptEngine"} for cls in initialized)
                if activation_fixture is not None:
                    native_names = {cls.rsplit("/", 1)[-1] for cls in initialized}
                    assert not native_names.intersection({"DataStoreManager", "DataStoreUpdateClientsProxy",
                                                          "ServerCommandClientImpl"}), diagnostics
                    if name == "activation-success":
                        assert "Reviewed native callback order: first-js|first-mts|init-js|init-mts" in diagnostics
                        assert {"MemoryDataStore", "AddOnLibraryManager", "JSScriptEngine"} <= native_names
                if inspect_library:
                    assert "LIBRARY datastore=0 archiveGlobal=false macroGlobal=false" in diagnostics, diagnostics
                if expect_release:
                    assert "Offline prepared library resources released" in diagnostics
                    assert "net/rptools/maptool/model/library/addon/AddOnLibraryImporter" in initialized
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

        if activation_fixture is not None:
            activation_cases(session, ready, mode, activation_fixture)
        elif library_fixture is not None:
            library_cases(session, ready, mode, library_fixture)
        else:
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
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--library-fixture", type=Path)
    mode.add_argument("--activation-fixture", type=Path)
    args = parser.parse_args()
    run_cases(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(), args.evidence_dir.resolve(),
              args.library_fixture.resolve() if args.library_fixture else None,
              args.activation_fixture.resolve() if args.activation_fixture else None)


if __name__ == "__main__":
    main()
