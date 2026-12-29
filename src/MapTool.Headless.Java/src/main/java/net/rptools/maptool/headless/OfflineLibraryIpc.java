// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.rptools.maptool.model.Campaign;
import org.apache.logging.log4j.LogManager;

/** Offline-only authority and IPC for prepared libraries. */
final class OfflineLibraryIpc implements AutoCloseable {
    private static final Set<String> OPERATIONS = Set.of("prepare_library", "list_prepared_libraries",
            "get_prepared_library");
    private static final Set<String> STARTUP_OPTIONS = Set.of("--mode", "--library-input", "--library-sha256",
            "--library-namespace", "--library-version");
    private static final Set<String> REQUEST_IDENTITY = Set.of("campaignId", "sha256", "namespace", "version");

    // A single-letter drive prefix followed by a path separator is a local path.
    private static final Pattern URI_PREFIX = Pattern.compile("^[A-Za-z](?:[A-Za-z0-9+.-]+:|://)");

    record Authorization(Path source, OfflineLibraryPreparation.Identity identity) {}

    static Authorization authorize(String[] args) {
        var options = new HashMap<String, String>();
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 >= args.length || !STARTUP_OPTIONS.contains(args[i]) || args[i + 1].isBlank()
                    || options.putIfAbsent(args[i], args[i + 1]) != null)
                throw new IllegalArgumentException("Invalid offline startup options");
        }
        if (options.size() == 1) return null;
        if (!options.keySet().equals(STARTUP_OPTIONS))
            throw new IllegalArgumentException("Offline library authorization requires all library options");
        String input = options.get("--library-input");
        if (URI_PREFIX.matcher(input).find())
            throw new IllegalArgumentException("Library authorization does not accept URIs");
        Path source;
        try {
            source = Path.of(input);
        } catch (InvalidPathException failure) {
            throw new IllegalArgumentException("Invalid local library authorization path");
        }
        if (!source.isAbsolute() || source.getRoot().toString().startsWith("\\\\")
                || source.getFileName() == null || !source.getFileName().toString().endsWith(".mtlib"))
            throw new IllegalArgumentException("Library authorization requires an absolute local .mtlib path");
        return new Authorization(source, new OfflineLibraryPreparation.Identity(options.get("--library-sha256"),
                options.get("--library-namespace"), options.get("--library-version")));
    }

    static boolean handles(String operation) { return OPERATIONS.contains(operation); }

    private final Authorization authorization;
    private final String campaignId;
    private final OfflineLibraryPreparation preparation;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("offline-library-preparation").factory());
    // Request dispatch, completion, and closure are serialized on the EDT.
    private boolean pending;
    private boolean closed;
    private boolean released;

    OfflineLibraryIpc(Authorization authorization, Campaign campaign, Path data) throws IOException {
        this.authorization = authorization;
        campaignId = campaign.getId().toString();
        preparation = new OfflineLibraryPreparation(campaign, data);
    }

    void respond(String id, String operation, JsonObject parameters, Consumer<Map<String, Object>> reply) {
        if (operation.equals("list_prepared_libraries")) {
            if (parameters.size() != 0) throw new IllegalArgumentException("No list parameters accepted");
            var prepared = preparation.current();
            reply.accept(success(id, prepared == null ? List.of() : List.of(summary(prepared))));
            return;
        }
        if (!parameters.keySet().equals(REQUEST_IDENTITY))
            throw new IllegalArgumentException("Exact prepared-library identity required");
        String requestedCampaign = NativeAdapter.requireString(parameters, "campaignId");
        var requested = new OfflineLibraryPreparation.Identity(NativeAdapter.requireString(parameters, "sha256"),
                NativeAdapter.requireString(parameters, "namespace"), NativeAdapter.requireString(parameters, "version"));
        if (authorization == null || !campaignId.equals(requestedCampaign) || !authorization.identity().equals(requested)) {
            reply.accept(error(id, "library_not_authorized", "Library identity is not authorized for this offline campaign"));
            return;
        }
        var prepared = preparation.current();
        if (prepared != null) {
            reply.accept(success(id, summary(prepared)));
        } else if (operation.equals("get_prepared_library")) {
            reply.accept(error(id, "library_not_prepared", "The authorized library has not been prepared"));
        } else if (pending) {
            reply.accept(error(id, "preparation_in_progress", "Library preparation is already in progress"));
        } else {
            pending = true;
            worker.execute(() -> prepare(id, reply));
        }
    }

    private void prepare(String id, Consumer<Map<String, Object>> reply) {
        try {
            preparation.prepare(authorization.source(), authorization.identity(), campaignId);
            complete(id, reply, true);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            complete(id, reply, false);
        } catch (IOException | RuntimeException failure) {
            complete(id, reply, false);
        }
    }

    private void complete(String id, Consumer<Map<String, Object>> reply, boolean prepared) {
        EventQueue.invokeLater(() -> {
            pending = false;
            if (closed) return;
            reply.accept(prepared ? success(id, summary(preparation.current()))
                    : error(id, "preparation_failed", "The reviewed library could not be prepared"));
        });
    }

    private static Map<String, Object> summary(OfflineLibraryPreparation.Prepared prepared) {
        var identity = prepared.identity();
        // The native AddOnLibrary supplies already-available metadata here.
        var name = prepared.library().getName().join().codePoints().limit(256).toArray();
        return Map.ofEntries(Map.entry("state", prepared.state()), Map.entry("prepared", true),
                Map.entry("registered", false), Map.entry("initialized", false),
                Map.entry("campaignId", prepared.campaignId()), Map.entry("name", new String(name, 0, name.length)),
                Map.entry("namespace", identity.namespace()), Map.entry("version", identity.version()),
                Map.entry("sha256", identity.sha256()), Map.entry("assetKey", prepared.nativeAssetKey()),
                Map.entry("storedMacros", prepared.storedMacros()));
    }

    private static Map<String, Object> success(String id, Object result) {
        return Map.of("id", id, "success", true, "result", result);
    }

    private static Map<String, Object> error(String id, String code, String message) {
        return Map.of("id", id, "success", false, "error", Map.of("code", code, "message", message));
    }

    void stop() {
        if (closed) return;
        closed = true;
        released = preparation.current() != null;
        preparation.close();
        worker.shutdownNow();
    }

    @Override
    public void close() throws Exception {
        try {
            EventQueue.invokeAndWait(this::stop);
        } finally {
            worker.shutdownNow();
        }
        if (!worker.awaitTermination(5, TimeUnit.SECONDS))
            throw new IllegalStateException("Offline library preparation did not stop");
        if (released) LogManager.getLogger(OfflineLibraryIpc.class).info("Offline prepared library resources released");
    }
}
