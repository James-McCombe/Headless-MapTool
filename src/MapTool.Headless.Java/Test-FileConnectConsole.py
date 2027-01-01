# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise Direct connection or cancellation through the interactive launcher."""

import argparse
import ctypes
from ctypes import wintypes
import json
from pathlib import Path
from queue import Queue
import runpy
import subprocess
import sys
from threading import Thread
from time import monotonic, sleep


ROOT = Path(__file__).resolve().parents[2]


def enter_disposable_password(launcher_pid, password):
    """Submit to the existing masked dialog, checking ownership before entry."""
    user32 = ctypes.WinDLL("user32")
    user32.FindWindowW.argtypes = (wintypes.LPCWSTR, wintypes.LPCWSTR)
    user32.FindWindowW.restype = wintypes.HWND
    user32.GetWindowThreadProcessId.argtypes = (wintypes.HWND, ctypes.POINTER(wintypes.DWORD))
    user32.SendMessageTimeoutW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM,
                                          wintypes.LPARAM, wintypes.UINT, wintypes.UINT,
                                          ctypes.POINTER(ctypes.c_size_t))
    user32.GetDlgItem.argtypes = (wintypes.HWND, ctypes.c_int)
    user32.GetDlgItem.restype = wintypes.HWND
    children = subprocess.check_output(
        ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
         f"(Get-CimInstance Win32_Process -Filter 'ParentProcessId={launcher_pid} AND "
         "Name=''MapTool.Console.exe''').ProcessId"], text=True, timeout=15)
    pids = {int(line.strip()) for line in children.splitlines() if line.strip().isdigit()}
    deadline = monotonic() + 10
    while monotonic() < deadline:
        dialog = user32.FindWindowW("#32770", "MapTool MCP - GM password")
        owner = wintypes.DWORD()
        if dialog and user32.GetWindowThreadProcessId(dialog, ctypes.byref(owner)) and owner.value in pids:
            edit = user32.GetDlgItem(dialog, 100)
            buffer = ctypes.create_unicode_buffer(password)
            result = ctypes.c_size_t()
            try:
                if not edit or not user32.SendMessageTimeoutW(
                        edit, 0x000C, 0, ctypes.addressof(buffer), 2, 2000, ctypes.byref(result)):
                    raise RuntimeError("Could not populate the disposable masked credential dialog")
            finally:
                ctypes.memset(ctypes.addressof(buffer), 0, ctypes.sizeof(buffer))
            if not user32.SendMessageTimeoutW(dialog, 0x0111, 1, 0, 2, 2000, ctypes.byref(result)):
                raise RuntimeError("Could not submit the disposable masked credential dialog")
            return
        sleep(0.05)
    raise RuntimeError("No owned credential dialog in the active Windows session")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("engine", type=Path)
    parser.add_argument("java_home", type=Path)
    parser.add_argument("--connect-port", type=int)
    parser.add_argument("--failure-report", type=Path)
    parser.add_argument("--transport-loss", action="store_true")
    parser.add_argument("--library-case")
    parser.add_argument("--mutation-report", type=Path)
    parser.add_argument("--personal-context", action="store_true")
    args = parser.parse_args()
    secret = sys.stdin.readline().rstrip("\r\n") if args.connect_port else None
    if args.connect_port and not secret:
        raise RuntimeError("Expected disposable fixture credential on test stdin")
    process = subprocess.Popen(
        [sys.executable, str(ROOT / "scripts/launch-uat.py"),
         *([] if args.connect_port else ["--offline"]), "--scenario", "blank-campaign",
         "--engine-jar", str(args.engine), "--java-home", str(args.java_home)],
        cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, encoding="utf-8", bufsize=1)
    lines = Queue()
    transcript = []

    def collect():
        for line in process.stdout:
            lines.put(line.strip())
        lines.put(None)

    def until(predicate):
        while True:
            line = lines.get(timeout=45)
            if secret and line is not None and secret in line:
                raise AssertionError("Disposable fixture credential appeared in terminal output")
            if line is None:
                raise AssertionError("Launcher exited before expected output: " + repr(transcript[-8:]))
            transcript.append(line)
            if predicate(line):
                return line

    def send(value):
        process.stdin.write(value + "\n")
        process.stdin.flush()

    def check_credential_logs(session):
        for log in Path(session).rglob("*"):
            if log.is_file() and log.suffix in (".log", ".jsonl", ".json"):
                assert secret.encode() not in log.read_bytes(), "Credential appeared in a session log"

    def expect_host_readback(record):
        deadline = monotonic() + 15
        while f'"type":"{record}"' not in args.mutation_report.read_text(encoding="utf-8"):
            if monotonic() >= deadline:
                raise AssertionError(f"No authoritative host readback for {record}")
            sleep(0.05)

    Thread(target=collect, daemon=True).start()
    try:
        session = until(lambda line: "Session logs: " in line).split("Session logs: ", 1)[1]
        until(lambda line: "ApplicationReady (Java)" in line)
        send("get_campaign_info")
        baseline = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert baseline["success"] and baseline["result"]["name"] == "Default"
        if args.personal_context:
            send("expr createToken('{\"name\":\"HM067A Probe\",\"tokenImage\":\"asset://c93660c09e3d3f9aff04df49a6c594b4\",\"x\":2,\"y\":3}')")
            token = until(lambda line: len(line) == 32 and all(c in "0123456789ABCDEF" for c in line))
            send(f"expr impersonate('{token}')")
            send("expr currentToken()")
            until(lambda line: line == token)
            script = """MTScript.registerMacro("personalProbe", () => MTScript.evalMacro("[r: currentToken()]"));"""
            send(f"expr js.evalNS('personal-context-probe', '{script}')")
            send("expr js.personalProbe()")
            result = until(lambda line: line == token or line.startswith('{"code":"native_function_failed"'))
            assert result == token, result
            send("""expr chat('self', '[h: setProperty("HM067AWitness", "personal-context")]')""")
            send("expr getProperty('HM067AWitness')")
            until(lambda line: line == "personal-context")
            send("expr impersonate('')")
            send("expr hasImpersonated()")
            until(lambda line: line == "0")
            send("detach")
            until(lambda line: "confirmed shutdown and Java exit" in line)
            assert process.wait(timeout=15) == 0
            print(json.dumps({"result": "PASS", "session": session, "personalMacroContextVerified": True}))
            return
        if args.connect_port:
            send("get_status")
            blank_status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))["result"]
            assert blank_status["state"] == "ApplicationReady" and blank_status["personalSessionState"] == "Established"
            send("list_maps")
            blank_maps = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))["result"]
            assert len(blank_maps) == 1 and blank_maps[0]["name"] == "Grasslands" and blank_maps[0]["tokenCount"] == 0
            send("file_connect_to_server")
            send("production-smoke-gm")
            until(lambda line: "masked credential prompt" in line)
            enter_disposable_password(process.pid, secret)
            send("2")
            send("127.0.0.1")
            send(str(args.connect_port))
            connected = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
            if args.library_case and args.library_case not in ("application-library", "application-library-context"):
                assert connected["error"]["code"] == "remote_library_failed", connected
                send("get_status")
                status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
                assert status["result"]["state"] == "ApplicationUnavailable"
                assert status["result"]["failureCode"] == "remote_library_failed"
                mcp_maps = runpy.run_path(str(Path(__file__).with_name("Test-GeneralFileOpen.py")))["mcp_maps"]
                assert mcp_maps(session).get("isError")
                send("detach")
                until(lambda line: "confirmed shutdown and Java exit" in line)
                assert process.wait(timeout=15) == 0
                check_credential_logs(session)
                print(json.dumps({"result": "PASS", "session": session, "libraryCase": args.library_case,
                                  "libraryFailure": "remote_library_failed", "shutdown": True}))
                return
            assert connected["success"] and connected["result"]["role"] == "GM", connected
            send("get_status")
            remote_status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))["result"]
            assert remote_status["state"] == "ApplicationReady" and remote_status["connectionState"] == "Established"
            assert remote_status["connected"] and remote_status["role"] == "GM"
            assert remote_status["campaignState"] == "Installed" and remote_status["mapLoadState"] == "Loaded"
            if args.library_case:
                send("expr library.listAddOnLibraries()")
                inventory = json.loads(until(lambda line: line.startswith("[") and "org.headless.remoteprobe" in line))
                assert any(entry["namespace"] == "org.headless.remoteprobe" for entry in inventory)
                send("expr remoteProbeStatus()")
                until(lambda line: line == "remote-ready")
            if args.mutation_report:
                token = "A0000000000000000000000000000003"
                send("getTokens('json')")
                inventory = json.loads(until(lambda line: line.startswith("[") and token in line))
                assert set(inventory) == {token, "A0000000000000000000000000000004"}
                send(f"expr getProperty('fixturemarker','{token}')")
                until(lambda line: line == "preserve Synthetic first")
                send('line [r, macro("status@lib:org.headless.remoteprobe"): ""]')
                until(lambda line: line == "remote-ready")
                send(f"expr impersonate('{token}')")
                send("expr currentToken()")
                until(lambda line: line == token)
                send('line [h: witness = "caller-frame"][r: js.remoteProbe.token()]')
                until(lambda line: line == f"{token}:caller-frame")
                send("expr js.remoteProbe.fail()")
                until(lambda line: line.startswith('{"code":"native_function_failed"'))
                send("""expr chat('self', '[h: js.remoteProbe.write()]')""")
                send("expr getProperty('HM064BWitness')")
                until(lambda line: line == "connected")
                print("CHECK-PROPERTY", flush=True)
                expect_host_readback("propertyVerified")
                send(f"expr moveToken(3,1,0,'{token}')")
                print("CHECK-MOVE", flush=True)
                expect_host_readback("movementVerified")
                send(f"expr getTokenX(0,'{token}')")
                until(lambda line: line == "3")
                send(f"expr getTokenY(0,'{token}')")
                until(lambda line: line == "1")
                send("expr impersonate('')")
                send("expr hasImpersonated()")
                until(lambda line: line == "0")
            send("get_campaign_info")
            campaign = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
            assert campaign["result"]["id"] == connected["result"]["id"]
            send("list_maps")
            maps = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
            assert maps["success"] and maps["result"]
            send("get_current_map")
            current = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
            assert current["success"] and current["result"]["mapId"] == maps["result"][0]["id"]
            mcp_maps = runpy.run_path(str(Path(__file__).with_name("Test-GeneralFileOpen.py")))["mcp_maps"]
            observed = mcp_maps(session)
            assert not observed.get("isError") and maps["result"][0]["id"] in json.dumps(observed)
            if args.failure_report or args.transport_loss:
                send("expr noSuchNativeFunction()")
                until(lambda line: line.startswith('{"code":"native_function_failed"'))
                send("get_status")
                status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
                assert status["result"]["state"] == "ApplicationReady"
                failure_code = "connection_lost" if args.transport_loss else "native_state_failed"
                print("DROP-TRANSPORT" if args.transport_loss else "FAIL-EVENT", flush=True)
                until(lambda line: '"type":"runtime_state_changed"' in line
                      and f'"failureCode":"{failure_code}"' in line)
                send("get_status")
                status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
                assert status["result"]["state"] == "ApplicationUnavailable"
                assert status["result"]["failureCode"] == failure_code
                send("list_maps")
                rejected = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
                assert rejected["error"] == {"code": "state_unavailable", "state": "ApplicationUnavailable"}
                mcp_status = mcp_maps(session, "get_status")
                assert not mcp_status.get("isError") and "ApplicationUnavailable" in json.dumps(mcp_status)
                assert mcp_maps(session).get("isError")
                if args.failure_report:
                    print("CHECK-ALIVE", flush=True)
                    deadline = monotonic() + 10
                    while "failureTransportAlive" not in args.failure_report.read_text(encoding="utf-8"):
                        if monotonic() >= deadline:
                            raise AssertionError("Host did not confirm the transport remained alive")
                        sleep(0.05)
            send("detach")
            until(lambda line: "confirmed shutdown and Java exit" in line)
            assert process.wait(timeout=15) == 0
            check_credential_logs(session)
            print(json.dumps({"result": "PASS", "session": session, "directGmConnection": True,
                              "shutdown": True, "credentialCheck": True, "mcpObserved": True,
                              "eventFailureVerified": args.failure_report is not None,
                              "remoteMacroContextVerified": args.mutation_report is not None,
                              "authoritativeMovementVerified": args.mutation_report is not None,
                              "transportLossVerified": args.transport_loss, "libraryCase": args.library_case}))
            return
        send("file_connect_to_server")
        send("")
        until(lambda line: "Connection cancelled" in line)
        send("get_campaign_info")
        after = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert after["success"] and after["result"]["id"] == baseline["result"]["id"]
        send("expr createToken('{\"name\":\"HM06 Connect Cancel\",\"tokenImage\":\"asset://c93660c09e3d3f9aff04df49a6c594b4\",\"x\":2,\"y\":3}')")
        token = until(lambda line: len(line) == 32 and all(c in "0123456789ABCDEF" for c in line))
        send("file_connect_to_server")
        send("")
        until(lambda line: "Connect will discard changes" in line)
        until(lambda line: "Connection cancelled" in line)
        send("getTokens('json')")
        until(lambda line: line.startswith("[") and token in line)
        send("get_status")
        status = json.loads(until(lambda line: line.startswith('{"id":') and '"success":' in line))
        assert status["result"]["personalSessionState"] == "Established"
        send("detach")
        until(lambda line: "confirmed shutdown and Java exit" in line)
        assert process.wait(timeout=15) == 0
        print(json.dumps({"result": "PASS", "session": session, "cancelledWithoutMutation": True,
                          "dirtyCancellationPreservedToken": True, "shutdown": True}))
    finally:
        if process.poll() is None:
            try:
                send("detach")
                process.wait(timeout=10)
            except (BrokenPipeError, OSError, subprocess.TimeoutExpired):
                if process.poll() is None:
                    process.kill()
                process.wait(timeout=5)


if __name__ == "__main__":
    main()
