// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import net.rptools.maptool.model.Campaign;

/** Test-only pipe for the initialized, disposable fixture. */
final class OfflineDiscoveryPipe {
    private final PrintStream output;
    private final Gson gson = new Gson();
    private String shutdownId;

    OfflineDiscoveryPipe(PrintStream output) { this.output = output; }

    void serve(Campaign campaign) throws Exception {
        var emptyContext = Map.<String, Object>of("mapId", "", "tokenIds", List.of());
        send(Map.of("event", "ready", "version", 1, "data", Map.of("mode", "offline")));
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = input.readLine()) != null;) {
            var request = JsonParser.parseString(line).getAsJsonObject();
            var id = request.get("id").getAsString();
            var operation = request.get("operation").getAsString();
            if (operation.equals("shutdown")) {
                shutdownId = id;
                return;
            }
            var task = new FutureTask<>(() -> NativeMacroDiscovery.execute(operation, campaign, emptyContext,
                    request.getAsJsonObject("parameters")));
            EventQueue.invokeAndWait(task);
            try {
                send(Map.of("id", id, "success", true, "result", task.get()));
            } catch (ExecutionException failure) {
                if (!(failure.getCause() instanceof IllegalArgumentException)) throw failure;
                send(Map.of("id", id, "success", false, "error", Map.of("code", "invalid_request")));
            }
        }
        throw new IllegalStateException("The consumer did not request shutdown");
    }

    void finish() {
        send(Map.of("event", "disconnected", "version", 1, "data", Map.of("transportAlive", false)));
        send(Map.of("id", shutdownId, "success", true, "result", Map.of("accepted", true)));
    }

    private void send(Object message) {
        output.println(gson.toJson(message));
        output.flush();
    }
}
