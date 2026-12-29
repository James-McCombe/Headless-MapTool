# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise the installed launcher with a disposable Windows process double."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

PACKAGE = "E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072"
LOCK = "1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F"
ASSET = "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9"
RELEASE = Path("headless") / "0.1.0-dev.1" / PACKAGE
MAPTOOL = Path("maptool") / "1.18.9"
STANDALONE = MAPTOOL / "assets" / ASSET / "MapTool-1.18.9.jar"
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
            "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "MAPTOOL_MUTATION_CONTROL", "UNRELATED_SENTINEL"};
        foreach (string key in blocked)
            if (Environment.GetEnvironmentVariable(key) != null) return 32;
        if (probe) {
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
        if (Environment.GetEnvironmentVariable("MAPTOOL_HOST") != "example.invalid") return 36;
        string credential = Environment.GetEnvironmentVariable("MAPTOOL_GM_PASSWORD");
        string user = Environment.GetEnvironmentVariable("MAPTOOL_USERNAME");
        if ((user == "forward-credential" && credential != "synthetic-fixture-only") ||
            (user != "forward-credential" && credential != null)) return 37;
        if (Array.Exists(args, arg => arg.Contains("synthetic-fixture-only") || arg.Contains("mutation-control"))) return 38;
        int cp = Array.IndexOf(args, "-cp");
        if (cp < 0 || args.Length != cp + 3 ||
            args[cp + 2] != "net.rptools.maptool.headless.NativeAdapter") return 39;
        string expected = Path.Combine(cwd, "classpath.txt");
        File.WriteAllText(expected, args[cp + 1]);
        Console.WriteLine("{\"event\":\"ready\",\"pid\":" + Process.GetCurrentProcess().Id + "}");
        Console.Error.WriteLine("double diagnostic");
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


def run_checks(scratch, installed):
    root = scratch / "initial install"
    tools = root / "tools"
    tools.mkdir(parents=True)
    for name in ("Start-Headless.ps1", "Install-HeadlessPackage.ps1",
                 "MapToolDependencies.ps1", "StandaloneAcquisition.ps1"):
        shutil.copyfile(Path(__file__).with_name(name), tools / name)
    shutil.copytree(installed / RELEASE, root / RELEASE)
    companions = MAPTOOL / "dependencies" / LOCK / "companions"
    (root / companions).mkdir(parents=True)
    (root / STANDALONE).parent.mkdir(parents=True)
    os.link(installed / STANDALONE, root / STANDALONE)
    relocated = scratch / "relocated install"
    root.rename(relocated)
    root = relocated
    launcher = root / "tools/Start-Headless.ps1"
    elsewhere = scratch / "unrelated"
    elsewhere.mkdir()

    env = {key: os.environ[key] for key in os.environ if key.upper() != "PSMODULEPATH"
           and not key.upper().startswith("MAPTOOL_") and key.upper() != "JAVA_HOME"}
    env.update({key: "synthetic-poison" for key in
                ("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
                 "JDK_JAVAC_OPTIONS", "MAPTOOL_MUTATION_CONTROL", "UNRELATED_SENTINEL")})
    env.update(MAPTOOL_HOST="example.invalid", MAPTOOL_PORT="1", MAPTOOL_USERNAME="double",
               MAPTOOL_GM_PASSWORD="synthetic-fixture-only")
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

    def launch(options, *, selections=None, input_data="", environment=None):
        return subprocess.run(normal + (arguments if selections is None else selections) + options,
                              input=input_data, text=True, encoding="utf-8", capture_output=True,
                              env=env if environment is None else environment, cwd=elsewhere, timeout=25)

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
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="headless-launch-test-", dir=args.scratch_parent) as work:
        run_checks(Path(work), args.installed_root.resolve())


if __name__ == "__main__":
    main()
