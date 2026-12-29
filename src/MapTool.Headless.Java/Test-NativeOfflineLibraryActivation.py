# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build the reviewed marker archive and run guarded offline activation cases."""
import argparse
from contextlib import contextmanager
import hashlib
import io
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile
import time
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


@contextmanager
def peer(scenario, reviewed, sha, key, java, classpath, evidence):
    with tempfile.TemporaryDirectory(prefix=f"headless-activation-{scenario}-") as directory:
        stage = Path(directory)
        for name in ("home", "tmp", "data", "logs"):
            (stage / name).mkdir()
        out = evidence / f"{scenario}.stdout.log"
        err = evidence / f"{scenario}.stderr.log"
        trace = stage / "class-init.log"
        with out.open("wb") as stdout, err.open("wb") as stderr, subprocess.Popen(
                SUPPORT["guarded_command"](stage, java, classpath, "OfflineLibraryTeardownProbe",
                                           scenario, str(reviewed), sha, key),
                cwd=stage, env=SUPPORT["environment"](stage, java), stdin=subprocess.PIPE,
                stdout=stdout, stderr=stderr, text=True, encoding="utf-8") as process:
            def observe(prefix):
                end = time.monotonic() + 15
                while time.monotonic() < end:
                    lines = out.read_text(encoding="utf-8").splitlines()
                    match = next((line for line in lines if line.startswith(prefix)), None)
                    if match:
                        return match
                    assert process.poll() is None, err.read_text(encoding="utf-8")
                    time.sleep(0.05)
                raise TimeoutError(f"{scenario}: no {prefix}; see {err}")

            def send(command):
                process.stdin.write(command + "\n")
                process.stdin.flush()

            try:
                ready = observe(f"READY {scenario} ")
                yield ready, send, observe
                assert process.wait(timeout=12) == 0, err.read_text(encoding="utf-8")
                assert "GUARD networkChecks=0 protectedWrites=0" in err.read_text(encoding="utf-8")
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait(timeout=5)
                if trace.exists():
                    (evidence / f"{scenario}.class-init.log").write_bytes(trace.read_bytes())
    assert not stage.exists()


def verify_isolated_disposal(reviewed, sha, key, java, classpath, evidence):
    with peer("beta", reviewed, sha, key, java, classpath, evidence) as beta:
        with peer("alpha", reviewed, sha, key, java, classpath, evidence) as alpha:
            assert all(a != b for a, b in zip(alpha[0].split()[2:], beta[0].split()[2:]))
            alpha[1]("check")
            alpha[2]("CHECKED alpha")
            alpha[1]("stop")
            alpha[2]("PASS alpha ")
        beta[1]("check")
        beta[2]("CHECKED beta")
        beta[1]("stop")
        beta[2]("PASS beta ")
    print("PASS overlapping activated JVMs kept separate contexts, data and scoped assets after peer disposal",
          flush=True)


def run(classes, standalone, java, evidence, scenarios, teardown=False):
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
        sources = [MODULE / "src/isolatedHost/java/IsolatedNetworkGuard.java",
                   MODULE / "src/offlineBootstrap/java/OfflineLibraryActivationProbe.java"]
        if teardown:
            sources.append(MODULE / "src/offlineBootstrap/java/OfflineLibraryTeardownProbe.java")
        SUPPORT["execute"](
            [str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", base_classpath,
             "-d", str(output), *map(str, sources)],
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
                main = "OfflineLibraryTeardownProbe" if teardown else "OfflineLibraryActivationProbe"
                try:
                    result = SUPPORT["execute"](
                        SUPPORT["guarded_command"](stage, java, classpath, main, scenario, str(reviewed), sha, key),
                        stage=stage, java=java, timeout=18 if scenario == "timeout" else 45, log=evidence / scenario)
                    assert scenario != "timeout", "Timeout fixture returned before the supervisor deadline"
                except subprocess.TimeoutExpired as failure:
                    if scenario != "timeout":
                        raise
                    result = (failure.stdout or b"").decode("utf-8")
                    assert result.strip() == "TIMEOUT uncertain first-js retained; waiting for owned-process deadline", result
                    print("PASS timeout classified uncertain and supervisor terminated the owned JVM", flush=True)
                finally:
                    if trace.exists():
                        (evidence / f"{scenario}.class-init.log").write_bytes(trace.read_bytes())
                classes_initialized = set(re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8")))
                forbidden = {"DataStoreManager", "DataStoreUpdateClientsProxy", "ServerCommandClientImpl",
                             "MapToolClient", "MapToolServer", "DirectConnection", "SocketConnection",
                             "ConnectionFactory", "MapToolFrame", "ZoneRenderer",
                             "WindowsPreferences", "FileSystemPreferences"}
                assert not forbidden.intersection(name.rsplit("/", 1)[-1] for name in classes_initialized)
                for native in ("model/library/addon/AddOnLibraryManager", "model/gamedata/MemoryDataStore"):
                    assert f"net/rptools/maptool/{native}" in classes_initialized
                if scenario != "before":
                    assert "net/rptools/maptool/client/script/javascript/JSScriptEngine" in classes_initialized
                stderr = (evidence / f"{scenario}.stderr.log").read_text(encoding="utf-8")
                assert "GUARD networkChecks=0 protectedWrites=0" in stderr
                if teardown:
                    if scenario != "timeout":
                        assert result.startswith(f"PASS {scenario} ") and "disposal=DISPOSED" in result, result
                else:
                    match = re.fullmatch(rf"PASS {scenario} campaign=(\w+) map=(\w+) .+\n", result)
                    assert match and match[1] not in campaigns and match[2] not in maps, result
                    campaigns.add(match[1])
                    maps.add(match[2])
                print(result, end="", flush=True)
            assert not stage.exists()
            print(f"PASS {scenario} process exit and disposable stage cleanup", flush=True)
        if teardown:
            verify_isolated_disposal(reviewed, sha, key, java, classpath, evidence)
    assert not support.exists() and hashlib.sha256(reviewed.read_bytes()).hexdigest().upper() == FIXTURE_SHA


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("classes", "standalone", "java-home", "evidence-directory"):
        parser.add_argument("--" + flag, type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--scenario", choices=("fresh", "existing", "failure"),
                      help="Run one activation scenario in one disposable JVM")
    mode.add_argument("--teardown", action="store_true", help="Run the guarded teardown cases")
    args = parser.parse_args()
    if args.teardown:
        scenarios = ("before", "during", "after", "failure", "timeout")
    else:
        scenarios = (args.scenario,) if args.scenario else ("fresh", "existing", "failure")
    run(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(),
        args.evidence_directory.resolve(), scenarios, args.teardown)
