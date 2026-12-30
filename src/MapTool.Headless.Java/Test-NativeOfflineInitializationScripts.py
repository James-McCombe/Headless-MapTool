# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify native scoped initialization in one guarded JVM per inert case."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import time
import zipfile

MODULE = Path(__file__).resolve().parent
SUPPORT = runpy.run_path(str(MODULE / "Test-NativeOfflineLibraryPreparation.py"))
NS = "org.headless.scoped"
CASES = {
    "positive": "",
    "no-grant": "",
    "external": '[h: js.evalURI("org.headless.scoped", "file:///unapproved.js")]',
    "static-scope": '[h: data.getStaticData("org.headless.scoped", "public/first.js")]',
    "registration": '[h: defineFunction("org.headless.scoped.denied", "init@lib:org.headless.scoped")]',
    "marker-write": '[h: setLibProperty("order", "out-of-scope")]',
}
PREFIX = '[h: js.createNS("org.headless.scoped")]'
ASSERTIONS = """[h: assert(trim(data.getStaticData("org.headless.scoped", "public/init.js")) == "21 * 2;", "Static resource differs")]
[h: assert(js.evalURI("org.headless.scoped", "lib://org.headless.scoped/init.js") == 42, "JavaScript resource differs")]
[h: defineFunction("org.headless.scoped.value", "init@lib:org.headless.scoped")]
[h: assert(isFunctionDefined("org.headless.scoped.value") == 1, "Native function missing")]
[h: assert(org.headless.scoped.value() == 7, "MTScript result differs")]
[h: assert(js.org.headless.scoped.value() == 11, "Registered JavaScript result differs")]
[h: defineFunction("org.headless.scoped.verified", "init@lib:org.headless.scoped")]"""


def fixture(case):
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": (json.dumps(dict(name="Headless script qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n").encode(),
        "events.json": (json.dumps(events, separators=(",", ":")) + "\n").encode(),
        "library/public/first.js": b'MTScript.registerMacro("org.headless.scoped.value", () => 11);\n',
        "library/public/init.js": b"21 * 2;\n",
        "library/mtscript/public/first.mts": (PREFIX + "\n" + (CASES[case] or ASSERTIONS) + "\n").encode(),
        "library/mtscript/public/init.mts": b"[r: 7]\n",
    }
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as archive:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
    return output.getvalue()


def write_json(path, result):
    path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


def validate_case(case, body, java, classpath, evidence, probe, namespace, jvm_options, monitor):
    run = evidence / case
    run.mkdir()
    archive = run / "reviewed.mtlib"
    archive.write_bytes(body)
    sha = hashlib.sha256(body).hexdigest().upper()
    key = hashlib.md5(body, usedforsecurity=False).hexdigest()
    with zipfile.ZipFile(archive) as packaged:
        entries = {name: hashlib.sha256(packaged.read(name)).hexdigest().upper() for name in packaged.namelist()}
    stage = Path(tempfile.mkdtemp(prefix="session-", dir=run))
    assert stage.parent.resolve() == run.resolve() and stage.name.startswith("session-")
    status = {"scenario": case, "deadlineSeconds": 35, "diagnosticGraceSeconds": 8,
              "timedOut": False, "forcedTermination": False}
    process = None
    try:
        for name in ("home", "tmp", "data", "logs"):
            (stage / name).mkdir()
        command = SUPPORT["guarded_command"](stage, java, classpath, probe,
                                              case, str(archive), sha, key)
        command[1:1] = [*jvm_options, "--add-opens=java.base/java.util=ALL-UNNAMED",
                        "--add-opens=java.desktop/java.awt=ALL-UNNAMED"]
        command[command.index("-Xlog:class+init=info:file=class-init.log")] = \
            "-Xlog:class+init=info:file=../class-init.log"
        environment = SUPPORT["environment"](stage, java)
        write_json(run / "invocation.json", dict(command=command, workingDirectory=str(stage),
                    fixture=dict(namespace=namespace, version="1.0.0", sha256=sha, assetKey=key, entries=entries)))
        start = time.monotonic()
        with (run / "stdout.log").open("wb", buffering=0) as out, (run / "stderr.log").open("wb", buffering=0) as err:
            process = subprocess.Popen(command, cwd=stage, env=environment, stdin=subprocess.DEVNULL,
                                       stdout=out, stderr=err)
            status["ownedPid"] = process.pid
            collect = monitor(process) if monitor else None
            try:
                process.wait(timeout=35)
            except subprocess.TimeoutExpired:
                status["timedOut"] = True
                with (run / "thread-dump.log").open("wb", buffering=0) as dump:
                    try:
                        if process.poll() is None:
                            result = subprocess.run([str(java / "bin/jcmd.exe"), str(process.pid), "Thread.print", "-l"],
                                                    cwd=stage, env=environment, stdout=dump, stderr=subprocess.STDOUT,
                                                    timeout=8)
                            status["threadDumpExitCode"] = result.returncode
                    except (OSError, subprocess.TimeoutExpired) as failure:
                        status["threadDumpFailure"] = str(failure)
            finally:
                if process.poll() is None:
                    process.kill()
                    status["forcedTermination"] = True
                    process.wait(timeout=5)
                status.update(exitCode=process.returncode, elapsedSeconds=round(time.monotonic() - start, 2))
                if collect:
                    status.update(collect())
    finally:
        if process is None or process.poll() is not None:
            shutil.rmtree(stage)
        status["disposableStageRemoved"] = not stage.exists()
        status["ownedJvmExited"] = process is not None and process.poll() is not None
        write_json(run / "process.json", status)

    out = (run / "stdout.log").read_text(encoding="utf-8")
    err = (run / "stderr.log").read_text(encoding="utf-8")
    assert not status["timedOut"] and status["exitCode"] == 0, f"{case}: see {run / 'stderr.log'}"
    assert status["disposableStageRemoved"] and status["ownedJvmExited"]
    assert f"PASS {case} " in out and "GUARD networkChecks=0 protectedWrites=0" in err
    if case == "no-grant":
        lines = err.splitlines()
        start = lines.index("Offline activation failure phase=onFirstInit JavaScript")
        expected = (
            "org.graalvm.polyglot.PolyglotException",
            "  at net.rptools.maptool.headless.ScopedInitializationScripts.current(",
            "  at net.rptools.maptool.headless.ScopedInitializationScripts.ownJSFunction(",
            "  at net.rptools.maptool.client.script.javascript.JSMacro.registerMacro(",
        )
        assert lines[start + 1] == expected[0] and all(
            lines[start + offset].startswith(frame) for offset, frame in enumerate(expected[1:], 2)
        ), "Missing-grant rejection did not originate at the native JavaScript registration gate"
    trace = (run / "class-init.log").read_text(encoding="utf-8")
    for forbidden in ("MapToolClient", "MapToolServer", "MapToolFrame", "ZoneRenderer", "ServerCommandClientImpl",
                      "DataStoreUpdateClientsProxy"):
        assert not any("Initializing " in line and f"/{forbidden}'" in line for line in trace.splitlines()), forbidden
    print(f"PASS {case} SHA-256={sha} assetKey={key}", flush=True)


def main(cases=CASES, build_fixture=fixture, probe="OfflineInitializationScriptsProbe", description=__doc__,
         *, namespace=NS, inspect=None, jvm_options=(), monitor=None):
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument("classes", type=Path)
    parser.add_argument("standalone", type=Path)
    parser.add_argument("java_home", type=Path)
    parser.add_argument("evidence_directory", type=Path)
    parser.add_argument("--case", choices=cases, action="append", required=True)
    args = parser.parse_args()
    assert len(set(args.case)) == len(args.case), "Duplicate cases are not allowed"
    classes = args.classes.resolve(strict=True)
    standalone = args.standalone.resolve(strict=True)
    java = args.java_home.resolve(strict=True)
    evidence = args.evidence_directory.resolve()
    with standalone.open("rb") as stream:
        assert hashlib.file_digest(stream, "sha256").hexdigest() == SUPPORT["MAPTOOL_SHA"]
    evidence.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="headless-scoped-initialization-support-") as directory:
        stage = Path(directory)
        output = stage / "classes"
        for path in (output, stage / "home", stage / "tmp"):
            path.mkdir()
        base_cp = os.pathsep.join(map(str, (classes, standalone)))
        sources = [MODULE / "src/isolatedHost/java/IsolatedNetworkGuard.java",
                   MODULE / f"src/offlineBootstrap/java/{probe}.java"]
        SUPPORT["execute"]([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", base_cp,
                            "-d", str(output), *map(str, sources)],
                           stage=stage, java=java, timeout=35, log=evidence / "probe-build")
        support_classes = {path.relative_to(output).as_posix() for path in output.rglob("*.class")}
        assert support_classes and not any((classes / name).exists() for name in support_classes)
        with zipfile.ZipFile(standalone) as upstream:
            assert support_classes.isdisjoint(upstream.namelist())
        cp = base_cp + os.pathsep + str(output)
        for case in args.case:
            validate_case(case, build_fixture(case), java, cp, evidence, probe, namespace, jvm_options, monitor)
            if inspect is not None:
                inspect(case, evidence / case)


if __name__ == "__main__":
    main()
