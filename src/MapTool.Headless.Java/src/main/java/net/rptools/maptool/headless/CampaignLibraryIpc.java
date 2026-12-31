// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.library.LibraryInfo;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;

/** Passive archive preparation owned by the detached application and its current campaign. */
final class CampaignLibraryIpc implements AutoCloseable {
    private static final Set<String> OPERATIONS = Set.of("list_library_references", "prepare_library",
            "get_prepared_library", "list_prepared_libraries", "register_prepared_library",
            "reregister_prepared_library", "dispose_library");
    private static final Set<String> REGISTRATION_FIELDS = Set.of("campaignId", "namespace", "version",
            "sha256", "assetKey");
    private static final Set<String> IDENTITY_FIELDS = Set.of("campaignId", "namespace", "version", "sha256");

    private final Path data;
    private final OfflineLibraryIpc.Authorization authorization;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("campaign-library-worker").factory());
    // EDT-owned. Each replacement invalidates the record and the preparation object used by in-flight work.
    private OfflineLibraryPreparation preparation;
    private boolean pending;
    private boolean closed;
    private DetachedLibraryRegistration registration;
    private CompletableFuture<Void> registrationDone = CompletableFuture.completedFuture(null);
    private boolean registrationUncertain;
    private Map<String, Object> completedCallback = Map.of();

    CampaignLibraryIpc(Path data, OfflineLibraryIpc.Authorization authorization) {
        this.data = data;
        this.authorization = authorization;
    }

    static boolean handles(String operation) {
        return OPERATIONS.contains(operation);
    }

    void respond(String id, String operation, JsonObject parameters, Consumer<Map<String, Object>> reply) {
        requireEdt();
        var campaign = MapTool.getCampaign();
        var current = preparation == null ? null : preparation.current();
        if ("register_prepared_library".equals(operation) || "reregister_prepared_library".equals(operation)
                || "dispose_library".equals(operation)) {
            respondRegistration(id, operation, parameters, current, reply);
            return;
        }
        if ("list_prepared_libraries".equals(operation)) {
            if (!parameters.isEmpty()) throw new IllegalArgumentException("Expected no library list parameters");
            reply.accept(success(id, current == null ? List.of() : List.of(summary(current))));
            return;
        }
        if (campaign == null) {
            reply.accept(error(id, "state_unavailable", "No active campaign"));
            return;
        }
        String campaignId = campaign.getId().toString();
        if ("list_library_references".equals(operation)) {
            if (!parameters.isEmpty()) throw new IllegalArgumentException("Expected no library list parameters");
            var manager = new LibraryManager();
            var candidates = authorization == null ? List.of() : List.of(Map.of(
                    "namespace", authorization.identity().namespace(), "version", authorization.identity().version(),
                    "sha256", authorization.identity().sha256(), "state", current == null ? "authorized" : registrationState()));
            try {
                reply.accept(success(id, Map.of("campaignId", campaignId, "authorizedArchives", candidates,
                        "builtInNamespaces", namespaces(manager, LibraryType.BUILT_IN),
                        "tokenNamespaces", namespaces(manager, LibraryType.TOKEN))));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                reply.accept(error(id, "discovery_failed", "Native library discovery was interrupted"));
            } catch (java.util.concurrent.ExecutionException failure) {
                reply.accept(error(id, "discovery_failed", "Native library discovery failed"));
            }
            return;
        }
        if (!parameters.keySet().equals(IDENTITY_FIELDS))
            throw new IllegalArgumentException("Expected exact campaign library identity");
        if (!campaignId.equals(NativeAdapter.requireString(parameters, "campaignId"))) {
            reply.accept(error(id, "state_unavailable", "Active campaign identity does not match"));
            return;
        }
        var identity = new OfflineLibraryPreparation.Identity(NativeAdapter.requireString(parameters, "sha256"),
                NativeAdapter.requireString(parameters, "namespace"), NativeAdapter.requireString(parameters, "version"));
        if (authorization == null || !authorization.identity().equals(identity)) {
            reply.accept(error(id, "library_not_authorized", "Library reference is not authorized"));
        } else if (current != null) {
            reply.accept(success(id, summary(current)));
        } else if ("get_prepared_library".equals(operation)) {
            reply.accept(error(id, "library_not_prepared", "The authorized library has not been prepared"));
        } else if (pending) {
            reply.accept(error(id, "preparation_in_progress", "A library preparation is still running"));
        } else {
            try {
                if (preparation == null) preparation = new OfflineLibraryPreparation(campaign, data);
            } catch (IOException | IllegalArgumentException failure) {
                reply.accept(failed(id, failure.getClass().getSimpleName()));
                return;
            }
            var owner = preparation;
            pending = true;
            worker.execute(() -> prepare(id, owner, campaignId, reply));
        }
    }

    boolean registrationBusy() {
        requireEdt();
        return !registrationDone.isDone() || registrationUncertain;
    }

    private String registrationState() {
        if (registrationUncertain) return "uncertain";
        if (!registrationDone.isDone()) return "registering";
        return registration == null ? "prepared" : "registered";
    }

    private Map<String, Object> summary(OfflineLibraryPreparation.Prepared current) {
        var result = new java.util.LinkedHashMap<>(OfflineLibraryIpc.summary(current));
        var state = registrationState();
        result.put("state", state);
        result.put("registered", "registered".equals(state));
        // Callback-free initialization is still native completion, but it does not initialize a framework.
        if (registration != null) {
            result.put("contextCreated", registration.contextCreated());
            result.put("callbackEntered", registration.callbackEntered());
        }
        if ("registered".equals(state)) result.put("nativeInitializationComplete", true);
        if (!completedCallback.isEmpty() && registration != null)
            result.put(registration.callbackField(), completedCallback);
        return result;
    }

    private void respondRegistration(String id, String operation, JsonObject parameters,
                                     OfflineLibraryPreparation.Prepared current,
                                     Consumer<Map<String, Object>> reply) {
        if (!parameters.keySet().equals(REGISTRATION_FIELDS))
            throw new IllegalArgumentException("Expected prepared campaign and asset identity");
        var campaign = MapTool.getCampaign();
        if (campaign == null || !campaign.getId().toString().equals(NativeAdapter.requireString(parameters, "campaignId"))) {
            reply.accept(error(id, "state_unavailable", "Active campaign identity does not match"));
            return;
        }
        if (registrationBusy()) {
            reply.accept(error(id, "registration_in_progress", "Native registration has not settled"));
            return;
        }
        if (current == null) {
            reply.accept(error(id, "library_not_prepared", "No active prepared library"));
            return;
        }
        var identity = new OfflineLibraryPreparation.Identity(NativeAdapter.requireString(parameters, "sha256"),
                NativeAdapter.requireString(parameters, "namespace"), NativeAdapter.requireString(parameters, "version"));
        if (!current.identity().equals(identity) || !current.nativeAssetKey()
                .equalsIgnoreCase(NativeAdapter.requireString(parameters, "assetKey"))) {
            reply.accept(error(id, "library_not_authorized", "Prepared archive identity does not match"));
            return;
        }
        if ("dispose_library".equals(operation)) {
            try {
                if (registration == null) {
                    reply.accept(error(id, "library_not_registered", "No active native registration"));
                    return;
                }
                invalidate();
                reply.accept(success(id, Map.of("state", "disposed", "campaignId", current.campaignId(),
                        "namespace", identity.namespace(), "assetKey", current.nativeAssetKey())));
            } catch (RuntimeException failure) {
                reply.accept(registrationError(id, failure));
            }
            return;
        }
        boolean reregister = "reregister_prepared_library".equals(operation);
        if (reregister && (registration == null || !registration.supportsReregistration())) {
            reply.accept(error(id, "reregistration_unavailable", "No active reviewed library for re-registration"));
            return;
        }
        if (!reregister && registration != null) {
            reply.accept(success(id, summary(current)));
            return;
        }
        var candidate = reregister ? registration : new DetachedLibraryRegistration(campaign, current);
        registration = candidate;
        completedCallback = Map.of();
        var done = new CompletableFuture<Void>();
        registrationDone = done;
        try {
            var operationDone = reregister ? candidate.reregister() : candidate.start();
            operationDone.whenCompleteAsync((ignored, error) ->
                    finishRegistration(id, candidate, current, done, reply, error), EventQueue::invokeLater);
        } catch (RuntimeException failure) {
            finishRegistration(id, candidate, current, done, reply, failure);
        }
    }

    private void finishRegistration(String id, DetachedLibraryRegistration candidate,
                                    OfflineLibraryPreparation.Prepared current, CompletableFuture<Void> done,
                                    Consumer<Map<String, Object>> reply, Throwable failure) {
        if (failure == null) {
            try {
                if (!candidate.available())
                    failure = new IllegalStateException("Native library or JavaScript context was not published");
                else completedCallback = candidate.callbackSummary(true);
            } catch (RuntimeException verification) {
                failure = verification;
            }
        }
        Map<String, Object> response;
        if (failure == null) {
            done.complete(null);
            response = success(id, summary(current));
        } else {
            Map<String, Object> observation = Map.of();
            try {
                observation = candidate.callbackSummary(false);
            } catch (RuntimeException diagnostic) {
                failure.addSuppressed(diagnostic);
            }
            try {
                candidate.dispose();
                registration = null;
                if (candidate.callbackEntered()) releasePreparation();
            } catch (RuntimeException cleanup) {
                registrationUncertain = true;
                failure.addSuppressed(cleanup);
            }
            done.complete(null);
            response = registrationError(id, failure);
            if (candidate.callbackEntered()) {
                Throwable original = failure;
                while (original.getCause() != null && original.getCause() != original) original = original.getCause();
                String reviewedMarker = candidate.failureMarker();
                String marker = original.getMessage() != null && original.getMessage().contains(reviewedMarker)
                        ? reviewedMarker : "";
                System.err.printf("Native linked initialization failed: %s %s%n",
                        original.getClass().getName(), marker);
                var details = new java.util.LinkedHashMap<String, Object>(Map.of(
                        "code", registrationUncertain ? "registration_uncertain" : "registration_failed",
                        "message", "Native linked initialization failed", "failureType", original.getClass().getSimpleName(),
                        candidate.callbackField(), observation));
                if (!marker.isEmpty()) details.put("nativeMessage", marker);
                if (candidate.reportsPartialInitialization()) {
                    details.put("registrationState", registrationUncertain ? "uncertain" : "disposed");
                    details.put("library", Map.of("campaignId", current.campaignId(), "assetKey", current.nativeAssetKey(),
                            "namespace", current.identity().namespace(), "version", current.identity().version(),
                            "sha256", current.identity().sha256()));
                }
                response = Map.of("id", id, "success", false, "error", details);
            } else if (closed) {
                // The IPC failure reply is suppressed during draining. Retain the native failure type.
                System.err.printf("Native registration failed before callback during shutdown: %s%n",
                        unwrapRegistrationFailure(failure).getClass().getName());
            }
        }
        if (!closed) reply.accept(response);
    }

    private static Throwable unwrapRegistrationFailure(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }

    private Map<String, Object> registrationError(String id, Throwable failure) {
        failure = unwrapRegistrationFailure(failure);
        var code = registrationUncertain ? "registration_uncertain" : "registration_failed";
        var message = failure.getMessage();
        // Preserve only our fixed native boundary diagnostics in IPC. Do not echo archive-controlled text.
        if (!Set.of("Native library namespace is already in use", "Native library context name is already in use",
                "Detached registration requires a callback-free archive").contains(message == null ? "" : message)) {
            message = "Native registration or disposal failed";
        }
        return Map.of("id", id, "success", false, "error", Map.of("code", code, "message", message,
                "failureType", failure.getClass().getSimpleName()));
    }

    private static List<String> namespaces(LibraryManager manager, LibraryType type)
            throws InterruptedException, java.util.concurrent.ExecutionException {
        return manager.getLibraries(type).stream().map(LibraryInfo::namespace).distinct().sorted().toList();
    }

    private void prepare(String id, OfflineLibraryPreparation owner, String campaignId,
                         Consumer<Map<String, Object>> reply) {
        String failureType = null;
        try {
            owner.prepare(authorization.source(), authorization.identity(), campaignId);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            failureType = failure.getClass().getSimpleName();
        } catch (IOException | RuntimeException failure) {
            failureType = failure.getClass().getSimpleName();
        }
        String failure = failureType;
        EventQueue.invokeLater(() -> {
            pending = false;
            if (closed) return;
            // Reference identity also fences a replacement that happens to reuse a campaign ID.
            if (preparation != owner) {
                reply.accept(error(id, "state_unavailable", "The source campaign was replaced during preparation"));
            } else if (failure != null) {
                reply.accept(failed(id, failure));
            } else {
                reply.accept(success(id, OfflineLibraryIpc.summary(owner.current())));
            }
        });
    }

    void invalidate() {
        requireEdt();
        if (registrationBusy()) throw new IllegalStateException("Native registration has not settled");
        if (registration != null) {
            try {
                registration.dispose();
                registration = null;
            } catch (RuntimeException failure) {
                registrationUncertain = true;
                throw failure;
            }
        }
        releasePreparation();
    }

    private void releasePreparation() {
        completedCallback = Map.of();
        if (preparation == null) return;
        preparation.revoke();
        preparation.close();
        preparation = null;
    }

    @Override
    public void close() throws Exception {
        TimeoutException deadline = null;
        try {
            var closing = new FutureTask<>(() -> {
                closed = true;
                return registrationDone;
            });
            EventQueue.invokeAndWait(closing);
            var settlement = closing.get();
            try {
                settlement.get(15, TimeUnit.SECONDS);
            } catch (TimeoutException failure) {
                deadline = failure;
                NativeAdapter.event("shutdown_incomplete", Map.of("reason", "registration_deadline_expired"));
                System.err.println("Shutdown deadline expired while native registration was outstanding");
                // A timeout leaves native work running. Keep its owners and logging alive until it
                // settles or the supervisor terminates this process.
                settlement.get();
            }
            EventQueue.invokeAndWait(this::invalidate);
        } finally {
            worker.shutdownNow();
        }
        if (!worker.awaitTermination(5, TimeUnit.SECONDS))
            throw new IllegalStateException("Campaign library preparation did not stop");
        if (deadline != null) throw deadline;
    }

    private static void requireEdt() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Expected native model dispatch thread");
    }

    private static Map<String, Object> success(String id, Object result) {
        return Map.of("id", id, "success", true, "result", result);
    }

    private static Map<String, Object> error(String id, String code, String message) {
        return Map.of("id", id, "success", false, "error", Map.of("code", code, "message", message));
    }

    private static Map<String, Object> failed(String id, String failureType) {
        return Map.of("id", id, "success", false, "error", Map.of("code", "preparation_failed",
                "message", "The reviewed archive could not be retrieved or prepared", "failureType", failureType));
    }
}
