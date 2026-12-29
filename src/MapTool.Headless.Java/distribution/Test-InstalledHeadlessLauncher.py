# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise the installed launcher with a disposable Windows process double."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

PACKAGE = "E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072"
DEV2 = "967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385"
DEV3 = "79E9B926752BF5FCB0F2CE5F18B13676DE93E700B7579705AD1BFF76029EBE44"
LOCK = "1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F"
ASSET = "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9"
RELEASE = Path("headless") / "0.1.0-dev.1" / PACKAGE
DEVELOPMENT_RELEASE = Path("headless") / "0.1.0-dev.2" / DEV2
ACTIVATION_RELEASE = Path("headless") / "0.1.0-dev.3" / DEV3
MAPTOOL = Path("maptool") / "1.18.9"
STANDALONE = MAPTOOL / "assets" / ASSET / "MapTool-1.18.9.jar"
LIBRARY_SHA = "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40"
SYNTHETIC_APPROVAL = "aB" * 32
PS = str(Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe")
DOUBLE = r'''
using System;
using System.Diagnostics;
using System.IO;
using System.Text;

public static class JavaDouble {
    private static int Main(string[] args) {
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        string exe = Process.GetCurrentProcess().MainModule.FileName;
        bool probe = args.Length == 2 && args[0] == "-XshowSettings:properties" && args[1] == "-version";
        string[] blocked = {"CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
            "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "MAPTOOL_MUTATION_CONTROL",
            "HEADLESS_DOUBLE_APPROVAL", "UNRELATED_SENTINEL"};
        foreach (string key in blocked)
            if (Environment.GetEnvironmentVariable(key) != null) return 32;
        string approval = Environment.GetEnvironmentVariable("MAPTOOL_OFFLINE_ACTIVATION_APPROVAL");
        if (approval != null && Array.Exists(args, arg => arg.Contains(approval))) return 42;
        if (probe) {
            if (approval != null) return 43;
            if (Environment.GetEnvironmentVariable("MAPTOOL_GM_PASSWORD") != null ||
                Environment.GetEnvironmentVariable("MAPTOOL_HOST") != null) return 33;
            Console.Error.WriteLine("    java.specification.version = " + (exe.Contains("wrong") ? "17" : "21"));
            Console.Error.WriteLine("    java.runtime.version = 21.0.7+6");
            Console.Error.WriteLine("    java.vendor = " + (exe.Contains("temurin") ? "Eclipse Adoptium" : "Other Java"));
            Console.Error.WriteLine("    os.arch = amd64");
            return 0;
        }
        string cwd = Directory.GetCurrentDirectory();
        foreach (string flag in new[] {"-Duser.home=", "-Djava.io.tmpdir=", "-DMAPTOOL_DATADIR=", "-DMAPTOOL_LOGDIR="}) {
            string match = Array.Find(args, arg => arg.StartsWith(flag, StringComparison.Ordinal));
            if (match == null || !match.Substring(flag.Length).StartsWith(cwd + "\\") ||
                !Directory.Exists(match.Substring(flag.Length))) return 34;
        }
        foreach (string key in new[] {"HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP"})
            if (!Environment.GetEnvironmentVariable(key).StartsWith(cwd + "\\")) return 35;
        int cp = Array.IndexOf(args, "-cp");
        if (cp < 0 || args.Length < cp + 3 ||
            args[cp + 2] != "net.rptools.maptool.headless.NativeAdapter") return 39;
        bool offline = args.Length >= cp + 5 && args[cp + 3] == "--mode" && args[cp + 4] == "offline";
        bool library = offline && args.Length > cp + 5;
        bool activation = library && args.Length == cp + 15;
        if (library) {
            if ((!activation && args.Length != cp + 13) || args[cp + 5] != "--library-input" ||
                Path.GetFileName(args[cp + 6]) != "reviewed archive.mtlib" || !File.Exists(args[cp + 6]) ||
                args[cp + 7] != "--library-sha256" ||
                args[cp + 8] != "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40" ||
                args[cp + 9] != "--library-namespace" || args[cp + 10] != "org.headless.activation" ||
                args[cp + 11] != "--library-version" || args[cp + 12] != "1.0.0") return 44;
            if (activation && (args[cp + 13] != "--library-activation-asset-key" ||
                args[cp + 14] != "61c47033f8061a6507529515d5eeac7c")) return 45;
        }
        if (activation ? approval != string.Concat(System.Linq.Enumerable.Repeat("aB", 32)) : approval != null)
            return 46;
        if (activation) {
            foreach (string file in Directory.GetFiles(cwd, "*", SearchOption.AllDirectories))
                if (File.ReadAllText(file).Contains(approval)) return 47;
        }
        if (offline) {
            foreach (string key in new[] {"MAPTOOL_HOST", "MAPTOOL_PORT", "MAPTOOL_USERNAME", "MAPTOOL_GM_PASSWORD"})
                if (Environment.GetEnvironmentVariable(key) != null) return 36;
            if (Directory.GetFileSystemEntries(Path.Combine(cwd, "data")).Length != 0) return 41;
        } else {
            if (args.Length != cp + 3 || Environment.GetEnvironmentVariable("MAPTOOL_HOST") != "example.invalid" ||
                Environment.GetEnvironmentVariable("MAPTOOL_PORT") != "1") return 36;
            string credential = Environment.GetEnvironmentVariable("MAPTOOL_GM_PASSWORD");
            string user = Environment.GetEnvironmentVariable("MAPTOOL_USERNAME");
            if ((user == "forward-credential" && credential != "synthetic-fixture-only") ||
                (user != "forward-credential" && credential != null)) return 37;
        }
        if (Array.Exists(args, arg => arg.Contains("synthetic-fixture-only") || arg.Contains("mutation-control"))) return 38;
        Console.Error.WriteLine("double mode=" + (offline ? "offline" : "connected") + " classpath=" + args[cp + 1]);
        string expected = Path.Combine(cwd, "classpath.txt");
        File.WriteAllText(expected, args[cp + 1]);
        Console.WriteLine("{\"event\":\"ready\",\"pid\":" + Process.GetCurrentProcess().Id + "}");
        Console.Error.WriteLine("double diagnostic");
        if (library) Console.Error.WriteLine(activation ? "double private approval verified" : "double preparation only");
        string message = Console.ReadLine();
        if (message == "hang") {
            Console.ReadLine();
            System.Threading.Thread.Sleep(60000);
            return 85;
        }
        if (message == "fail") return 7;
        if (message != "{\"id\":\"\u00e9\",\"operation\":\"shutdown\"}") {
            Console.Error.WriteLine("Unexpected synthetic request: " + BitConverter.ToString(Encoding.UTF8.GetBytes(message ?? "<EOF>")));
            return 40;
        }
        Console.WriteLine("{\"id\":\"\u00e9\",\"success\":true}");
        return 0;
    }
}
'''


def command(script):
    encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
    return [PS, "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded]


def quote(path):
    return "'" + str(path).replace("'", "''") + "'"


def verify_selection(root, elsewhere, launch, java, arguments, environment, schema_powershell):
    tools = root / "tools"
    installer = tools / "Install-HeadlessPackage.ps1"
    release = root / DEVELOPMENT_RELEASE
    original = root / RELEASE
    shutdown = '{"id":"\u00e9","operation":"shutdown"}\n'
    dev2 = [DEV2 if arg == PACKAGE else "0.1.0-dev.2" if arg == "0.1.0-dev.1" else arg
            for arg in arguments]

    def resolve(version, sha):
        script = ("$ErrorActionPreference = 'Stop'; $sample = [pscustomobject]@{ StandaloneJarIndex = 2 }; "
                  "$result = & " + quote(installer) + " -InstallationRoot " + quote(root)
                  + " -Version " + quote(version) + " -PackageSha256 " + quote(sha)
                  + " -LockId " + quote(LOCK)
                  + "; if ($null -ne $sample.Production -or (Get-Command Resolve-MapToolDependencies "
                  "-ErrorAction SilentlyContinue)) { throw 'Resolver leaked caller scope' }; "
                  "$result | ConvertTo-Json -Compress")
        output = subprocess.run(command(script), env=environment, cwd=elsewhere, timeout=20,
                                capture_output=True, text=True, check=True)
        return json.loads(output.stdout)

    first = resolve("0.1.0-dev.1", PACKAGE)
    second = resolve("0.1.0-dev.2", DEV2)
    assert first["StartupModes"] == ["connected"] and second["StartupModes"] == ["connected", "offline"]
    assert first["StandaloneJar"] == second["StandaloneJar"] == str(root / STANDALONE)
    assert first["CompanionCount"] == second["CompanionCount"] == 0
    for info, directory in ((first, original), (second, release)):
        assert info["ClassPath"].split(";") == [str(directory / "headless-production.jar"), str(root / STANDALONE)]
        script = ("if (!(Test-Json -LiteralPath " + quote(info["IndexPath"])
                  + " -SchemaFile " + quote(Path(__file__).with_name("compatibility-index.schema.json"))
                  + ")) { exit 1 }")
        encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
        subprocess.run([str(schema_powershell), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded],
                       cwd=elsewhere, env=environment, timeout=20, check=True)
    index_path = Path(second["IndexPath"])
    index = json.loads(index_path.read_text(encoding="utf-8"))
    entry, = index["combinations"]
    assert entry["status"] == "partially-validated"
    assert entry["capabilities"]["developmentOfflineIpc"]["status"] == "validated"
    assert entry["capabilities"]["installedOfflineStartup"]["status"] == "untested"
    print("PASS relocated exact selection, shared verified MapTool dependency, both index schemas and resolver scope")

    def reject(result, reason):
        assert result.returncode == 1 and not result.stdout and reason in result.stderr, result
        assert "; session " not in result.stderr, result

    reject(launch(java + ["-Mode", "Offline"]), "not supported by the selected Headless package")
    reject(launch(java + ["-Mode", "Offline", "-ForwardGmCredential"], selections=dev2),
           "Offline mode cannot forward a GM credential")
    wrong_pin = [PACKAGE if arg == DEV2 else arg for arg in dev2]
    reject(launch(java, selections=wrong_pin), "exact admitted Headless version")

    installed_index = index_path.read_bytes()
    try:
        entry["startupModes"] = ["offline"]
        index_path.write_text(json.dumps(index), encoding="utf-8")
        reject(launch(java + ["-Mode", "Offline"], selections=dev2), "Compatibility index does not match")
    finally:
        index_path.write_bytes(installed_index)

    for selection, options, mode, info in (
        (arguments, [], "connected", first),
        (dev2, [], "connected", second),
        (dev2, ["-Mode", "Offline"], "offline", second),
    ):
        result = launch(java + options, selections=selection, input_data=shutdown)
        assert result.returncode == 0, result
        ready, reply = [json.loads(line) for line in result.stdout.splitlines()]
        assert ready["event"] == "ready" and reply == {"id": "\u00e9", "success": True}
        assert f"double mode={mode} classpath={info['ClassPath']}" in result.stderr, result
        assert "synthetic-fixture-only" not in result.stdout + result.stderr
    forwarded = dict(environment, MAPTOOL_USERNAME="forward-credential")
    result = launch(java + ["-Mode", "Connected", "-ForwardGmCredential"], selections=dev2,
                    input_data=shutdown, environment=forwarded)
    assert result.returncode == 0 and "double mode=connected" in result.stderr, result
    assert "synthetic-fixture-only" not in result.stdout + result.stderr
    assert not list((root / "sessions").iterdir())
    scope = ("$null = ([pscustomobject]@{}).Production; & " + quote(tools / "Start-Headless.ps1") + " "
             + " ".join(quote(arg) if not arg.startswith("-") else arg for arg in arguments + java)
             + " -Mode Offline; if ($LASTEXITCODE -ne 1 -or $null -ne ([pscustomobject]@{}).Production "
             + "-or (Get-Command Resolve-MapToolDependencies -ErrorAction SilentlyContinue)) { exit 9 }; exit 0")
    scope_result = subprocess.run(command(scope), env=environment, capture_output=True, cwd=elsewhere, timeout=20)
    assert scope_result.returncode == 0, scope_result
    print("PASS offline flags, empty session data, environment exclusion, connected default and credential forwarding")
    print("PASS incompatible-mode and tampered-index rejection, UTF-8 IPC, shutdown and owned cleanup")


def verify_dev3_selection(root, elsewhere, launch, java, arguments, environment, schema_powershell, original):
    installer = root / "tools/Install-HeadlessPackage.ps1"
    launcher = root / "tools/Start-Headless.ps1"
    schema = Path(__file__).with_name("compatibility-index.schema.json")
    expected_features = ["nativeDefaultCampaign", "libraryPreparation", "preparedLibraryInspection",
                         "explicitLibraryActivation", "initializationLifecycleReporting", "nativeTeardown"]
    shutdown = '{"id":"\u00e9","operation":"shutdown"}\n'

    def selection(version, sha):
        values = arguments.copy()
        values[values.index("-Version") + 1] = version
        values[values.index("-PackageSha256") + 1] = sha
        return values

    def resolve(version, sha):
        script = ("$ErrorActionPreference = 'Stop'; $sample = [pscustomobject]@{}; "
                  "$selection = & " + quote(installer)
                  + " -InstallationRoot " + quote(root) + " -Version " + quote(version)
                  + " -PackageSha256 " + quote(sha) + " -LockId " + quote(LOCK)
                  + "; if ($null -ne $sample.Production -or (Get-Command Resolve-MapToolDependencies "
                  "-ErrorAction SilentlyContinue)) { throw 'Resolver leaked caller scope' }; "
                  "$selection | ConvertTo-Json -Depth 12 -Compress")
        result = subprocess.run(command(script), env=environment, cwd=elsewhere, timeout=20,
                                capture_output=True, text=True, check=True)
        return json.loads(result.stdout)

    def schema_check(index_file, valid=True):
        script = ("$ErrorActionPreference = 'Stop'; $valid = Test-Json -LiteralPath "
                  + quote(index_file) + " -SchemaFile " + quote(schema)
                  + "; if (!$valid) { exit 1 }")
        encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
        result = subprocess.run([str(schema_powershell), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded],
                                cwd=elsewhere, env=environment, timeout=20, capture_output=True, text=True)
        assert (result.returncode == 0) == valid, result

    def reject(result, text):
        assert result.returncode == 1 and not result.stdout and text in result.stderr, result
        assert "; session " not in result.stderr, result

    cases = (
        ("0.1.0-dev.1", PACKAGE, RELEASE, ["connected"], []),
        ("0.1.0-dev.2", DEV2, DEVELOPMENT_RELEASE, ["connected", "offline"], ["-Mode", "Offline"]),
        ("0.1.0-dev.3", DEV3, ACTIVATION_RELEASE, ["connected", "offline"], ["-Mode", "Offline"]),
        ("0.1.0-dev.3", DEV3, ACTIVATION_RELEASE, ["connected", "offline"], []),
    )
    resolved = {}
    for version, sha, relative, modes, options in cases:
        if version not in resolved:
            info = resolve(version, sha)
            assert info["Version"] == version and info["PackageSha256"] == sha and info["Outcome"] == "resolved"
            assert info["StartupModes"] == modes and info["LockId"] == LOCK
            assert info["StandaloneJar"] == str(root / STANDALONE) and info["StandaloneSha256"] == ASSET
            assert info["CompanionCount"] == 0
            assert info["ClassPath"].split(";") == [str(root / relative / "headless-production.jar"),
                                                     str(root / STANDALONE)]
            schema_check(Path(info["IndexPath"]))
            resolved[version] = info
        info = resolved[version]
        result = launch(java + options, selections=selection(version, sha), input_data=shutdown)
        assert result.returncode == 0, result
        ready, reply = [json.loads(line) for line in result.stdout.splitlines()]
        assert ready["event"] == "ready" and reply == {"id": "\u00e9", "success": True}
        mode = "offline" if options else "connected"
        assert f"double mode={mode} classpath={info['ClassPath']}" in result.stderr, result
        assert "Eclipse Adoptium 21.0.7+6 amd64" in result.stderr, result
        assert "synthetic-fixture-only" not in result.stdout + result.stderr
    print("PASS relocated dev.1/dev.2/dev.3 exact selection, Java 21, two-JAR classpaths and offline forwarding")

    third = resolved["0.1.0-dev.3"]
    index_file = Path(third["IndexPath"])
    original_bytes = index_file.read_bytes()
    index = json.loads(original_bytes)
    entry, = index["combinations"]
    assert third["ClassTreeSha256"] == "5FBA1C680A2CFEF29DFD5489632F43338A32080C5EA99C32D247C465B9CB56DF"
    assert entry["implementedCapabilities"] == third["ImplementedCapabilities"] == expected_features
    assert entry["status"] == third["ValidationStatus"] == "partially-validated"
    assert entry["capabilities"] == third["Capabilities"]
    for category in ("developmentOfflineIpc", "developmentActivationIpc", "developmentTeardown"):
        assert third["Capabilities"][category]["status"] == "validated"
    for category in ("installedOfflineStartup", "installedLibraryLifecycle", "connectedLifecycle"):
        assert third["Capabilities"][category]["status"] == "untested"
    assert third["Capabilities"]["macroExecution"]["status"] == "unsupported"
    assert all("ImplementedCapabilities" not in info for version, info in resolved.items()
               if version != "0.1.0-dev.3")

    exact = selection("0.1.0-dev.3", DEV3)
    reject(launch(java, selections=selection("0.1.0-dev.3", DEV2)), "exact admitted Headless version")
    reject(launch(java, selections=[("0" * 64) if x == LOCK else x for x in exact]), "exact admitted Headless version")
    reject(launch(java + ["-Mode", "Offline", "-ForwardGmCredential"], selections=exact),
           "Offline mode cannot forward a GM credential")
    try:
        entry["implementedCapabilities"].append("macroExecution")
        index_file.write_text(json.dumps(index), encoding="utf-8")
        schema_check(index_file, valid=False)
        reject(launch(java, selections=exact), "Compatibility index does not match")
        entry["implementedCapabilities"].pop()
        entry["capabilities"]["macroExecution"]["status"] = "validated"
        index_file.write_text(json.dumps(index), encoding="utf-8")
        reject(launch(java, selections=exact), "Compatibility index does not match")
    finally:
        index_file.write_bytes(original_bytes)
    print("PASS capability and validation separation, unsupported macro claim rejection, wrong digest/lock and offline credential rejection")

    scope = ("$null = ([pscustomobject]@{}).Production; & " + quote(launcher) + " "
             + " ".join(quote(arg) if not arg.startswith("-") else arg for arg in exact + java)
             + " -Mode Offline -ForwardGmCredential; if ($LASTEXITCODE -ne 1 "
             "-or $null -ne ([pscustomobject]@{}).Production "
             "-or (Get-Command Resolve-MapToolDependencies -ErrorAction SilentlyContinue)) { exit 9 }; exit 0")
    subprocess.run(command(scope), env=environment, cwd=elsewhere, timeout=20,
                   capture_output=True, check=True)
    assert not list((root / "sessions").iterdir())
    assert not (root / "tools/locks").exists()
    for relative, files in original.items():
        assert {f.name: f.read_bytes() for f in (root / relative).iterdir()} == files
    print("PASS detached launcher, caller scope, no activation or credential forwarding, session cleanup and unchanged older releases")


def verify_library_forwarding(launch, java, arguments, fixture, environment, scratch, root):
    archive = scratch / "reviewed archive.mtlib"
    shutil.copyfile(fixture, archive)
    assert hashlib.sha256(archive.read_bytes()).hexdigest().upper() == LIBRARY_SHA
    selection = [DEV3 if arg == PACKAGE else "0.1.0-dev.3" if arg == "0.1.0-dev.1" else arg
                 for arg in arguments]
    offline = java + ["-Mode", "Offline"]
    library = ["-LibraryInput", str(archive), "-LibrarySha256", LIBRARY_SHA,
               "-LibraryNamespace", "org.headless.activation", "-LibraryVersion", "1.0.0"]
    shutdown = '{"id":"\u00e9","operation":"shutdown"}\n'

    def check(options, diagnostic, *, approval=None, reject=False, selections=selection):
        child_env = environment.copy()
        if approval is not None:
            child_env["HEADLESS_DOUBLE_APPROVAL"] = approval
        result = launch(options, selections=selections, input_data=shutdown, environment=child_env,
                        with_approval=approval is not None)
        for secret in (SYNTHETIC_APPROVAL, approval):
            if secret:
                assert secret not in result.stdout and secret not in result.stderr
                assert all(secret not in str(arg) for arg in result.args)
        assert result.returncode == int(reject) and diagnostic in result.stderr, result
        if reject:
            assert not result.stdout and "; session " not in result.stderr, result
        else:
            assert json.loads(result.stdout.splitlines()[-1])["success"]
        assert not any((root / "sessions").iterdir())
        return result

    check(offline + library, "double preparation only")
    check(offline + library[:2], "Supply all four", reject=True)
    check(java + library, "requires offline mode", reject=True)
    check(java + library, "requires offline mode", approval=SYNTHETIC_APPROVAL, reject=True)
    check(offline, "Supply all four", approval=SYNTHETIC_APPROVAL, reject=True)
    check(offline + library, "64 hexadecimal", approval="g" * 64, reject=True)
    check(offline + library, "64 hexadecimal", approval="abc", reject=True)
    check(offline + library[:-1] + ["2.0"], "reviewed activation archive",
          approval=SYNTHETIC_APPROVAL, reject=True)
    check(offline + library[:3] + ["0" * 64] + library[4:], "SHA-256 does not match", reject=True)
    older = [DEV2 if arg == DEV3 else "0.1.0-dev.2" if arg == "0.1.0-dev.3" else arg for arg in selection]
    check(offline + library, "package with library preparation support", reject=True, selections=older)
    result = check(offline + library, "double private approval verified", approval=SYNTHETIC_APPROVAL)
    assert result.stderr.count("double private approval verified") == 1
    assert str(root / ACTIVATION_RELEASE / "headless-production.jar") + ";" + str(root / STANDALONE) in result.stderr
    check(offline + library, "double preparation only")
    connected_env = dict(environment, MAPTOOL_USERNAME="forward-credential")
    connected = launch(java + ["-ForwardGmCredential"], selections=selection, input_data=shutdown,
                       environment=connected_env)
    assert connected.returncode == 0 and "double mode=connected" in connected.stderr, connected
    assert "synthetic-fixture-only" not in connected.stdout + connected.stderr
    assert not any((root / "sessions").iterdir())
    print("PASS offline library forwarding, pre-session rejection, one-child private approval and cleanup")


def run_checks(scratch, installed, offline_package=None, schema_powershell=None, dev3_package=None,
               reviewed_fixture=None):
    root = scratch / "initial install"
    tools = root / "tools"
    tools.mkdir(parents=True)
    for name in ("Start-Headless.ps1", "Install-HeadlessPackage.ps1",
                 "MapToolDependencies.ps1", "StandaloneAcquisition.ps1"):
        shutil.copyfile(Path(__file__).with_name(name), tools / name)
    shutil.copytree(installed / RELEASE, root / RELEASE)
    original = {}
    if dev3_package:
        shutil.copytree(installed / DEVELOPMENT_RELEASE, root / DEVELOPMENT_RELEASE)
        original = {relative: {f.name: f.read_bytes() for f in (root / relative).iterdir()}
                    for relative in (RELEASE, DEVELOPMENT_RELEASE)}
    companions = MAPTOOL / "dependencies" / LOCK / "companions"
    (root / companions).mkdir(parents=True)
    (root / STANDALONE).parent.mkdir(parents=True)
    if dev3_package:
        shutil.copyfile(installed / STANDALONE, root / STANDALONE)
    else:
        os.link(installed / STANDALONE, root / STANDALONE)
    elsewhere = scratch / "unrelated"
    elsewhere.mkdir()

    if dev3_package:
        system = {"SYSTEMROOT", "WINDIR", "SYSTEMDRIVE", "TEMP", "TMP", "USERPROFILE", "APPDATA",
                  "LOCALAPPDATA", "COMSPEC", "PATH", "PATHEXT", "PROGRAMFILES", "PROGRAMDATA"}
        env = {key: os.environ[key] for key in os.environ if key.upper() in system}
    else:
        env = {key: os.environ[key] for key in os.environ if key.upper() != "PSMODULEPATH"
               and not key.upper().startswith("MAPTOOL_") and key.upper() != "JAVA_HOME"}
    env.update({key: "synthetic-poison" for key in
                ("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
                 "JDK_JAVAC_OPTIONS", "MAPTOOL_MUTATION_CONTROL", "UNRELATED_SENTINEL")})
    env.update(MAPTOOL_HOST="example.invalid", MAPTOOL_PORT="1", MAPTOOL_USERNAME="double",
               MAPTOOL_GM_PASSWORD="synthetic-fixture-only")
    if dev3_package:
        env["MAPTOOL_OFFLINE_ACTIVATION_APPROVAL"] = "synthetic-fixture-only"
    if offline_package or dev3_package:
        version = "0.1.0-dev.3" if dev3_package else "0.1.0-dev.2"
        digest = DEV3 if dev3_package else DEV2
        catalog = tools / "locks"
        catalog.mkdir()
        trusted = catalog / f"{LOCK}.json"
        shutil.copyfile(Path(__file__).with_name("locks") / trusted.name, trusted)
        dev1_index = root / RELEASE / "compatibility-index.json"
        original_index = hashlib.sha256(dev1_index.read_bytes()).digest()
        script = ("$ErrorActionPreference = 'Stop'; & " + quote(tools / "Install-HeadlessPackage.ps1")
                  + " -InstallationRoot " + quote(root) + " -Version " + quote(version) + " -PackageSha256 "
                  + quote(digest) + " -LockId " + quote(LOCK) + " -PackageDirectory "
                  + quote(dev3_package or offline_package)
                  + " | ConvertTo-Json -Compress")
        promotion = subprocess.run(command(script), env=env, capture_output=True, text=True,
                                   timeout=30, cwd=elsewhere)
        assert promotion.returncode == 0, promotion.stderr
        assert json.loads(promotion.stdout)["Outcome"] == "promoted"
        assert hashlib.sha256(dev1_index.read_bytes()).digest() == original_index
        trusted.unlink()
        catalog.rmdir()

    relocated = scratch / "relocated install"
    root.rename(relocated)
    root = relocated
    launcher = root / "tools/Start-Headless.ps1"
    code = scratch / "JavaDouble.cs"
    code.write_text(DOUBLE, encoding="utf-8-sig")
    doubles = {name: scratch / name / "bin/java.exe" for name in ("temurin", "foreign", "wrong")}
    for path in doubles.values():
        path.parent.mkdir(parents=True)
    compile_script = ("$ErrorActionPreference = 'Stop'; Add-Type -Path " + quote(code)
                      + " -OutputAssembly " + quote(doubles["temurin"]) + " -OutputType ConsoleApplication")
    subprocess.run(command(compile_script), env=env, check=True, timeout=30, cwd=elsewhere)
    for name in ("foreign", "wrong"):
        shutil.copyfile(doubles["temurin"], doubles[name])

    arguments = ["-InstallationRoot", str(root), "-Version", "0.1.0-dev.1", "-PackageSha256", PACKAGE,
                 "-MapToolVersion", "1.18.9", "-LockId", LOCK, "-AllowExperimental"]
    normal = [PS, "-NoProfile", "-NonInteractive", "-File", str(launcher)]
    java = ["-JavaExecutable", str(doubles["temurin"])]
    shutdown = '{"id":"\u00e9","operation":"shutdown"}\n'
    expected_classpath = f"{root / RELEASE / 'headless-production.jar'};{root / STANDALONE}"

    def launch(options, *, selections=None, input_data="", environment=None, with_approval=False):
        args = (arguments if selections is None else selections) + options
        invocation = normal + args
        if with_approval:
            # The test supervisor constructs the SecureString in-process.
            script = ("$approval = ConvertTo-SecureString $env:HEADLESS_DOUBLE_APPROVAL -AsPlainText -Force; "
                      "Remove-Item Env:HEADLESS_DOUBLE_APPROVAL; & " + quote(launcher) + " "
                      + " ".join(arg if arg.startswith("-") else quote(arg) for arg in args)
                      + " -ActivationApproval $approval; exit $LASTEXITCODE")
            invocation = command(script)
        return subprocess.run(invocation,
                              input=input_data, text=True, encoding="utf-8", capture_output=True,
                              env=env if environment is None else environment, cwd=elsewhere, timeout=25)

    if dev3_package:
        verify_dev3_selection(root, elsewhere, launch, java, arguments, env, schema_powershell, original)
        if reviewed_fixture:
            verify_library_forwarding(launch, java, arguments, reviewed_fixture, env, scratch, root)
        return
    if offline_package:
        verify_selection(root, elsewhere, launch, java, arguments, env, schema_powershell)
        return

    def assert_rejected(result, diagnostic):
        assert result.returncode != 0 and not result.stdout and diagnostic in result.stderr, result

    assert_rejected(launch(java, selections=arguments[:-1]), "requires explicit -AllowExperimental")
    wrong = arguments.copy()
    wrong[wrong.index("1.18.9")] = "1.18.8"
    assert_rejected(launch(java, selections=wrong), "exact admitted MapTool release")
    wrong = arguments.copy()
    wrong[wrong.index(PACKAGE)] = "0" * 64
    assert_rejected(launch(java, selections=wrong), "exact admitted Headless version")
    jar = root / RELEASE / "headless-production.jar"
    hidden = scratch / "headless-production.hidden"
    jar.rename(hidden)
    try:
        assert_rejected(launch(java), "Missing dependency entries")
        jar.write_bytes(b"corrupt disposable package")
        assert_rejected(launch(java), "digest mismatch")
    finally:
        os.replace(hidden, jar)
    assert_rejected(launch(["-JavaExecutable", str(doubles["wrong"])]), "Java 21 is required")
    print("PASS exact selection, missing and corrupted package, incompatible Java and experimental opt-in")

    # Wait for a reply with stdin still open to catch a buffered-input deadlock.
    def round_trip(process):
        ready = json.loads(process.stdout.readline())
        assert ready["event"] == "ready"
        process.stdin.write(shutdown)
        process.stdin.flush()
        reply = process.stdout.readline()
        if not reply:
            raise AssertionError((process.wait(timeout=5), process.stderr.read()))
        assert json.loads(reply) == {"id": "\u00e9", "success": True}
        return ready["pid"]

    client = subprocess.Popen(normal + arguments + java, env=env, cwd=elsewhere,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True, encoding="utf-8")
    try:
        with ThreadPoolExecutor() as pool:
            future = pool.submit(round_trip, client)
            try:
                future.result(timeout=15)
                assert client.wait(timeout=10) == 0
            finally:
                if client.poll() is None:
                    client.stdin.close()
                    client.wait(timeout=15)
        assert not client.stdout.read()
        assert "double diagnostic" in client.stderr.read()
    finally:
        if client.poll() is None:
            client.kill()
            client.wait()
        for stream in (client.stdin, client.stdout, client.stderr):
            stream.close()

    discovery = dict(env, JAVA_HOME=str(doubles["foreign"].parent.parent))
    discovery["PATH"] = str(doubles["temurin"].parent) + os.pathsep + env["PATH"]
    result = launch([], environment=discovery, input_data=shutdown)
    assert result.returncode == 0 and "Eclipse Adoptium 21.0.7+6 amd64" in result.stderr, result
    forwarded = dict(env, MAPTOOL_USERNAME="forward-credential")
    forwarded_result = launch(["-JavaHome", str(doubles["temurin"].parent.parent), "-ForwardGmCredential"],
                              input_data=shutdown, environment=forwarded)
    assert forwarded_result.returncode == 0, forwarded_result
    assert "synthetic-fixture-only" not in forwarded_result.stdout + forwarded_result.stderr
    print("PASS UTF-8 round trip before EOF, diagnostic separation, Java discovery and synthetic credential boundary")

    def failed_session(result, status):
        assert result.returncode == status, result
        marker = "Retained failed session: "
        retained = Path(next(line[len(marker):] for line in result.stderr.splitlines() if line.startswith(marker)))
        assert retained.parent == root / "sessions"
        assert (retained / "classpath.txt").read_text() == expected_classpath
        return retained

    with ThreadPoolExecutor() as pool:
        first = pool.submit(launch, java, input_data="fail\n")
        second = pool.submit(launch, java, input_data="hang\n")
        failed = failed_session(first.result(), 7)
        hung_result = second.result()
        hung = failed_session(hung_result, 124)
    assert failed != hung
    assert "shutdown deadline" in hung_result.stderr
    retained = list((root / "sessions").iterdir())
    assert len(retained) == 3, retained  # incompatible Java, failed child, timed out child
    pid = json.loads(hung_result.stdout.splitlines()[0])["pid"]
    check_exit = "if (Get-Process -Id " + str(pid) + " -ErrorAction SilentlyContinue) { exit 1 }; exit 0"
    subprocess.run(command(check_exit), env=env, check=True, timeout=10, cwd=elsewhere)

    scope = ("$null = ([pscustomobject]@{}).Production; & " + quote(launcher) + " "
             + " ".join(quote(arg) if not arg.startswith("-") else arg for arg in arguments[:-1] + java)
             + "; if ($LASTEXITCODE -ne 1 -or $null -ne ([pscustomobject]@{}).Production "
             + "-or (Get-Command Resolve-MapToolDependencies -ErrorAction SilentlyContinue)) { exit 9 }; exit 0")
    scope_result = subprocess.run(command(scope), env=env, capture_output=True, cwd=elsewhere, timeout=10)
    assert scope_result.returncode == 0, scope_result
    print("PASS concurrent sessions, exact two-JAR classpath, exit status, bounded termination, owned cleanup and caller scope")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--installed-root", type=Path, required=True)
    parser.add_argument("--scratch-parent", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline-package-directory", type=Path)
    mode.add_argument("--dev3-package-directory", type=Path)
    parser.add_argument("--schema-powershell", type=Path)
    parser.add_argument("--reviewed-fixture", type=Path)
    args = parser.parse_args()
    if args.reviewed_fixture and not args.dev3_package_directory:
        parser.error("Library forwarding checks require the dev.3 package directory.")
    if bool(args.offline_package_directory or args.dev3_package_directory) != bool(args.schema_powershell):
        parser.error("Offline package selection requires both the package directory and PowerShell 7 for schema validation.")
    with tempfile.TemporaryDirectory(prefix="headless-launch-test-", dir=args.scratch_parent) as work:
        run_checks(Path(work), args.installed_root.resolve(), args.offline_package_directory,
                   args.schema_powershell, args.dev3_package_directory, args.reviewed_fixture)


if __name__ == "__main__":
    main()
