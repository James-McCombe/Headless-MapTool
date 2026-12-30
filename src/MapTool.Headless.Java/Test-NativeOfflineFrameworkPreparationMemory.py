# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measure one callback-free PF2e 0.16.1 preparation on Windows with an 8 GiB heap cap."""
import argparse
import ctypes
from ctypes import wintypes
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile
import time

MODULE = Path(__file__).resolve().parent
SUPPORT = runpy.run_path(str(MODULE / "Test-NativeOfflineLibraryPreparation.py"))
BULK = runpy.run_path(str(MODULE / "Test-NativeOfflineBulkDatastore.py"))
ARCHIVE_SHA = "F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86"
PROPERTIES_SHA = "5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8"
ASSET_KEY = "5df93c52ce671e878631834e08521f2e"
REVISION = "bb2cb62037d6d06507343e50d1787f8d744f0192"
HEAP_MAX = 8 * 1024 ** 3
DEADLINE = 65
DUMP_GRACE = 8


class WindowsMemoryStatus(ctypes.Structure):
    _fields_ = [("length", wintypes.DWORD), ("load", wintypes.DWORD)] + [
        (name, ctypes.c_uint64) for name in ("totalPhysical", "availablePhysical", "totalPageFile",
                                            "availablePageFile", "totalVirtual", "availableVirtual",
                                            "availableExtendedVirtual")]


class ProcessMemoryCounters(ctypes.Structure):
    _fields_ = BULK["MemoryCounters"]._fields_ + [("private_usage", ctypes.c_size_t)]


def system_memory():
    check = ctypes.WinDLL("kernel32", use_last_error=True).GlobalMemoryStatusEx
    check.argtypes = (ctypes.POINTER(WindowsMemoryStatus),)
    check.restype = wintypes.BOOL
    record = WindowsMemoryStatus()
    record.length = ctypes.sizeof(record)
    if not check(ctypes.byref(record)):
        raise ctypes.WinError(ctypes.get_last_error())
    return {key: getattr(record, key) for key in ("totalPhysical", "availablePhysical", "totalPageFile",
                                                  "availablePageFile", "load")}


def process_sampler():
    query = ctypes.WinDLL("psapi", use_last_error=True).GetProcessMemoryInfo
    query.argtypes = (wintypes.HANDLE, ctypes.POINTER(ProcessMemoryCounters), wintypes.DWORD)
    query.restype = wintypes.BOOL

    def sample(process):
        record = ProcessMemoryCounters()
        record.cb = ctypes.sizeof(record)
        if not query(int(process._handle), ctypes.byref(record), record.cb):
            return None
        return {"epochNanoseconds": time.time_ns(), "workingSetBytes": record.working_set,
                "peakWorkingSetBytes": record.peak_working_set, "privateCommitBytes": record.private_usage,
                "peakCommitBytes": record.peak_pagefile}

    return sample


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest().upper()


def class_tree(classes):
    files = sorted(classes.rglob("*"), key=lambda path: path.relative_to(classes).as_posix())
    records = [f"{path.relative_to(classes).as_posix()} {digest(path)}" for path in files if path.is_file()]
    return hashlib.sha256("\n".join(records).encode()).hexdigest().upper()


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def run(args):
    production = args.production.resolve(strict=True)
    classes = production / "classes"
    manifest = json.loads((production / "production.json").read_text(encoding="utf-8-sig"))
    assert manifest["schema"] == 1 and production.name == manifest["artifact"]
    assert manifest["classes"] == "classes" and manifest["mapToolVersion"] == "1.18.9"
    assert manifest["upstreamRevision"] == "0016acbddd8958a588caa0c8faaee862420251e9"
    assert not manifest["companions"] and manifest["javac"] == "javac 21.0.13.1"
    assert class_tree(classes) == manifest["classesSha256"]
    jar = args.standalone.resolve(strict=True)
    java = args.java_home.resolve(strict=True)
    project = args.framework.resolve(strict=True)
    archive = project / "PF2e_MT_Framework.mtlib"
    properties = project / "PZ2E_Campaign_Properties.mtprops"
    assert digest(jar) == manifest["mapToolJarSha256"] == SUPPORT["MAPTOOL_SHA"].upper()
    assert digest(archive) == ARCHIVE_SHA and digest(properties) == PROPERTIES_SHA
    with archive.open("rb") as stream:
        assert hashlib.file_digest(stream, "md5").hexdigest() == ASSET_KEY
    revision = subprocess.check_output(["git", "-C", str(project), "rev-parse", "HEAD"], text=True).strip()
    branch = subprocess.check_output(["git", "-C", str(project), "branch", "--show-current"], text=True).strip()
    assert revision == REVISION and branch == "development/test-infrastructure"
    assert not subprocess.check_output(["git", "-C", str(project), "status", "--porcelain"], text=True)
    sample_process = process_sampler()
    before_system = system_memory()
    evidence = args.evidence_directory.resolve()
    evidence.mkdir(parents=True, exist_ok=False)
    statuses = []
    with tempfile.TemporaryDirectory(dir=evidence, prefix="session-") as directory:
        stage = Path(directory)
        for child in ("home", "tmp", "data", "logs", "classes"):
            (stage / child).mkdir()
        env = SUPPORT["environment"](stage, java)
        version = support_version(java, stage, env)
        assert '21.0.13.1' in version, version
        cp = os.pathsep.join((str(classes), str(jar)))
        compile_command = [str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", cp,
                           "-d", str(stage / "classes"),
                           str(MODULE / "src/isolatedHost/java/IsolatedNetworkGuard.java"),
                           str(MODULE / "src/offlineBootstrap/java/OfflineFrameworkPreparationProbe.java")]
        SUPPORT["execute"](compile_command, stage=stage, java=java, timeout=35, log=evidence / "compile")
        support_classes = [f.relative_to(stage / "classes").as_posix() for f in (stage / "classes").rglob("*.class")]
        assert support_classes and all(not (classes / n).exists() for n in support_classes)
        command = SUPPORT["guarded_command"](stage, java, cp + os.pathsep + str(stage / "classes"),
            "OfflineFrameworkPreparationProbe", str(properties), str(archive), "--memory-sizing")
        command[1:1] = ["--add-opens=java.base/java.util=ALL-UNNAMED",
                        "--add-opens=java.desktop/java.awt=ALL-UNNAMED", "-Xmx8g"]
        command = [arg.replace("file=class-init.log", "file=../class-init.log") for arg in command]
        write_json(evidence / "invocation.json", {"command": command, "compileCommand": compile_command,
                   "workingDirectory": str(stage), "deadlineSeconds": DEADLINE, "diagnosticGraceSeconds": DUMP_GRACE,
                   "heapMaximumBytes": HEAP_MAX, "callbackAdmission": False, "javaVersion": version,
                   "frameworkRevision": revision, "frameworkBranch": branch, "archiveSha256": ARCHIVE_SHA,
                   "campaignPropertiesSha256": PROPERTIES_SHA, "nativeAssetKey": ASSET_KEY,
                   "productionTreeSha256": manifest["classesSha256"], "productionManifestSha256": digest(production / "production.json")})
        with (evidence / "stdout.log").open("wb") as stdout, (evidence / "stderr.log").open("wb") as stderr, \
                (evidence / "windows-memory.jsonl").open("w", encoding="utf-8", buffering=1) as measurements:
            child = subprocess.Popen(command, cwd=stage, env=env, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr)
            started = time.monotonic()
            timed_out = False
            forced = False
            try:
                while child.poll() is None:
                    sample = sample_process(child)
                    if sample is not None:
                        statuses.append(sample)
                        measurements.write(json.dumps(sample, separators=(",", ":")) + "\n")
                    if time.monotonic() - started >= DEADLINE:
                        timed_out = True
                        capture_timeout(child, java, stage, env, evidence)
                        break
                    time.sleep(0.05)
                exited = time.monotonic() - started
            finally:
                if child.poll() is None:
                    forced = True
                    child.kill()
                child.wait(timeout=5)
            status = {"exitCode": child.returncode, "ownedJvmExited": True, "timedOut": timed_out,
                      "forcedTermination": forced, "elapsedSeconds": round(exited, 3), "ownedPid": child.pid,
                      "callbackAdmission": False, "stagedArchivesRemaining": len(list((stage / "data").glob("offline-library-*")))}
    status["disposableStageRemoved"] = not stage.exists()
    status["windowsSampleCount"] = len(statuses)
    if statuses:
        status.update(peakWorkingSetBytes=max(row["peakWorkingSetBytes"] for row in statuses),
                      lastObservedWorkingSetBytes=statuses[-1]["workingSetBytes"],
                      peakObservedPrivateCommitBytes=max(row["privateCommitBytes"] for row in statuses),
                      lastObservedPrivateCommitBytes=statuses[-1]["privateCommitBytes"])
    status["systemMemoryBefore"] = before_system
    status["systemMemoryAfter"] = system_memory()
    write_json(evidence / "process.json", status)
    assert class_tree(classes) == manifest["classesSha256"]
    assert (digest(archive), digest(properties)) == (ARCHIVE_SHA, PROPERTIES_SHA)
    assert not subprocess.check_output(["git", "-C", str(project), "status", "--porcelain"], text=True)
    return summarize(evidence, status)


def support_version(java, stage, env):
    version = subprocess.run([str(java / "bin/java.exe"), "-version"], cwd=stage, env=env,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=True, timeout=10)
    return version.stdout.decode("utf-8").strip()


def capture_timeout(process, java, stage, env, evidence):
    try:
        with (evidence / "timeout-thread-print.log").open("wb") as dump:
            subprocess.run([str(java / "bin/jcmd.exe"), str(process.pid), "Thread.print", "-l"],
                           cwd=stage, env=env, stdout=dump, stderr=subprocess.STDOUT, check=True, timeout=DUMP_GRACE)
    except (OSError, subprocess.SubprocessError) as failure:
        (evidence / "timeout-diagnostic-failure.txt").write_text(str(failure), encoding="utf-8")


def summarize(evidence, status):
    columns = ("timestamp", "elapsedNanoseconds", "stage", "kind", "activity", "heapUsedBytes",
               "heapCommittedBytes", "heapMaximumBytes", "nonHeapUsedBytes", "nonHeapCommittedBytes",
               "directBufferBytes", "mappedBufferBytes", "gcCount", "gcMillis")
    rows = []
    resources = []
    imported = None
    result = None
    for line in (evidence / "stdout.log").read_text(encoding="utf-8", errors="replace").splitlines():
        if line.startswith("MEMORY "):
            values = line[7:].split("\t")
            assert len(values) == len(columns)
            rows.append(dict(zip(columns, (int(x) if i == 1 or i >= 5 else x for i, x in enumerate(values)))))
        elif line.startswith("RESOURCE "):
            path, size, sha, root, lookup, verified = line[9:].split("\t")
            resources.append({"path": path, "bytes": int(size), "sha256": sha, "jsonRoot": root,
                              "cachedNativeLookupNanoseconds": int(lookup), "nativeVerificationNanoseconds": int(verified)})
        elif line.startswith("IMPORT_NANOS "):
            imported = int(line.split()[1])
        elif line.startswith('{"'):
            result = json.loads(line)
    stderr = (evidence / "stderr.log").read_text(encoding="utf-8", errors="replace")
    trace = (evidence / "class-init.log").read_text(encoding="utf-8", errors="replace")
    initialized = re.findall(r"Initializing '([^']+)'", trace)
    forbidden = {"MapToolClient", "MapToolServer", "ZoneRenderer", "MapToolFrame", "WebView", "WebEngine",
                 "WebPage", "JSScriptEngine", "HTMLWebViewManager", "DataStoreUpdateClientsProxy"}
    forbidden_seen = sorted(c for c in initialized if c.rsplit("/", 1)[-1] in forbidden)
    guard_zero = "GUARD networkChecks=0 protectedWrites=0" in stderr
    summary = {"windows": status, "jvmPhaseSamples": {row["stage"]: row for row in rows if row["kind"] == "phase"},
               "jvmSampleCount": len(rows), "importNanoseconds": imported, "resources": resources,
               "nativePostconditions": result, "guardCountersZero": guard_zero, "forbiddenClassesInitialized": forbidden_seen}
    for name in ("heapUsedBytes", "heapCommittedBytes", "nonHeapUsedBytes", "nonHeapCommittedBytes",
                 "directBufferBytes", "mappedBufferBytes"):
        summary["peakObserved" + name[0].upper() + name[1:]] = max((row[name] for row in rows), default=None)
    summary["peakObservedGsonHeapBytes"] = max((row["heapUsedBytes"] for row in rows if row["activity"] == "gson"), default=None)
    write_json(evidence / "memory-summary.json", summary)
    if status["exitCode"] or status["timedOut"]:
        return 1
    assert rows and any(row["heapMaximumBytes"] == HEAP_MAX for row in rows)
    assert len(resources) == 19 and sum(row["bytes"] for row in resources) == 55_660_059
    assert {row["path"] for row in resources if row["jsonRoot"] == "array"} == {
        "public/data/pz2e_enabledSources.json", "public/data/pz2e_publications.json"}
    assert imported and result["library"]["publicMacros"] == 57 and result["mapName"] == "Grasslands"
    assert not result["library"]["registered"] and not result["library"]["initialized"] and not result["tokens"]
    assert guard_zero and not forbidden_seen and status["disposableStageRemoved"]
    assert status["stagedArchivesRemaining"] == 0 and status["windowsSampleCount"] > 0
    print(json.dumps({"exitCode": status["exitCode"], "elapsedSeconds": status["elapsedSeconds"],
                      "importNanoseconds": imported, "resourcesVerified": len(resources),
                      "peakObservedHeapBytes": summary["peakObservedHeapUsedBytes"],
                      "peakWorkingSetBytes": status["peakWorkingSetBytes"],
                      "evidence": str(evidence)}, indent=2))
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("production", "standalone", "java-home", "framework", "evidence-directory"):
        parser.add_argument("--" + name, type=Path, required=True)
    raise SystemExit(run(parser.parse_args()))
