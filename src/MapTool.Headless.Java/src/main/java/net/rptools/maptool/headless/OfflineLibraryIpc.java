// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.rptools.maptool.model.Campaign;
import org.apache.logging.log4j.LogManager;

/** Production offline library preparation, explicit activation, and lifecycle inspection. */
final class OfflineLibraryIpc implements AutoCloseable {
    private static final Set<String> OPERATIONS = Set.of("prepare_library", "list_prepared_libraries",
            "get_prepared_library", "activate_prepared_library", "get_library_status",
            "execute_reviewed_macro", "get_reviewed_macro_status");
    private static final Set<String> STARTUP_OPTIONS = Set.of("--mode", "--library-input", "--library-sha256",
            "--library-namespace", "--library-version");
    private static final Set<String> REQUEST_IDENTITY = Set.of("campaignId", "sha256", "namespace", "version");
    private static final Set<String> STATUS_IDENTITY = Set.of("campaignId", "sha256", "namespace", "version", "assetKey");
    private static final Set<String> ACTIVATION_IDENTITY = Set.of("campaignId", "sha256", "namespace", "version",
            "assetKey", "approval");
    private static final Pattern URI_PREFIX = Pattern.compile("^[A-Za-z](?:[A-Za-z0-9+.-]+:|://)");
    private static final Pattern APPROVAL = Pattern.compile("[0-9a-fA-F]{64}");
    private static final String APPROVAL_ENV = "MAPTOOL_OFFLINE_ACTIVATION_APPROVAL";
    private static final String ASSET_OPTION = "--library-activation-asset-key";
    static final String REVIEWED_ASSET = "61c47033f8061a6507529515d5eeac7c";
    private static final OfflineLibraryPreparation.Identity REVIEWED = new OfflineLibraryPreparation.Identity(
            "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40",
            "org.headless.activation", "1.0.0");
    private static final Duration APPROVAL_LIFE = Duration.ofMinutes(2);
    private static final Duration ACTIVATION_LIMIT = Duration.ofSeconds(15);
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(5);

    static final class Authorization {
        private final Path source;
        private final OfflineLibraryPreparation.Identity identity;
        private final byte[] approval;
        private final byte[] macroApproval;

        Path source() { return source; }

        OfflineLibraryPreparation.Identity identity() { return identity; }

        private Authorization(Path source, OfflineLibraryPreparation.Identity identity, byte[] approval, byte[] macroApproval) {
            this.source = source;
            this.identity = identity;
            this.approval = approval;
            this.macroApproval = macroApproval;
        }
    }

    static Authorization authorizeApplication(String[] args, Map<String, String> env) {
        if (env.containsKey(APPROVAL_ENV))
            throw new IllegalArgumentException("Application mode permits passive library preparation only");
        return authorize(args, env);
    }

    static Authorization authorize(String[] args, Map<String, String> env) {
        var options = new HashMap<String, String>();
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 >= args.length || (!STARTUP_OPTIONS.contains(args[i]) && !ASSET_OPTION.equals(args[i]))
                    || args[i + 1].isBlank() || options.putIfAbsent(args[i], args[i + 1]) != null)
                throw new IllegalArgumentException("Invalid offline startup options");
        }
        String assetKey = options.remove(ASSET_OPTION);
        String approval = env.get(APPROVAL_ENV);
        if ((assetKey == null) != (approval == null))
            throw new IllegalArgumentException("Incomplete offline activation approval");
        String macroGrant = env.get(OfflineReviewedMacro.APPROVAL_ENV);
        String inventoryGrant = env.get(OfflineReviewedMacro.INVENTORY_APPROVAL_ENV);
        if (macroGrant != null && inventoryGrant != null)
            throw new IllegalArgumentException("Select only the grant for the reviewed fixture");
        String macroApproval = inventoryGrant == null ? macroGrant : inventoryGrant;
        if (macroApproval != null && (approval == null || !APPROVAL.matcher(macroApproval).matches()
                || macroApproval.equalsIgnoreCase(approval)))
            throw new IllegalArgumentException("Separate offline macro approval required");
        if (options.size() == 1 && assetKey == null) return null;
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
        var identity = new OfflineLibraryPreparation.Identity(options.get("--library-sha256"),
                options.get("--library-namespace"), options.get("--library-version"));
        var macroFixture = OfflineReviewedMacro.fixture(identity);
        String expectedAsset = REVIEWED.equals(identity) ? REVIEWED_ASSET
                : macroFixture == null ? null : macroFixture.asset();
        if (macroApproval != null && (macroFixture == null
                || (inventoryGrant != null) != OfflineReviewedMacro.isInventory(macroFixture)))
            throw new IllegalArgumentException("Macro approval requires the reviewed macro library");
        if (assetKey != null && (!assetKey.equalsIgnoreCase(expectedAsset) || !APPROVAL.matcher(approval).matches()))
            throw new IllegalArgumentException("Unsupported offline activation approval");
        return new Authorization(source, identity, approval == null ? null : approval.getBytes(StandardCharsets.US_ASCII),
                macroApproval == null ? null : macroApproval.getBytes(StandardCharsets.US_ASCII));
    }

    static boolean handles(String operation) { return OPERATIONS.contains(operation); }

    private final Authorization authorization;
    private final Campaign campaign;
    private final String campaignId;
    private final OfflineLibraryPreparation preparation;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("offline-library-worker").factory());
    private final long approvalDeadline = System.nanoTime() + APPROVAL_LIFE.toNanos();
    // Admission and the prepared record are published by the EDT.
    private volatile Map<String, Object> preparedRecord;
    private volatile OfflineLibraryActivation activation;
    private volatile OfflineLibraryActivation.Result result;
    private volatile boolean closed;
    private volatile boolean uncertain;
    private boolean pending;
    private final OfflineReviewedMacro macro;

    OfflineLibraryIpc(Authorization authorization, Campaign campaign, Path data) throws IOException {
        this.authorization = authorization;
        this.campaign = campaign;
        campaignId = campaign.getId().toString();
        preparation = new OfflineLibraryPreparation(campaign, data);
        macro = new OfflineReviewedMacro(campaign, preparation,
                authorization == null ? null : OfflineReviewedMacro.fixture(authorization.identity),
                authorization == null ? null : authorization.macroApproval);

    }

    boolean activatingOrActive() { return activation != null; }

    boolean requiresExit() { return uncertain; }

    boolean closed() { return closed; }

    void respond(String id, String operation, JsonObject parameters, Consumer<Map<String, Object>> reply) {
        if (closed) return;
        if (operation.equals("get_reviewed_macro_status")) {
            if (parameters.size() != 0) throw new IllegalArgumentException("No status parameters accepted");
            reply.accept(success(id, macro.status()));
            return;
        }
        if (operation.equals("execute_reviewed_macro")) {
            macro.schedule(id, parameters, activation, result != null && result.initialized(), reply,
                    () -> uncertain = true);
            return;
        }
        if (operation.equals("get_library_status")) {
            reply.accept(identityErrorOrStatus(id, parameters));
            return;
        }
        if (operation.equals("list_prepared_libraries")) {
            if (parameters.size() != 0) throw new IllegalArgumentException("No list parameters accepted");
            var record = preparedRecord;
            reply.accept(success(id, record == null ? List.of() : List.of(lifecycle(record))));
            return;
        }
        boolean activate = operation.equals("activate_prepared_library");
        if (!parameters.keySet().equals(activate ? ACTIVATION_IDENTITY : REQUEST_IDENTITY)) {
            if (activate && parameters.keySet().equals(STATUS_IDENTITY)) {
                reply.accept(error(id, "activation_not_authorized", "Explicit activation approval is required"));
                return;
            }
            throw new IllegalArgumentException("Exact prepared-library identity required");
        }
        if (!matches(parameters)) {
            reply.accept(error(id, "library_not_authorized", "Library identity is not authorized for this offline campaign"));
            return;
        }
        var record = preparedRecord;
        if (activate) {
            scheduleActivation(id, parameters, record, reply);
        } else if (record != null) {
            reply.accept(success(id, lifecycle(record)));
        } else if (operation.equals("get_prepared_library")) {
            reply.accept(notPrepared(id));
        } else if (pending) {
            reply.accept(error(id, "preparation_in_progress", "Library preparation is already in progress"));
        } else {
            pending = true;
            worker.execute(() -> prepare(id, reply));
        }
    }

    private boolean matches(JsonObject parameters) {
        var requested = new OfflineLibraryPreparation.Identity(NativeAdapter.requireString(parameters, "sha256"),
                NativeAdapter.requireString(parameters, "namespace"), NativeAdapter.requireString(parameters, "version"));
        return authorization != null && campaignId.equals(NativeAdapter.requireString(parameters, "campaignId"))
                && authorization.identity.equals(requested);
    }

    private Map<String, Object> identityErrorOrStatus(String id, JsonObject parameters) {
        if (!parameters.keySet().equals(STATUS_IDENTITY))
            throw new IllegalArgumentException("Exact activation identity required");
        var record = preparedRecord;
        if (!matches(parameters) || (record != null && !matchesAsset(parameters, record)))
            return error(id, "library_not_authorized", "Library identity is not authorized for this offline campaign");
        return record == null ? notPrepared(id) : success(id, lifecycle(record));
    }

    private static boolean matchesAsset(JsonObject parameters, Map<String, Object> record) {
        return NativeAdapter.requireString(parameters, "assetKey").equalsIgnoreCase((String) record.get("assetKey"));
    }

    private void scheduleActivation(String id, JsonObject parameters, Map<String, Object> record,
                                    Consumer<Map<String, Object>> reply) {
        if (record == null) {
            reply.accept(notPrepared(id));
            return;
        }
        if (!matchesAsset(parameters, record)) {
            reply.accept(error(id, "library_not_authorized", "Library asset identity differs from the prepared archive"));
            return;
        }
        if (activation != null) {
            reply.accept(error(id, "activation_consumed", "Activation approval has already been consumed"));
            return;
        }
        String token = NativeAdapter.requireString(parameters, "approval");
        if (authorization.approval == null
                || !APPROVAL.matcher(token).matches()
                || !MessageDigest.isEqual(authorization.approval, token.getBytes(StandardCharsets.US_ASCII))) {
            reply.accept(error(id, "activation_not_authorized", "Explicit activation approval is required"));
            return;
        }
        if (System.nanoTime() - approvalDeadline >= 0) {
            reply.accept(error(id, "activation_expired", "Activation approval has expired"));
            return;
        }
        var markers = REVIEWED.equals(authorization.identity)
                ? new ReviewedOfflineActivationMarkers(REVIEWED.namespace()) : null;
        var coordinator = new OfflineLibraryActivation(campaign, campaign.getZones().getFirst(), preparation,
                authorization.identity, markers);
        if (markers != null) markers.bind(coordinator);
        activation = coordinator;
        EventQueue.invokeLater(() -> {
            if (closed || uncertain) return;
            try {
                macro.seedInventory();
                coordinator.activate(campaignId, authorization.identity);
            } catch (RuntimeException failure) {
                if (!closed) coordinator.failAdmission(failure);
            }
        });
        worker.execute(() -> finishActivation(id, reply, coordinator, record, markers));
    }

    private void finishActivation(String id, Consumer<Map<String, Object>> reply, OfflineLibraryActivation coordinator,
                                  Map<String, Object> record, ReviewedOfflineActivationMarkers markers) {
        try {
            var outcome = coordinator.await(ACTIVATION_LIMIT);
            if (outcome.initialized() && !closed) {
                if (markers != null && !markers.verifyCompletion()) {
                    outcome = new OfflineLibraryActivation.Result(true, true, false,
                            OfflineLibraryActivation.Outcome.FAILED, "marker verification", "MarkerMismatch");
                }
            }
            result = outcome;
            if (!closed) reply.accept(success(id, lifecycle(record)));
            if (outcome.outcome() == OfflineLibraryActivation.Outcome.UNCERTAIN) uncertain = true;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            if (!closed) uncertain = true;
        } catch (java.util.concurrent.ExecutionException failure) {
            uncertain = true;
        }
    }

    private void prepare(String id, Consumer<Map<String, Object>> reply) {
        try {
            if (REVIEWED.equals(authorization.identity) || OfflineReviewedMacro.fixture(authorization.identity) != null) {
                preparation.prepareActivationFixture(authorization.source, authorization.identity, campaignId);
            } else {
                preparation.prepare(authorization.source, authorization.identity, campaignId);
            }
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
            if (prepared) {
                preparedRecord = summary(preparation.current());
                reply.accept(success(id, preparedRecord));
            } else {
                reply.accept(error(id, "preparation_failed", "The reviewed library could not be prepared"));
            }
        });
    }

    private Map<String, Object> lifecycle(Map<String, Object> record) {
        var coordinator = activation;
        if (coordinator == null) return record;
        var snapshot = coordinator.snapshot();
        var terminal = result;
        String state = switch (snapshot.lifecycle()) {
            case PREPARED -> "activating";
            case INITIALIZED -> terminal == null ? "initializing" : "initialized";
            case ACTIVATING -> snapshot.registered()
                    ? ("register".equals(snapshot.phase()) ? "registered" : "initializing") : "activating";
            default -> snapshot.lifecycle().name().toLowerCase(Locale.ROOT);
        };
        var response = new LinkedHashMap<>(record);
        if (terminal != null && terminal.outcome() == OfflineLibraryActivation.Outcome.FAILED
                && snapshot.lifecycle() == OfflineLibraryActivation.Lifecycle.INITIALIZED)
            state = "failed";
        response.put("state", state);
        response.put("phase", terminal == null ? snapshot.phase() : terminal.phase());
        response.put("registered", snapshot.registered()
                && snapshot.lifecycle() != OfflineLibraryActivation.Lifecycle.DISPOSED);
        response.put("initialized", "initialized".equals(state) && terminal != null && terminal.initialized());
        if (terminal != null) {
            response.put("activationOutcome", terminal.outcome().name().toLowerCase(Locale.ROOT));
            if (!terminal.failureType().isEmpty()) response.put("failureType", terminal.failureType());
        }
        return response;
    }

    static Map<String, Object> summary(OfflineLibraryPreparation.Prepared prepared) {
        var identity = prepared.identity();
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

    private static Map<String, Object> notPrepared(String id) {
        return error(id, "library_not_prepared", "The authorized library has not been prepared");
    }

    private static Map<String, Object> error(String id, String code, String message) {
        return Map.of("id", id, "success", false, "error", Map.of("code", code, "message", message));
    }

    synchronized void sendIfOpen(Runnable send) {
        if (!closed) send.run();
    }

    synchronized void stop() {
        if (closed) return;
        closed = true;
        if (macro.stop()) uncertain = true;
        if (activation != null) activation.requestShutdown();
        else preparation.revoke();
    }

    Map<String, Object> disposalStatus() {
        if (activation == null) return null;
        if (result == null) result = activation.completedResult();
        var status = lifecycle(preparedRecord);
        if (uncertain) status.put("state", "uncertain");
        else status.put("prepared", false);
        return status;
    }

    @Override
    public void close() throws Exception {
        stop();
        try {
            if (activation != null) {
                var disposal = activation.dispose(DRAIN_LIMIT);
                uncertain = uncertain || disposal.state() == OfflineLibraryActivation.Lifecycle.UNCERTAIN;
            } else {
                EventQueue.invokeAndWait(preparation::close);
            }
        } finally {
            worker.shutdownNow();
        }
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
            if (activation != null) uncertain = true;
            else throw new IllegalStateException("Offline library preparation did not stop");
        }
        if (!uncertain && preparedRecord != null)
            LogManager.getLogger(OfflineLibraryIpc.class).info("Offline prepared library resources released");
    }

}
