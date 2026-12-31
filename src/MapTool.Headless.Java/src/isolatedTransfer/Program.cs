// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using MapTool.ConsoleApp;

const string Namespace = "ca.pz2e";
const string Asset = "5df93c52ce671e878631834e08521f2e";
string phase = "configuration";
try
{
    using var plan = JsonDocument.Parse(File.ReadAllText(args.Single()));
    var configuration = plan.RootElement;
    bool namespaceSetup = configuration.TryGetProperty("namespaceSetup", out var setup) && setup.GetBoolean();
    bool firstWrite = configuration.TryGetProperty("firstWrite", out var first) && first.GetBoolean();
    bool imageDictionary = configuration.TryGetProperty("imageDictionary", out var image) && image.GetBoolean();
    int expectedWrites = imageDictionary ? 4 : firstWrite ? 3 : namespaceSetup ? 2 : 0;
    using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(285));
    var token = deadline.Token;
    var hostInfo = Launch(configuration.GetProperty("host"));
    var clientInfo = Launch(configuration.GetProperty("client"));
    var report = Path.Combine(hostInfo.WorkingDirectory, "host.jsonl");
    var proofPath = Path.Combine(clientInfo.WorkingDirectory, "transfer-proof.json");
    var snapshotVerified = Path.Combine(clientInfo.WorkingDirectory, "snapshot-verified");
    var gm = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
    var player = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
    Require(gm != player, "credential separation");

    phase = "host startup";
    using var host = Process.Start(hostInfo) ?? throw new InvalidOperationException("Host unavailable");
    Console.WriteLine(JsonSerializer.Serialize(new { @event = "host-started", pid = host.Id }));
    var hostOutput = host.StandardOutput.ReadToEndAsync();
    var hostErrors = host.StandardError.ReadToEndAsync();
    int port = 0;
    try
    {
        await host.StandardInput.WriteLineAsync(gm);
        await host.StandardInput.WriteLineAsync(player);
        await host.StandardInput.FlushAsync(token);
        var listening = await AwaitReport(report, "ready", host, token);
        port = listening.GetProperty("port").GetInt32();
        Require(listening.GetProperty("address").GetString() == "127.0.0.1", "IPv4 loopback host");
        await TcpState(host.Id, 0, port, true, false, token);
        await host.StandardInput.WriteLineAsync("ADMIT");
        await host.StandardInput.FlushAsync(token);
        await AwaitReport(report, "admissionArmed", host, token);

        phase = "native GM connection";
        for (int i = 0; i < clientInfo.ArgumentList.Count; i++)
            if (clientInfo.ArgumentList[i] == "-Disolated.port=1") clientInfo.ArgumentList[i] = $"-Disolated.port={port}";
        clientInfo.Environment["MAPTOOL_GM_PASSWORD"] = gm;
        var disconnected = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var ready = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        NativeAdapterProcess adapter;
        try
        {
            adapter = new NativeAdapterProcess(clientInfo, message =>
            {
                var name = message.GetProperty("event").GetString();
                if (name == "ready") ready.TrySetResult(message.GetProperty("data"));
                if (name == "disconnected")
                    disconnected.TrySetResult(!message.GetProperty("data").GetProperty("transportAlive").GetBoolean());
            });
        }
        finally
        {
            clientInfo.Environment.Remove("MAPTOOL_GM_PASSWORD");
            gm = player = "";
        }

        JsonElement proof;
        await using (adapter)
        {
            using var admission = CancellationTokenSource.CreateLinkedTokenSource(token);
            admission.CancelAfter(TimeSpan.FromSeconds(85));
            await adapter.Ready.WaitAsync(admission.Token);
            var state = await ready.Task.WaitAsync(admission.Token);
            Require(state.GetProperty("passiveRuntimeReady").GetBoolean()
                && !state.GetProperty("executionReady").GetBoolean()
                && !state.GetProperty("synchronizing").GetBoolean(), "passive runtime readiness");
            var maps = await Request(adapter, "list_maps", null, token);
            Require(maps.GetArrayLength() == (namespaceSetup ? 1 : 4), "expected map inventory");
            var advertised = await Request(adapter, "list_add_on_libraries", null, token);
            var item = advertised.GetProperty("libraries").EnumerateArray().Single();
            Require(item.GetProperty("namespace").GetString() == Namespace
                && item.GetProperty("version").GetString() == "0.16.1"
                && item.GetProperty("assetKey").GetString() == Asset, "exact advertisement");

            if (!namespaceSetup)
            {
            phase = "negative policy";
            var wrong = await adapter.RequestAsync("get_add_on_archive", new { @namespace = Namespace, assetKey = new string('0', 32) }, token);
            Require(!wrong.GetProperty("success").GetBoolean(), "wrong asset rejected");
            try
            {
                await adapter.RequestAsync("prepare_mutation", new { }, token);
                throw new ApplicationException("Mutation unexpectedly submitted");
            }
            catch (InvalidOperationException error) when (error.Message == "Native mutation requests require the trusted authorization bridge.")
            {
                Console.WriteLine("""{"event":"negative-policy","wrongAssetRejected":true,"mutationBlockedByHost":true}""");
            }
            }

            phase = "authoritative snapshot comparison";
            while (!File.Exists(snapshotVerified))
            {
                Require(!adapter.Completion.IsCompleted, "adapter failed during snapshot comparison");
                await Task.Delay(100, admission.Token);
            }
            phase = "exact native asset transfer";
            var parameters = new { @namespace = Namespace, assetKey = Asset };
            var transfer = await Request(adapter, "get_add_on_archive", parameters, token);
            using var transferDeadline = CancellationTokenSource.CreateLinkedTokenSource(token);
            transferDeadline.CancelAfter(TimeSpan.FromSeconds(125));
            while (transfer.GetProperty("state").GetString() != "ready")
            {
                Require(transfer.GetProperty("state").GetString() is "requested" or "receiving" or "verifying",
                    "asset transfer terminated");
                await Task.Delay(350, transferDeadline.Token);
                transfer = await Request(adapter, "get_add_on_archive", parameters, transferDeadline.Token);
            }
            Require(transfer.GetProperty("prepared").GetBoolean()
                && transfer.GetProperty("receivedBytes").GetInt64() == 13_860_270, "prepared archive byte count");
            while (!File.Exists(proofPath))
            {
                Require(!adapter.Completion.IsCompleted, "adapter failed during snapshot verification");
                await Task.Delay(150, transferDeadline.Token);
            }
            using var captured = JsonDocument.Parse(await File.ReadAllTextAsync(proofPath, transferDeadline.Token));
            proof = captured.RootElement.Clone();
            var javaPid = proof.GetProperty("pid").GetInt32();
            await TcpState(host.Id, javaPid, port, true, true, token);
            Console.WriteLine(JsonSerializer.Serialize(new { @event = "asset-verified", hostPid = host.Id, javaPid,
                port, received = transfer.GetProperty("receivedBytes").GetInt64(), mapCount = maps.GetArrayLength(), proof }));
            if (namespaceSetup)
            {
                Require(proof.GetProperty("libraryRegistered").GetBoolean()
                    && proof.GetProperty("namespaceCommandCompleted").GetBoolean()
                    && proof.GetProperty("markerCommandCompleted").GetBoolean()
                    && proof.GetProperty("javascriptContextCreated").GetBoolean() == firstWrite
                    && proof.GetProperty("unrelatedStateUnchanged").GetBoolean(), "sender setup boundary");
                phase = "native host namespace application";
                using var observation = CancellationTokenSource.CreateLinkedTokenSource(token);
                observation.CancelAfter(TimeSpan.FromSeconds(15));
                if (firstWrite) Require(proof.GetProperty("onFirstInitEntered").GetBoolean()
                    && proof.GetProperty("firstWriteCompleted").GetBoolean()
                    && proof.GetProperty("resolverRestored").GetBoolean(), "first native callback evidence");
                for (int step = 1; step <= expectedWrites; step++)
                {
                    await AwaitReport(report, "setupReceived", host, observation.Token, step);
                    await AwaitReport(report, "setupApplied", host, observation.Token, step);
                }
            }

            phase = "native disconnect";
            using var disconnectDeadline = CancellationTokenSource.CreateLinkedTokenSource(token);
            disconnectDeadline.CancelAfter(TimeSpan.FromSeconds(15));
            await adapter.ShutdownAsync(disconnectDeadline.Token);
            Require(await disconnected.Task.WaitAsync(disconnectDeadline.Token), "native disconnected event");
            await AwaitReport(report, "clientDeparted", host, disconnectDeadline.Token);
            await TcpState(host.Id, javaPid, port, true, false, disconnectDeadline.Token);
            Require(!IsRunning(javaPid), "Java child exit");
        }
        phase = "server preservation and shutdown";
        await host.StandardInput.WriteLineAsync("stop");
        await host.StandardInput.FlushAsync(token);
        var final = await AwaitReport(report, "shutdown", host, token);
        Require(final.GetProperty("campaignUnchanged").GetBoolean()
            && final.GetProperty("assetRequests").GetInt32() == 1
            && final.GetProperty("acceptedWrites").GetInt32() == expectedWrites, "authoritative preservation");
        if (namespaceSetup)
            Require(final.GetProperty("namespaceReadback").GetString() == Namespace
                && final.GetProperty("markerName").GetString() == "internal:needsInit"
                && final.GetProperty("markerType").GetString() == "BOOLEAN"
                && final.GetProperty("markerValue").GetBoolean()
                && final.GetProperty("appliedWrites").GetInt32() == expectedWrites
                && final.GetProperty("unrelatedDatastoreUnchanged").GetBoolean(), "independent host readback");
        else Require(final.GetProperty("datastoreUnchanged").GetBoolean(), "authoritative datastore preservation");
        if (firstWrite) Require(final.GetProperty("frameworkProperty").GetString() == "gameSystem"
            && final.GetProperty("frameworkType").GetString() == "STRING"
            && final.GetProperty("frameworkValue").GetString() == "pf2e", "host framework property readback");
        if (imageDictionary) Require(proof.GetProperty("imageDictionaryType").GetString() == "JSON_OBJECT"
            && final.GetProperty("imageDictionaryType").GetString() == "JSON_OBJECT"
            && JsonElement.DeepEquals(proof.GetProperty("imageDictionary"), final.GetProperty("imageDictionary")),
            "sender and host image dictionary comparison");
        await host.WaitForExitAsync(token);
        Require(host.ExitCode == 0, "host JVM exit");
        await TcpState(host.Id, 0, port, false, false, token);
        Console.WriteLine("""{"event":"finished","nativeDisconnect":true,"serverReleased":true,"tcpClosed":true,"javaExited":true,"hostExited":true,"csharpHealthy":true}""");
    }
    finally
    {
        if (!host.HasExited && port != 0)
        {
            // A rejected client has been disposed before this block. Preserve the
            // authoritative campaign comparison even if qualification did not finish.
            try
            {
                using var cleanup = new CancellationTokenSource(TimeSpan.FromSeconds(18));
                await TcpState(host.Id, 0, port, true, false, cleanup.Token);
                await host.StandardInput.WriteLineAsync("abort");
                await host.StandardInput.FlushAsync(cleanup.Token);
                await host.WaitForExitAsync(cleanup.Token);
                await TcpState(host.Id, 0, port, false, false, cleanup.Token);
            }
            catch (Exception failure)
            {
                Console.Error.WriteLine(JsonSerializer.Serialize(new { phase = "failure cleanup", failure = failure.GetType().Name }));
            }
        }
        bool supervisorTerminated = !host.HasExited;
        if (supervisorTerminated)
        {
            host.Kill(entireProcessTree: true);
            await host.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(8));
        }
        Console.WriteLine(JsonSerializer.Serialize(new { @event = "host-exited", pid = host.Id,
            exitCode = host.ExitCode, supervisorTerminated }));
        await File.WriteAllTextAsync(Path.Combine(hostInfo.WorkingDirectory, "host.stderr.log"), await hostErrors);
        await File.WriteAllTextAsync(Path.Combine(hostInfo.WorkingDirectory, "host.stdout.log"), await hostOutput);
    }
}
catch (Exception failure)
{
    Console.Error.WriteLine(JsonSerializer.Serialize(new { phase, failure = failure.GetType().Name }));
    return 1;
}
return 0;

static ProcessStartInfo Launch(JsonElement spec)
{
    var start = new ProcessStartInfo(spec.GetProperty("file").GetString()!)
    {
        WorkingDirectory = spec.GetProperty("working").GetString()!,
        CreateNoWindow = true, UseShellExecute = false, RedirectStandardInput = true,
        RedirectStandardOutput = true, RedirectStandardError = true
    };
    start.Environment.Clear();
    foreach (var variable in spec.GetProperty("environment").EnumerateObject())
        start.Environment.Add(variable.Name, variable.Value.GetString());
    foreach (var argument in spec.GetProperty("arguments").EnumerateArray())
        start.ArgumentList.Add(argument.GetString()!);
    return start;
}

static async Task<JsonElement> Request(NativeAdapterProcess adapter, string operation, object? parameters, CancellationToken token)
{
    var reply = await adapter.RequestAsync(operation, parameters, token);
    Require(reply.GetProperty("success").GetBoolean(), "approved IPC request");
    return reply.GetProperty("result");
}

static async Task<JsonElement> AwaitReport(string path, string name, Process host, CancellationToken token, int? step = null)
{
    while (true)
    {
        if (File.Exists(path))
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read,
                FileShare.ReadWrite | FileShare.Delete);
            using var records = new StreamReader(stream);
            while (await records.ReadLineAsync(token) is { } line)
            {
                try
                {
                    using var doc = JsonDocument.Parse(line);
                    if (doc.RootElement.GetProperty("type").GetString() == name &&
                        (step is null || doc.RootElement.GetProperty("step").GetInt32() == step))
                        return doc.RootElement.Clone();
                }
                catch (JsonException) { /* Observe a record written concurrently on the next pass. */ }
            }
        }
        Require(!host.HasExited, "host exited before expected report");
        await Task.Delay(100, token);
    }
}

static async Task TcpState(int host, int client, int port, bool listener, bool connected, CancellationToken token)
{
    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
    timeout.CancelAfter(TimeSpan.FromSeconds(8));
    string endpoint = $"127.0.0.1:{port}";
    while (true)
    {
        using var monitor = Process.Start(new ProcessStartInfo(
            Path.Combine(Environment.SystemDirectory, "netstat.exe"), "-ano")
        {
            UseShellExecute = false, RedirectStandardOutput = true, CreateNoWindow = true
        }) ?? throw new InvalidOperationException("TCP observation unavailable");
        string table = await monitor.StandardOutput.ReadToEndAsync(timeout.Token);
        await monitor.WaitForExitAsync(timeout.Token);
        Require(monitor.ExitCode == 0, "TCP observation failed");
        var rows = table.Split('\n').Select(line => line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries))
            .Where(parts => parts.Length == 5 && parts[0] == "TCP")
            .Where(parts => parts[1].EndsWith($":{port}") || parts[2].EndsWith($":{port}")
                || parts[4] == host.ToString() || client != 0 && parts[4] == client.ToString())
            .Where(parts => !(parts[3] == "TIME_WAIT" && parts[4] == "0")).ToArray();
        var listeners = rows.Where(r => r[3] == "LISTENING").ToArray();
        var other = rows.Where(r => r[3] != "LISTENING").ToArray();
        if (listeners.Length == (listener ? 1 : 0)
            && (!listener || listeners[0][1] == endpoint && listeners[0][4] == host.ToString())
            && (!connected ? other.Length == 0 : other.Length == 2
                && other.All(r => r[3] == "ESTABLISHED" && r[1].StartsWith("127.0.0.1:") && r[2].StartsWith("127.0.0.1:"))
                && other.Any(r => r[1] == endpoint && r[4] == host.ToString()
                    && other.Any(peer => peer[1] == r[2] && peer[2] == r[1] && peer[4] == client.ToString()))))
            return;
        await Task.Delay(120, timeout.Token);
    }
}

static bool IsRunning(int pid)
{
    try { using var process = Process.GetProcessById(pid); return !process.HasExited; }
    catch (ArgumentException) { return false; }
}

static void Require(bool condition, string label)
{
    if (!condition) throw new InvalidOperationException(label);
}
