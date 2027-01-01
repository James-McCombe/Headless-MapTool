# SPDX-License-Identifier: AGPL-3.0-or-later
"""Open a Headless MapTool development session in the current Windows terminal."""

import argparse
import hashlib
import json
import os
from pathlib import Path
from queue import Empty, Queue
import secrets
import subprocess
import sys
from threading import Thread
import time
import uuid


HEADLESS = Path(__file__).resolve().parents[1]
MODULE = HEADLESS / "src/MapTool.Headless.Java"
INSTALLED = Path(__file__).resolve().parent / "package.json"
PACKAGE_MODE = INSTALLED.is_file()
PRESETS = {
    "blank-campaign": ["--startup", "blank-campaign"],
    "services-only": [],
    "campaign-archive": ["--startup", "campaign-archive"],
    "reviewed-campaign-archive": ["--startup", "reviewed-campaign-archive"],
}


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenario", choices=PRESETS, default="blank-campaign",
                        help="start a blank campaign, application services, an existing archive, or a reviewed offline fixture")
    parser.add_argument("--campaign", type=Path, help="existing campaign archive for either archive scenario")
    parser.add_argument("--offline", action="store_true",
                        help="use the offline test network guard for this session")
    parser.add_argument("--java-home", type=Path, default=os.getenv("JAVA_HOME"),
                        help="Java 21 JDK directory (default: JAVA_HOME)")
    parser.add_argument("--engine-jar", type=Path, required=not PACKAGE_MODE,
                        help="pinned standalone MapTool 1.18.9 JAR (resolved from the installed package by default)")
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--verbose", action="store_true",
                        help="show detailed console diagnostics from startup (also available with verbose on/off)")
    output.add_argument("--normal-output", action="store_true",
                        help="force concise console output when piping or capturing terminal output")
    parser.add_argument("--mcp-root", type=Path, default=HEADLESS.with_name("Maptool MCP"),
                        help="checkout with .NET 10 Release RuntimeOwner and Console builds (default: sibling Maptool MCP)")
    parser.add_argument("--production-jar", type=Path, default=HEADLESS / "build/libs/headless-production.jar",
                        help="trusted Gradle production JAR (default: build/libs/headless-production.jar)")
    parser.add_argument("--compatibility-report", type=Path, default=HEADLESS / "build/reports/compatibility.json",
                        help="matching trusted Gradle report (default: build/reports/compatibility.json)")
    parser.add_argument("--compatibility-classes", type=Path, default=HEADLESS / "build/classes/java/compatibility",
                        help="matching Gradle guard build (default: build/classes/java/compatibility)")
    args = parser.parse_args()
    if args.java_home is None:
        parser.error("set JAVA_HOME or provide --java-home")
    if (args.scenario in ("campaign-archive", "reviewed-campaign-archive")) != (args.campaign is not None):
        parser.error("--campaign is required for campaign-archive or reviewed-campaign-archive and only valid for those scenarios")
    if args.scenario == "reviewed-campaign-archive" and not args.offline:
        parser.error("reviewed-campaign-archive requires --offline")
    if PACKAGE_MODE and any(("--" + name) in sys.argv for name in
                            ("mcp-root", "production-jar", "compatibility-report", "compatibility-classes")):
        parser.error("installed runtime artifact paths are fixed by its package manifest")
    return args


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest().upper()


def verify_inputs(args):
    if PACKAGE_MODE:
        return verify_installed_inputs(args)
    java_home = args.java_home.resolve()
    java = java_home / "bin/java.exe"
    production = args.production_jar.resolve()
    engine = args.engine_jar.resolve()
    support = args.compatibility_classes.resolve()
    owner, console = (args.mcp_root.resolve() / f"src/MapTool.{name}/bin/Release/net10.0/MapTool.{name}.exe"
                      for name in ("RuntimeOwner", "Console"))
    guard_classes = [support / f"net/rptools/maptool/headless/{name}.class"
                     for name in ("IsolatedNetworkGuard", "IsolatedPreferencesFactory")]
    for path in (java, production, engine, owner, console, *guard_classes):
        if not path.is_file():
            raise ValueError(f"Required launch input is missing: {path}")
    release = (java_home / "release").read_text(encoding="utf-8").splitlines()
    if not any(line.startswith(('JAVA_VERSION="21.', 'JAVA_VERSION="21"')) for line in release):
        raise ValueError("Select the Java 21 JDK required by the session guard.")

    profile = read_json(HEADLESS / "gradle/maptool/1.18.9.json")
    lock = read_json(MODULE / f"distribution/locks/{profile['lockId']}.json")
    report = read_json(args.compatibility_report.resolve())
    production_hash = sha256(production)
    engine_hash = sha256(engine)
    if engine_hash != lock["standalone"]["sha256"]:
        raise ValueError("Engine JAR does not match the pinned MapTool 1.18.9 standalone SHA-256.")
    if (report["runtime"]["sha256"] != production_hash or report["lockId"] != profile["lockId"]
            or report["standalone"]["sha256"] != engine_hash or report["companions"]
            or report["overlaySha256"] != profile["overlaySha256"]
            or report["patchSha256"] != sha256(MODULE / "native-stage-one.patch")
            or report["walkerSha256"] != sha256(MODULE / "src/isolatedPathfinding/walker.patch")
            or report["buildSha256"] != sha256(HEADLESS / "build.gradle")
            or report["inputsSha256"] != sha256(HEADLESS / "gradle/MapToolInputs.ps1")):
        raise ValueError("Production JAR or Gradle report does not match the selected Headless inputs.")
    if any(os.pathsep in str(path) for path in (production, engine, support)):
        raise ValueError("A classpath entry contains the Windows classpath separator.")
    identity = {"productionSha256": production_hash, "engineSha256": engine_hash,
                "compatibilityClasses": str(support),
                "guardSha256": {path.name: sha256(path) for path in guard_classes}}
    return java, owner, console, os.pathsep.join(map(str, (production, engine, support))), identity


def verify_installed_inputs(args):
    package = INSTALLED.parent
    metadata = read_json(INSTALLED)
    if metadata.get("headlessVersion") != "0.1.0-dev.5" or metadata.get("status") != "development UAT candidate":
        raise ValueError("Installed package metadata is not the admitted development UAT candidate.")
    installed_root = package.parents[2]
    engine = installed_root / "maptool/1.18.9/assets" / metadata["maptool"]["sha256"] / "MapTool-1.18.9.jar"
    if args.engine_jar is not None and args.engine_jar.resolve() != engine.resolve():
        raise ValueError("Installed package requires its pinned shared MapTool engine asset.")
    java_home = args.java_home.resolve()
    java = java_home / "bin/java.exe"
    release = (java_home / "release").read_text(encoding="utf-8").splitlines()
    if not java.is_file() or not any(line.startswith(('JAVA_VERSION="21.', 'JAVA_VERSION="21"')) for line in release):
        raise ValueError("Select the Java 21 JDK required by the session guard.")
    for name, expected in metadata["files"].items():
        path = package / name
        if path.is_symlink() or not path.is_file() or sha256(path) != expected:
            raise ValueError(f"Installed package file failed integrity verification: {name}")
    if not engine.is_file() or sha256(engine) != metadata["maptool"]["sha256"]:
        raise ValueError("Shared MapTool engine asset failed integrity verification.")
    production = package / "headless-production.jar"
    support = package / "compatibility"
    owner = package / "runtime-owner/MapTool.RuntimeOwner.exe"
    console = package / "console/MapTool.Console.exe"
    identity = {"version": metadata["headlessVersion"], "package": str(package),
                "productionSha256": metadata["headlessJar"]["sha256"],
                "engineSha256": metadata["maptool"]["sha256"],
                "consoleSha256": metadata["files"]["console/MapTool.Console.dll"],
                "runtimeOwnerSha256": metadata["files"]["runtime-owner/MapTool.RuntimeOwner.dll"]}
    return java, owner, console, os.pathsep.join(map(str, (production, engine, support))), identity


def isolated_environment(run, java):
    windows = Path(os.environ["SystemRoot"])
    return {
        "SystemRoot": str(windows), "WINDIR": str(windows),
        "PATH": os.pathsep.join(map(str, (java.parent, windows / "System32", windows))),
        "MAPTOOL_REPO": str(run),
        **{key: str(run / directory) for key, directory in {
            "APPDATA": "home", "LOCALAPPDATA": "home", "USERPROFILE": "home",
            "TEMP": "tmp", "TMP": "tmp",
        }.items()},
    }


def session(scenario, campaign, java, owner_exe, console_exe, classpath, identity, verbose=False,
            normal_output=False, offline=False):
    session_id = uuid.uuid4().hex
    run = (INSTALLED.parent.parents[2] / "sessions" / identity["version"] if PACKAGE_MODE
           else HEADLESS / "artifacts/interactive-uat") / session_id
    run.mkdir(parents=True)
    for name in ("data", "home", "logs", "tmp"):
        (run / name).mkdir()
    network_mode = "offline" if offline else "application"
    (run / "inputs.json").write_text(
        json.dumps({"scenario": scenario, "networkMode": network_mode, **identity}, indent=2),
        encoding="utf-8")
    print(f"Starting {scenario}. Session logs: {run}", flush=True)

    env = isolated_environment(run, java)
    pipe = "maptool-uat-" + session_id
    # The native XStream campaign model contains Java2D fog geometry.
    # A blank session can open an archive interactively after startup.
    archive_opens = [
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.geom=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.geom=ALL-UNNAMED",
    ]
    command = [
        str(owner_exe), pipe, "--concurrent", "--", str(java),
        "-Djava.awt.headless=true", "-Dmaptool.stageOne=true", "-Duser.language=en",
        "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        *archive_opens,
        f"-Duser.home={run / 'home'}", f"-Djava.io.tmpdir={run / 'tmp'}",
        f"-DMAPTOOL_DATADIR={run / 'data'}", f"-DMAPTOOL_LOGDIR={run / 'logs'}",
        f"-Disolated.root={run}", f"-Disolated.mode={network_mode}",
        "-Djava.util.prefs.PreferencesFactory=net.rptools.maptool.headless.IsolatedPreferencesFactory",
        "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
        "-cp", classpath, "net.rptools.maptool.headless.NativeAdapter", "--mode", "application",
        *PRESETS[scenario],
    ]
    if campaign is not None:
        command.extend(("--campaign", str(campaign)))
    with (run / "owner.stderr.log").open("wb") as log:
        owner = subprocess.Popen(command, cwd=run, env=env, creationflags=subprocess.CREATE_NO_WINDOW,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
                                 text=True, encoding="utf-8")
        return attach(owner, console_exe, pipe, run, env, verbose, normal_output)


def attach(owner, console_exe, pipe, run, env, verbose=False, normal_output=False):
    messages = Queue()
    controller = None
    ready = False
    console_reports_readiness = normal_output or (not verbose and sys.stdout.isatty())
    result = 0

    def read_owner():
        try:
            for line in owner.stdout:
                frame = json.loads(line)
                messages.put((frame.get("event"), frame.get("failureCode")))
        except (OSError, ValueError):
            messages.put(("owner_output_failed", None))
        finally:
            messages.put(("owner_closed", None))

    def send_owner(line):
        owner.stdin.write(line + "\n")
        owner.stdin.flush()

    def wait_for_console():
        messages.put(("console_exited", controller.wait()))

    reader = Thread(target=read_owner, daemon=True)
    try:
        reader.start()
        grant = secrets.token_hex(32)
        try:
            send_owner("grant-operate " + grant)
            deadline = time.monotonic() + 35
            while True:
                event, code = messages.get(timeout=max(0, deadline - time.monotonic()))
                if event == "operate_grant_ready":
                    break
                if event == "owner_ready":
                    ready = True
                elif event == "owner_startup_failed":
                    raise RuntimeError(f"Native application startup failed ({code}).")
                elif event in ("operate_grant_rejected", "owner_closed", "owner_output_failed"):
                    raise RuntimeError(f"Could not provision console attachment ({event}).")

            print("Type detach to close this UAT session.", flush=True)
            controller = subprocess.Popen([str(console_exe), "-console", pipe, "--runtime-events",
                                           *(["--verbose"] if verbose else ["--normal-output"] if normal_output else [])],
                                          cwd=run, env=env | {"MAPTOOL_CONTROLLER_OPERATE_GRANT": grant})
        finally:
            del grant
        if ready and not console_reports_readiness:
            print("ApplicationReady (Java).", flush=True)
        Thread(target=wait_for_console, daemon=True).start()
        while True:
            event, code = messages.get()
            if event == "owner_ready":
                ready = True
                if not console_reports_readiness:
                    print("ApplicationReady (Java).", flush=True)
            elif event == "owner_startup_failed":
                raise RuntimeError(f"Native application startup failed ({code}).")
            elif event == "console_exited":
                if code != 0:
                    raise RuntimeError(f"Interactive console exited with code {code}.")
                break
            elif event in ("owner_closed", "owner_output_failed"):
                raise RuntimeError(f"RuntimeOwner stopped reporting status ({event}).")
    except KeyboardInterrupt:
        print("Requesting RuntimeOwner shutdown.", flush=True)
    except (Empty, OSError, RuntimeError) as error:
        result = 1
        print(f"UAT failed: {error or 'Timed out waiting for the operate grant.'}", file=sys.stderr)
    finally:
        try:
            if owner.poll() is None:
                try:
                    send_owner("shutdown")
                except OSError:
                    # An owner exit can race the shutdown request. Its exit status still governs.
                    pass
            owner.wait(timeout=25)
        except subprocess.TimeoutExpired:
            result = 1
            print(f"RuntimeOwner PID {owner.pid} did not exit. Java shutdown is unconfirmed.",
                  file=sys.stderr)
        finally:
            try:
                owner.stdin.close()
            except OSError:
                # Closing can flush a buffered write after the owner has exited.
                pass
            if controller is not None and controller.poll() is None:
                # Only the console launched by this session can be stopped here.
                # Its input may still be blocked after cancellation or owner failure.
                controller.terminate()
                controller.wait(timeout=5)
            if owner.returncode is not None:
                reader.join(timeout=2)
                owner.stdout.close()

        if owner.returncode is None:
            result = 1
        elif owner.returncode != 0:
            result = 1
            print(f"RuntimeOwner exited with status {owner.returncode}. See the lifecycle logs.", file=sys.stderr)
        else:
            print("RuntimeOwner confirmed shutdown and Java exit.", flush=True)
        print(f"Session logs: {run}", flush=True)
    return result


def main():
    args = arguments()
    if os.name != "nt":
        print("The interactive UAT launcher requires Windows.", file=sys.stderr)
        return 2
    try:
        campaign = args.campaign.resolve(strict=True) if args.campaign is not None else None
        if campaign is not None and not campaign.is_file():
            raise ValueError("--campaign must name an existing campaign file.")
        inputs = verify_inputs(args)
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"UAT preflight failed: {error}", file=sys.stderr)
        return 2
    try:
        return session(args.scenario, campaign, *inputs, verbose=args.verbose,
                       normal_output=args.normal_output, offline=args.offline)
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"UAT failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
