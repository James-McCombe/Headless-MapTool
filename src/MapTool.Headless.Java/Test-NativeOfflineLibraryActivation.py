# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build the reviewed marker archive and run guarded offline activation cases."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import runpy
import tempfile
import zipfile

MODULE = Path(__file__).resolve().parent
SUPPORT = runpy.run_path(str(MODULE / "Test-NativeOfflineLibraryPreparation.py"))
NAMESPACE = "org.headless.activation"
VERSION = "1.0.0"
FIXTURE_SHA = "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40"


def fixture():
    entries = {
        "library.json": json.dumps(dict(name="Headless activation marker", namespace=NAMESPACE, version=VERSION,
                                        allowsUriAccess=False), sort_keys=True),
        "events.json": json.dumps({"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                                              {"name": "onInit", "js": "public/init.js", "mts": "init"}]}),
        "library/public/first.js": 'Markers.append("first-js", true);',
        "library/public/init.js": 'Markers.append("init-js", false); if (Markers.fail()) throw new Error("marker");',
        "library/mtscript/public/first.mts": '[h:setLibProperty("order", getLibProperty("order") + "|first-mts")]',
        "library/mtscript/public/init.mts": '[h:setLibProperty("order", getLibProperty("order") + "|init-mts")]',
    }
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as archive:
        for name, value in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, value + "\n")
    return output.getvalue(), list(sorted(entries))


def run(classes, standalone, java, evidence, scenarios):
    with standalone.open("rb") as stream:
        assert hashlib.file_digest(stream, "sha256").hexdigest() == SUPPORT["MAPTOOL_SHA"]
    body, names = fixture()
    sha = hashlib.sha256(body).hexdigest().upper()
    assert sha == FIXTURE_SHA
    key = hashlib.md5(body, usedforsecurity=False).hexdigest()
    evidence.mkdir(exist_ok=False)
    reviewed = evidence / "reviewed-markers.mtlib"
    reviewed.write_bytes(body)
    (evidence / "identity.json").write_text(
        json.dumps(dict(sha256=sha, assetKey=key, namespace=NAMESPACE, version=VERSION, entries=names),
                   indent=2) + "\n", encoding="utf-8")
    base_classpath = os.pathsep.join(map(str, (classes, standalone)))
    with tempfile.TemporaryDirectory(prefix="headless-activation-support-") as temp:
        support = Path(temp)
        output = support / "classes"
        for directory in (support / "home", support / "tmp", output):
            directory.mkdir()
        SUPPORT["execute"](
            [str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", base_classpath,
             "-d", str(output), str(MODULE / "src/isolatedHost/java/IsolatedNetworkGuard.java"),
             str(MODULE / "src/offlineBootstrap/java/OfflineLibraryActivationProbe.java")],
            stage=support, java=java, timeout=35, log=evidence / "javac")
        support_classes = {path.relative_to(output).as_posix() for path in output.rglob("*.class")}
        assert support_classes and not any((classes / path).exists() for path in support_classes)
        with zipfile.ZipFile(standalone) as archive:
            assert support_classes.isdisjoint(archive.namelist())
        classpath = base_classpath + os.pathsep + str(output)
        (evidence / "runtime-classpath.txt").write_text(classpath + "\n", encoding="utf-8")
        campaigns = set()
        maps = set()
        for scenario in scenarios:
            with tempfile.TemporaryDirectory(prefix=f"headless-activation-{scenario}-") as path:
                stage = Path(path)
                for directory in ("home", "tmp", "data", "logs"):
                    (stage / directory).mkdir()
                trace = stage / "class-init.log"
                try:
                    result = SUPPORT["execute"](
                        SUPPORT["guarded_command"](stage, java, classpath, "OfflineLibraryActivationProbe",
                                                   scenario, str(reviewed), sha, key),
                        stage=stage, java=java, timeout=45, log=evidence / scenario)
                finally:
                    if trace.exists():
                        (evidence / f"{scenario}.class-init.log").write_bytes(trace.read_bytes())
                classes_initialized = set(re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8")))
                forbidden = {"DataStoreManager", "DataStoreUpdateClientsProxy", "ServerCommandClientImpl",
                             "MapToolClient", "MapToolServer", "DirectConnection", "SocketConnection",
                             "ConnectionFactory", "MapToolFrame", "ZoneRenderer",
                             "WindowsPreferences", "FileSystemPreferences"}
                assert not forbidden.intersection(name.rsplit("/", 1)[-1] for name in classes_initialized)
                for native in ("model/library/addon/AddOnLibraryManager", "model/gamedata/MemoryDataStore",
                               "client/script/javascript/JSScriptEngine"):
                    assert f"net/rptools/maptool/{native}" in classes_initialized
                stderr = (evidence / f"{scenario}.stderr.log").read_text(encoding="utf-8")
                assert "GUARD networkChecks=0 protectedWrites=0" in stderr
                match = re.fullmatch(rf"PASS {scenario} campaign=(\w+) map=(\w+) .+\n", result)
                assert match and match[1] not in campaigns and match[2] not in maps, result
                campaigns.add(match[1])
                maps.add(match[2])
                print(result, end="", flush=True)
            assert not stage.exists()
            print(f"PASS {scenario} process exit and disposable stage cleanup", flush=True)
    assert not support.exists() and hashlib.sha256(reviewed.read_bytes()).hexdigest().upper() == FIXTURE_SHA


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("classes", "standalone", "java-home", "evidence-directory"):
        parser.add_argument("--" + flag, type=Path, required=True)
    parser.add_argument("--scenario", choices=("fresh", "existing", "failure"),
                        help="Run one scenario in one disposable JVM")
    args = parser.parse_args()
    scenarios = (args.scenario,) if args.scenario else ("fresh", "existing", "failure")
    run(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(),
        args.evidence_directory.resolve(), scenarios)
