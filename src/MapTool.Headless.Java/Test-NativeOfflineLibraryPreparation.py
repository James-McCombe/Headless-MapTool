# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build a deterministic reviewed test fixture and exercise native preparation in guarded JVMs."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

MAPTOOL_SHA = "23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9"
MACRO = b'[r: "headless-preparation-marker"]\n'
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
    result = subprocess.run(args, cwd=stage, env=environment(stage, java), stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    log.with_suffix(".stdout.log").write_bytes(result.stdout)
    log.with_suffix(".stderr.log").write_bytes(result.stderr)
    if result.returncode:
        print(result.stderr.decode("utf-8", errors="replace"))
    result.check_returncode()
    return result.stdout.decode("utf-8")


def run(classes, standalone, java, evidence):
    with standalone.open("rb") as file:
        assert hashlib.file_digest(file, "sha256").hexdigest() == MAPTOOL_SHA
    evidence.mkdir(exist_ok=False)
    files, identities = fixtures()
    (evidence / "reviewed.mtlib").write_bytes(files["reviewed"])
    (evidence / "identities.json").write_text(json.dumps(identities, indent=2) + "\n", encoding="utf-8")
    module = Path(__file__).resolve().parent
    package = "net.rptools.maptool.headless"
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
                        [str(java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                         "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
                         f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                         f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                         f"-Disolated.root={stage}", "-Disolated.mode=offline",
                         "-Disolated.traceFirstNetworkCheck=true", "-Disolated.traceProtectedWrites=true",
                         f"-Djava.security.manager={package}.IsolatedNetworkGuard",
                         "-Xlog:class+init=info:file=class-init.log", "-cp", cp,
                         f"{package}.OfflineLibraryPreparationProbe", phase, str(inputs)],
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
    args = parser.parse_args()
    run(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(), args.evidence_directory.resolve())


if __name__ == "__main__":
    main()
