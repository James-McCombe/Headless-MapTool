# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build a deterministic reviewed test fixture and exercise native preparation in guarded JVMs."""
import argparse
from contextlib import contextmanager
import hashlib
import io
import json
import os
from pathlib import Path
from queue import Queue
import re
import subprocess
import tempfile
from threading import Thread
import zipfile

MAPTOOL_SHA = "23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9"
MACRO = b'[r: "headless-preparation-marker"]\n'
REVIEWED_SHA = "7daf9302401d02c50db07ea5954570e043ddb7cece0595f103c93dff3981747a"
PACKAGE = "net.rptools.maptool.headless"
MACRO_PATH = "library/mtscript/public/probe.mts"


def archive(*, namespace="org.headless.preparation", uri=False, entries=None):
    metadata = dict(name="Headless preparation fixture", namespace=namespace, version="1.0.0",
                    authors=["Headless test fixture"], description="Stored macro inventory only", allowsUriAccess=uri)
    files = {"library.json": (json.dumps(metadata, sort_keys=True) + "\n").encode(), MACRO_PATH: MACRO}
    files.update(entries or {})
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as z:
        for path, data in sorted(files.items()):
            entry = zipfile.ZipInfo(path, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            z.writestr(entry, data)
    return output.getvalue()


def fixtures():
    reviewed = archive()
    assert reviewed == archive()
    assert reviewed.count(MACRO) == 1
    files = {
        "reviewed": reviewed,
        "conflict": archive(namespace="ORG.HEADLESS.PREPARATION"),
        "malformed": b"not a ZIP",
        "bad-crc": reviewed.replace(MACRO, b"x" + MACRO[1:]),
        "ambiguous": archive(entries={"library/mtscript/public/Probe.mts": MACRO}),
        "traversal": archive(entries={"library/mtscript/public/../probe.mts": MACRO}),
        "callback": archive(entries={"events.json": b'{"events":[{"name":"onInit","mts":"probe"}]}'}),
        "uri-enabled": archive(uri=True),
        "oversized": b"x" * (4 * 1024 * 1024 + 1),
    }
    ids = {name: hashlib.sha256(body).hexdigest().upper() for name, body in files.items()}
    ids["nativeAssetKey"] = hashlib.md5(reviewed, usedforsecurity=False).hexdigest()
    return files, ids


def environment(stage, java):
    win = Path(os.environ["SystemRoot"])
    return dict(SystemRoot=str(win), WINDIR=str(win),
                PATH=os.pathsep.join(map(str, (java / "bin", win / "System32", win))),
                TEMP=str(stage / "tmp"), TMP=str(stage / "tmp"), HOME=str(stage / "home"),
                USERPROFILE=str(stage / "home"), APPDATA=str(stage / "home"), LOCALAPPDATA=str(stage / "home"))


def execute(args, *, stage, java, timeout, log):
    try:
        result = subprocess.run(args, cwd=stage, env=environment(stage, java), stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    except subprocess.TimeoutExpired as failure:
        log.with_suffix(".stdout.log").write_bytes(failure.stdout or b"")
        log.with_suffix(".stderr.log").write_bytes(failure.stderr or b"")
        raise
    log.with_suffix(".stdout.log").write_bytes(result.stdout)
    log.with_suffix(".stderr.log").write_bytes(result.stderr)
    if result.returncode:
        print(result.stderr.decode("utf-8", errors="replace"))
    result.check_returncode()
    return result.stdout.decode("utf-8")


def guarded_command(stage, java, classpath, main, *arguments):
    return [str(java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
            "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
            f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
            f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
            f"-Disolated.root={stage}", "-Disolated.mode=offline", "-Disolated.traceFirstNetworkCheck=true",
            "-Disolated.traceProtectedWrites=true", f"-Djava.security.manager={PACKAGE}.IsolatedNetworkGuard",
            "-Xlog:class+init=info:file=class-init.log", "-cp", classpath, f"{PACKAGE}.{main}", *arguments]


@contextmanager
def prerequisite_session(marker, reviewed, classpath, java, evidence):
    with tempfile.TemporaryDirectory(prefix=f"headless-library-prerequisites-{marker}-") as work:
        stage = Path(work)
        for name in ("home", "tmp", "data", "logs"):
            (stage / name).mkdir()
        command = guarded_command(stage, java, classpath, "OfflineLibraryPrerequisitesProbe", str(reviewed), marker)
        trace = stage / "class-init.log"
        log = evidence / f"{marker}.stderr.log"
        lines = Queue()

        def read_output(stdout):
            with (evidence / f"{marker}.stdout.log").open("w", encoding="utf-8") as report:
                for line in stdout:
                    report.write(line)
                    report.flush()
                    lines.put(line.strip())
            lines.put(None)

        with log.open("wb") as stderr, subprocess.Popen(
                command, cwd=stage, env=environment(stage, java), stdin=subprocess.PIPE,
                stdout=subprocess.PIPE, stderr=stderr, text=True, encoding="utf-8") as process:
            reader = Thread(target=read_output, args=(process.stdout,), daemon=True)
            reader.start()

            def request(action):
                process.stdin.write(action + "\n")
                process.stdin.flush()
                result = lines.get(timeout=35)
                assert result is not None, f"{marker}: no reply for {action}. See {log}"
                return result

            try:
                yield request
                assert process.wait(timeout=10) == 0, f"{marker}: {process.returncode}. See {log}"
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait(timeout=5)
                reader.join(timeout=5)
                if trace.exists():
                    (evidence / f"{marker}.class-init.log").write_bytes(trace.read_bytes())

        initialized = set(re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8")))
        forbidden = {"MapTool", "DataStoreManager", "DataStoreUpdateClientsProxy", "ServerCommandClientImpl",
                     "MapToolClient", "MapToolServer", "DirectConnection", "SocketConnection", "ConnectionFactory",
                     "LibraryManager", "AddOnLibraryManager", "MapToolFrame", "ZoneRenderer", "JSScriptEngine",
                     "WindowsPreferences", "FileSystemPreferences"}
        assert not forbidden.intersection(name.rsplit("/", 1)[-1] for name in initialized)
        for native in ("model/gamedata/MemoryDataStore", "model/library/addon/AddOnLibraryImporter",
                       "model/CampaignFactory"):
            assert f"net/rptools/maptool/{native}" in initialized
        assert "GUARD networkChecks=0 protectedWrites=0" in log.read_text(encoding="utf-8")
    assert not stage.exists()
    print(f"PASS {marker} exit=0 networkChecks=0 protectedWrites=0 stage removed={stage}", flush=True)


def run_prerequisites(classes, standalone, java, evidence, reviewed):
    with standalone.open("rb") as file:
        assert hashlib.file_digest(file, "sha256").hexdigest() == MAPTOOL_SHA
    assert hashlib.sha256(reviewed.read_bytes()).hexdigest() == REVIEWED_SHA
    evidence.mkdir(exist_ok=False)
    module = Path(__file__).resolve().parent
    base_classpath = os.pathsep.join(map(str, (classes, standalone)))
    with tempfile.TemporaryDirectory(prefix="headless-library-support-") as work:
        support = Path(work)
        output = support / "classes"
        for directory in (support / "home", support / "tmp", output):
            directory.mkdir()
        execute([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", base_classpath,
                 "-d", str(output), str(module / "src/isolatedHost/java/IsolatedNetworkGuard.java"),
                 str(module / "src/offlineBootstrap/java/OfflineLibraryPrerequisitesProbe.java"),
                 str(module / "src/offlineBootstrap/java/OfflineProbeDataStore.java")],
                stage=support, java=java, timeout=30, log=evidence / "javac")
        support_classes = {path.relative_to(output).as_posix() for path in output.rglob("*.class")}
        assert support_classes and not any((classes / path).exists() for path in support_classes)
        with zipfile.ZipFile(standalone) as archive:
            assert support_classes.isdisjoint(archive.namelist())
        classpath = base_classpath + os.pathsep + str(output)
        (evidence / "runtime-classpath.txt").write_text(classpath + "\n", encoding="utf-8")

        with prerequisite_session("beta", reviewed, classpath, java, evidence) as beta:
            with prerequisite_session("alpha", reviewed, classpath, java, evidence) as alpha:
                a = alpha("start").split()
                b = beta("start").split()
                assert a[:2] == ["READY", "alpha"] and b[:2] == ["READY", "beta"]
                assert len(a) == len(b) == 6 and a[2] != b[2] and a[3] != b[3]
                assert a[4:] == b[4:] == ["7e082385d9de6358d65128705e39244b", "org.headless.preparation"]
                assert alpha("check") == "CHECKED alpha"
                assert beta("check") == "CHECKED beta"
                assert alpha("stop") == "STOPPED alpha"
            assert beta("check") == "CHECKED beta"
            assert beta("stop") == "STOPPED beta"
    assert not support.exists()
    assert hashlib.sha256(reviewed.read_bytes()).hexdigest() == REVIEWED_SHA
    print("PASS independent campaign and map IDs, local values, prepared assets, and shutdown", flush=True)


def run(classes, standalone, java, evidence):
    with standalone.open("rb") as file:
        assert hashlib.file_digest(file, "sha256").hexdigest() == MAPTOOL_SHA
    evidence.mkdir(exist_ok=False)
    files, identities = fixtures()
    (evidence / "reviewed.mtlib").write_bytes(files["reviewed"])
    (evidence / "identities.json").write_text(json.dumps(identities, indent=2) + "\n", encoding="utf-8")
    module = Path(__file__).resolve().parent
    base_classpath = os.pathsep.join(map(str, (classes, standalone)))
    with tempfile.TemporaryDirectory(prefix="headless-library-support-") as temp:
        support = Path(temp)
        for name in ("home", "tmp", "classes"):
            (support / name).mkdir()
        execute([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", base_classpath,
                 "-d", str(support / "classes"),
                 str(module / "src/isolatedHost/java/IsolatedNetworkGuard.java"),
                 str(module / "src/offlineBootstrap/java/OfflineLibraryPreparationProbe.java")],
                stage=support, java=java, timeout=30, log=evidence / "javac")
        cp = base_classpath + os.pathsep + str(support / "classes")
        for phase in ("reject", "prepare"):
            with tempfile.TemporaryDirectory(prefix=f"headless-library-{phase}-") as work:
                stage = Path(work)
                for name in ("home", "tmp", "data", "logs", "inputs"):
                    (stage / name).mkdir()
                inputs = stage / "inputs"
                for name, content in files.items():
                    (inputs / f"{name}.mtlib").write_bytes(content)
                (inputs / "identities.json").write_text(json.dumps(identities), encoding="utf-8")
                try:
                    output = execute(
                        guarded_command(stage, java, cp, "OfflineLibraryPreparationProbe", phase, str(inputs)),
                        stage=stage, java=java, timeout=30, log=evidence / phase)
                finally:
                    trace = stage / "class-init.log"
                    if trace.exists():
                        (evidence / f"{phase}.class-init.log").write_bytes(trace.read_bytes())
                names = re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8"))
                forbidden = {"LibraryManager", "AddOnLibraryManager", "MapToolServer", "MapToolClient",
                             "ConnectionFactory", "DirectConnection", "SocketConnection", "MapToolFrame",
                             "ZoneRenderer", "JSScriptEngine", "WindowsPreferences", "FileSystemPreferences"}
                assert not forbidden.intersection(name.rsplit("/", 1)[-1] for name in names)
                assert ("net/rptools/maptool/model/library/addon/AddOnLibraryImporter" in names) == (phase == "prepare")
                assert f"PASS {phase}" in output
                assert all((inputs / f"{name}.mtlib").read_bytes() == content for name, content in files.items())
                print(output, end="")
            assert not stage.exists()
            print(f"Owned {phase} stage removed: {stage}")
    assert not support.exists()
    print(f"Owned test support stage removed: {support}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("classes", "standalone", "java-home", "evidence-directory"):
        parser.add_argument("--" + flag, type=Path, required=True)
    parser.add_argument("--prerequisites-fixture", type=Path,
                        help="Run only the two-session prerequisites probe with the accepted reviewed .mtlib")
    args = parser.parse_args()
    paths = (args.classes.resolve(), args.standalone.resolve(),
             args.java_home.resolve(), args.evidence_directory.resolve())
    if args.prerequisites_fixture:
        run_prerequisites(*paths, args.prerequisites_fixture.resolve())
    else:
        run(*paths)


if __name__ == "__main__":
    main()
