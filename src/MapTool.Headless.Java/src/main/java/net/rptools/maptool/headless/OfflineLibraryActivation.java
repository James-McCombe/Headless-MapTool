// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.OfflineMemoryDataStore;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import org.graalvm.polyglot.Context;

/** Internal activation authority for a single, disposable offline JVM. No IPC entry point. */
public final class OfflineLibraryActivation {
    enum Outcome { INITIALIZED, FAILED, UNCERTAIN }

    record Result(boolean prepared, boolean registered, boolean initialized,
                  Outcome outcome, String phase, String failureType) {}

    private static volatile OfflineLibraryActivation active;
    private static final ThreadLocal<OfflineLibraryActivation> callback = new ThreadLocal<>();

    private final Campaign campaign;
    private final Zone map;
    private final OfflineLibraryPreparation preparation;
    private final OfflineLibraryPreparation.Identity reviewed;
    private final Object scriptMarkers;
    private final DataStore store = OfflineMemoryDataStore.create();
    private final CompletableFuture<Result> completion = new CompletableFuture<>();
    private AddOnLibrary library;
    private OfflineLibraryPreparation.Prepared prepared;
    private boolean admissionOpen;
    private boolean admissionUsed;
    private volatile boolean registered;
    private volatile boolean abandoned;
    private volatile String phase = "prepared";
    private RuntimeException callbackFailure;

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, Object scriptMarkers) {
        this.campaign = Objects.requireNonNull(campaign);
        this.map = Objects.requireNonNull(map);
        this.preparation = Objects.requireNonNull(preparation);
        this.reviewed = Objects.requireNonNull(reviewed);
        this.scriptMarkers = Objects.requireNonNull(scriptMarkers);
    }

    DataStore datastore() {
        return store;
    }

    void activate(String campaignId, OfflineLibraryPreparation.Identity identity) {
        requireEdt();
        if (active != null) throw new IllegalStateException("Offline activation already attempted");
        var candidate = preparation.current();
        if (!Boolean.getBoolean("maptool.stageOne") || !"offline".equals(System.getProperty("isolated.mode"))
                || candidate == null || !preparation.isActivationFixture(candidate)
                || !reviewed.equals(identity) || !reviewed.equals(candidate.identity())
                || !campaign.getId().toString().equals(campaignId) || !candidate.campaignId().equals(campaignId)
                || campaign.getZone(map.getId()) != map) {
            throw new IllegalArgumentException("Prepared identity is not authorized for this offline campaign and map");
        }
        prepared = candidate;
        library = candidate.library();
        active = this;
        admissionOpen = true;
        try {
            new LibraryManager().registerControlledAddOnLibrary(library, this::advance)
                    .whenComplete((ignored, failure) -> complete(failure));
        } catch (RuntimeException failure) {
            complete(failure);
        } finally {
            admissionOpen = false;
        }
    }

    private void advance(String next) {
        checkSession();
        if (callbackFailure != null) throw callbackFailure;
        phase = next;
        if ("sheets".equals(next)) {
            if (new LibraryManager().getLibrary(reviewed.namespace()).orElse(null) != library)
                throw new IllegalStateException("Native offline registration was not observed");
            registered = true;
        }
    }

    private void checkSession() {
        requireEdt();
        if (active != this || abandoned || preparation.current() != prepared
                || campaign.getZone(map.getId()) != map
                || !prepared.campaignId().equals(campaign.getId().toString()))
            throw new IllegalStateException("Offline activation authority expired");
    }

    private void complete(Throwable failure) {
        if (abandoned) return;
        if (failure == null && registered) {
            completion.complete(new Result(true, true, true, Outcome.INITIALIZED, "complete", ""));
            return;
        }
        if (failure == null) failure = new IllegalStateException("Activation completed without native registration");
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        System.err.printf("Offline activation failure phase=%s%n", phase);
        var causeToReport = failure;
        for (int depth = 0; causeToReport != null && depth < 4; depth++, causeToReport = causeToReport.getCause()) {
            System.err.println(causeToReport.getClass().getName());
            var frames = causeToReport.getStackTrace();
            for (int index = 0; index < Math.min(frames.length, 8); index++)
                System.err.println("  at " + frames[index]);
        }
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof InterruptedException) {
                abandoned = true;
                completion.complete(new Result(true, registered, false, Outcome.UNCERTAIN, phase,
                        cause.getClass().getSimpleName()));
                return;
            }
        }
        completion.complete(new Result(true, registered, false, Outcome.FAILED, phase,
                failure.getClass().getSimpleName()));
    }

    Result await(Duration timeout) throws InterruptedException, ExecutionException {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Cannot await activation on the EDT");
        try {
            return completion.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            abandoned = true;
            return new Result(true, registered, false, Outcome.UNCERTAIN, phase, "TimeoutException");
        } catch (InterruptedException failure) {
            abandoned = true;
            throw failure;
        }
    }

    static boolean verifyRegistration(AddOnLibrary library) {
        var session = active;
        if (session == null) return false;
        session.checkSession();
        if (session.library != library || !session.admissionOpen || session.admissionUsed)
            throw new IllegalStateException("Offline registration is not authorized");
        session.admissionUsed = true;
        return true;
    }

    static Runnable beginCallback(AddOnLibrary library) {
        var session = active;
        if (session == null) return null;
        session.checkSession();
        if (session.library != library || !session.registered || callback.get() != null)
            throw new IllegalStateException("Offline callback is not authorized");
        callback.set(session);
        return callback::remove;
    }

    public static DataStore selectStore(AddOnLibrary library) {
        var session = active;
        if (session == null) return null;
        if (session.library != library || session.abandoned)
            throw new IllegalStateException("Offline datastore access is outside the authorized library");
        return session.store;
    }

    public static boolean inCallback() {
        return callback.get() != null;
    }

    public static void bindScriptMarkers(AddOnLibrary library, Context context) {
        var session = active;
        if (session == null) return;
        session.checkSession();
        if (!session.registered || session.library != library)
            throw new IllegalStateException("Offline JavaScript context is not authorized");
        context.getBindings("js").putMember("Markers", session.scriptMarkers);
    }

    static OfflineLibraryActivation callbackSession() {
        return callback.get();
    }

    void requireMarkerAccess(AddOnLibrary target, String key) {
        checkSession();
        if (callback.get() != this || target != library || !"order".equals(key)) {
            callbackFailure = new IllegalStateException("Offline callback write is outside the reviewed marker");
            throw callbackFailure;
        }
    }

    AddOnLibrary callbackLibrary() {
        checkSession();
        if (callback.get() != this) throw new IllegalStateException("No authorized callback");
        return library;
    }

    void recordCallbackFailure(Throwable error) {
        callbackFailure = new IllegalStateException("Offline marker write failed", error);
    }

    private static void requireEdt() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Offline lifecycle must run on the EDT");
    }
}
