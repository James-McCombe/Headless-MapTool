// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocation;
import net.rptools.maptool.client.ui.htmlframe.HTMLContent;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.MemoryDataStore;
import net.rptools.maptool.model.gamedata.OfflineMemoryDataStore;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.parser.ParserException;
import org.graalvm.polyglot.Context;

/** Native activation and disposal authority for a single, disposable offline JVM. */
public final class OfflineLibraryActivation {
    enum Outcome { INITIALIZED, FAILED, CANCELLED, UNCERTAIN }
    enum Lifecycle { PREPARED, ACTIVATING, INITIALIZED, FAILED, CANCELLING, DISPOSING, DISPOSED, UNCERTAIN }

    record Disposal(Lifecycle state, String failureType) {}

    record Snapshot(Lifecycle lifecycle, boolean registered, String phase) {}

    Snapshot snapshot() {
        return new Snapshot(lifecycle.get(), registered, phase);
    }

    Result completedResult() {
        return completion.getNow(null);
    }

    private static boolean cancellable(Lifecycle state) {
        return switch (state) {
            case PREPARED, ACTIVATING, INITIALIZED, FAILED -> true;
            default -> false;
        };
    }

    record Result(boolean prepared, boolean registered, boolean initialized,
                  Outcome outcome, String phase, String failureType) {}

    private static volatile OfflineLibraryActivation active;
    private static volatile WeakReference<AddOnLibrary> disposedLibrary = new WeakReference<>(null);
    private static boolean admissionSpent; // Only the EDT can admit a session.
    private static final ThreadLocal<OfflineLibraryActivation> callback = new ThreadLocal<>();

    private Campaign campaign;
    private Zone map;
    private OfflineLibraryPreparation preparation;
    private final OfflineLibraryPreparation.Identity reviewed;
    private Object scriptMarkers;
    private ScopedInitializationScripts scopedScripts;
    private OfflineDeferredExecution deferred;
    private MapRename mapRename;
    private OfflineMacroTables macroTables;
    private OfflineBulkInitialization bulk;
    private OfflineMapReads mapReads;
    private Scenario scenario;
    private Consumer<Result> beforeFailureCleanup;
    private boolean renameSpent;
    private NativePresentation.Capture presentation;
    private final MemoryDataStore store = OfflineMemoryDataStore.create();
    private final CompletableFuture<Result> completion = new CompletableFuture<>();
    private final AtomicReference<Lifecycle> lifecycle = new AtomicReference<>(Lifecycle.PREPARED);
    private final AtomicBoolean disposalScheduled = new AtomicBoolean();
    private final CompletableFuture<Disposal> disposal = new CompletableFuture<>();
    private Context scriptContext;
    private String scriptContextName;
    private AddOnLibrary library;
    private OfflineLibraryPreparation.Prepared prepared;
    private boolean admissionOpen;
    private boolean admissionUsed;
    private volatile boolean registered;
    private volatile String phase = "prepared";
    private RuntimeException callbackFailure;

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, Object scriptMarkers) {
        this.campaign = Objects.requireNonNull(campaign);
        this.map = Objects.requireNonNull(map);
        this.preparation = Objects.requireNonNull(preparation);
        this.reviewed = Objects.requireNonNull(reviewed);
        this.scriptMarkers = scriptMarkers;
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed,
                             ScopedInitializationScripts.Effects effects, Duration budget) {
        this(campaign, map, preparation, reviewed, null);
        scopedScripts = new ScopedInitializationScripts(this, Objects.requireNonNull(effects), budget);
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed,
                             ScopedInitializationScripts.Effects effects, Duration budget,
                             Set<? extends OfflineDeferredExecution.Request> required,
                             java.util.function.Consumer<OfflineDeferredExecution.Event> observer) {
        this(campaign, map, preparation, reviewed, effects, budget);
        deferred = new OfflineDeferredExecution(this, required, observer);
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, ScopedInitializationScripts.Effects effects,
                             Duration budget, OfflineBulkInitialization.Plan plan) {
        this(campaign, map, preparation, reviewed, effects, budget);
        if (!plan.orderedWrites().isEmpty())
            throw new IllegalArgumentException("Ordered datastore effects require a reviewed scenario");
        bulk = new OfflineBulkInitialization(this, plan);
    }

    OfflineBulkInitialization bulk() { return bulk; }

    void requireNoCallbackFailure() throws ParserException {
        if (callbackFailure != null) throw new ParserException(callbackFailure);
    }

    record Scenario(OfflineLibraryPreparation.Prepared target, GUID zoneId, Duration executionLimit,
                    Duration cleanupLimit, ScopedInitializationScripts.Effects scripts,
                    OfflineBulkInitialization.Plan datastore, MapRename rename,
                    List<OfflineMacroTables.Rule> macros, Set<NativePresentation.Rule> presentations,
                    Set<? extends OfflineDeferredExecution.Request> deferred, OfflineMapReads.Plan mapReads) {
        Scenario(OfflineLibraryPreparation.Prepared target, GUID zoneId, Duration executionLimit,
                 Duration cleanupLimit, ScopedInitializationScripts.Effects scripts,
                 OfflineBulkInitialization.Plan datastore, MapRename rename,
                 List<OfflineMacroTables.Rule> macros, Set<NativePresentation.Rule> presentations,
                 Set<? extends OfflineDeferredExecution.Request> deferred) {
            this(target, zoneId, executionLimit, cleanupLimit, scripts, datastore, rename,
                    macros, presentations, deferred, null);
        }

        Scenario {
            Objects.requireNonNull(target);
            Objects.requireNonNull(zoneId);
            Objects.requireNonNull(scripts);
            if (executionLimit.isNegative() || executionLimit.isZero()
                    || cleanupLimit.isNegative() || cleanupLimit.isZero())
                throw new IllegalArgumentException("Scenario limits must be positive");
            macros = List.copyOf(macros);
            presentations = Set.copyOf(presentations);
            deferred = Set.copyOf(deferred);
        }
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             Scenario scenario, Consumer<Result> beforeFailureCleanup) {
        this(campaign, map, preparation, scenario.target().identity(), scenario.scripts(), scenario.executionLimit());
        this.scenario = scenario;
        this.beforeFailureCleanup = beforeFailureCleanup;
        if (scenario.datastore() != null) bulk = new OfflineBulkInitialization(this, scenario.datastore());
        if (scenario.mapReads() != null) mapReads = new OfflineMapReads(this, scenario.mapReads());
        mapRename = scenario.rename();
        if (!scenario.macros().isEmpty()) macroTables = new OfflineMacroTables(this, scenario.macros(), null);
        if (!scenario.presentations().isEmpty()) presentation = new NativePresentation.Capture(scenario.presentations());
        if (!scenario.deferred().isEmpty()) deferred = new OfflineDeferredExecution(this, scenario.deferred(), null);
    }

    OfflineLibraryPreparation.Prepared scenarioTarget() { return scenario == null ? null : scenario.target(); }

    OfflineMapReads mapReads() { return mapReads; }

    Campaign callbackReadCampaign() {
        callbackLibrary();
        return campaign;
    }

    Zone callbackReadZone() {
        callbackLibrary();
        return map;
    }

    record MapRename(GUID zoneId, String destination) {
        MapRename {
            Objects.requireNonNull(zoneId);
            Objects.requireNonNull(destination);
        }
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed,
                             ScopedInitializationScripts.Effects effects, Duration budget, MapRename rename) {
        this(campaign, map, preparation, reviewed, effects, budget);
        mapRename = Objects.requireNonNull(rename);
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, ScopedInitializationScripts.Effects effects,
                             Duration budget, List<OfflineMacroTables.Rule> rules,
                             Consumer<OfflineMacroTables.Observation> observer) {
        this(campaign, map, preparation, reviewed, effects, budget);
        macroTables = new OfflineMacroTables(this, rules, observer);
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, ScopedInitializationScripts.Effects effects,
                             Duration budget, Set<NativePresentation.Rule> presentations) {
        this(campaign, map, preparation, reviewed, effects, budget);
        presentation = new NativePresentation.Capture(presentations);
    }

    OfflineLibraryActivation(Campaign campaign, Zone map, OfflineLibraryPreparation preparation,
                             OfflineLibraryPreparation.Identity reviewed, ScopedInitializationScripts.Effects effects,
                             Duration budget, Set<NativePresentation.Rule> presentations,
                             Set<? extends OfflineDeferredExecution.Request> required,
                             Consumer<OfflineDeferredExecution.Event> observer) {
        this(campaign, map, preparation, reviewed, effects, budget, required, observer);
        presentation = new NativePresentation.Capture(presentations);
    }

    List<OfflineDeferredExecution.Event> deferredEvents() {
        return deferred == null ? List.of() : deferred.events();
    }

    List<NativePresentation.Captured> presentations() {
        return presentation == null ? List.of() : presentation.snapshot();
    }

    void capturePresentation(String name, String kind, boolean html5, boolean input, HTMLContent content,
                             NativePresentation.Options options, MapToolMacroContext macro, Token token)
            throws ParserException {
        try {
            callbackLibrary();
            if (callbackFailure != null) throw new ParserException(callbackFailure);
            if (presentation == null)
                throw new ParserException("Offline presentation requires reviewed authority");
            boolean frame = "FRAME".equals(kind) && options instanceof NativePresentation.FrameOptions;
            boolean overlay = "OVERLAY".equals(kind) && options instanceof NativePresentation.OverlayOptions;
            if (!(frame || overlay) || !html5 || input || content.isUrl() || macro == null)
                throw new ParserException("Only inline, non-input frame5 or overlay presentation is authorized");
            presentation.show(prepared.campaignId(), map.getId().toString(), reviewed,
                    phase, name, options, content, macro, token);
        } catch (ParserException | RuntimeException failure) {
            recordCallbackFailure(failure);
            throw failure;
        }
    }

    public static Campaign callbackMacroCampaign() {
        return callbackCampaign();
    }

    public static Consumer<MacroButtonProperties> authorizeMacroCreate(boolean gm, JsonObject properties)
            throws ParserException {
        return requireMacroTables().authorizeCreate(gm, properties);
    }

    public static Runnable authorizeMacroUpdate(boolean gm, MacroButtonProperties target, JsonObject properties)
            throws ParserException {
        return requireMacroTables().authorizeUpdate(gm, target, properties);
    }

    public static ParserException denyOfflineMacroMutation(String message) {
        var owner = callback.get();
        return owner == null ? new ParserException(message) : owner.denyMacroTableEffect(message);
    }

    ParserException denyMacroTableEffect(String message) {
        var failure = new IllegalStateException(message);
        retainScriptDenial(failure);
        return new ParserException(failure);
    }

    private static OfflineMacroTables requireMacroTables() throws ParserException {
        var owner = callback.get();
        if (owner == null) throw new ParserException("Macro-table writes require an offline initialization callback");
        owner.callbackLibrary();
        if (owner.callbackFailure != null) throw new ParserException(owner.callbackFailure);
        if (owner.macroTables == null) throw owner.denyMacroTableEffect("Offline macro-table grant missing");
        return owner.macroTables;
    }

    static Campaign callbackCampaign() {
        var session = callback.get();
        if (session == null) return null;
        session.callbackLibrary();
        return session.campaign;
    }

    public static String renameScopedMap(Zone zone, String destination) throws ParserException {
        var owner = callback.get();
        if (owner == null) throw new ParserException("Offline map rename requires an initialization callback");
        owner.callbackLibrary();
        if (owner.callbackFailure != null) throw new ParserException(owner.callbackFailure);
        var permission = owner.mapRename;
        if (permission == null || owner.renameSpent || zone != owner.map
                || !permission.zoneId().equals(zone.getId()) || !permission.destination().equals(destination)) {
            var failure = new IllegalStateException("Offline map rename is outside the reviewed effect or already used");
            owner.retainScriptDenial(failure);
            throw new ParserException(failure);
        }
        owner.renameSpent = true;
        zone.setName(destination);
        return zone.getName();
    }

    void deferFunction(String name, java.util.List<Object> arguments, boolean defer,
                       java.util.Collection<String> targets, NativeDispatch.LocalFunction invoke) {
        if (deferred == null) throw rejectDeferred("Deferred local execution requires an explicit grant");
        deferred.enqueue(name, arguments, defer, targets, invoke);
    }

    void dispatchLink(String link, String target, String arguments, boolean defer,
                      java.util.Collection<String> recipients, NativeDispatch.LocalLink invoke) throws ParserException {
        if (deferred == null) throw rejectDeferred("Local macro-link execution requires an explicit grant");
        try {
            callbackLibrary();
            if (callbackFailure != null) throw callbackFailure;
            deferred.dispatchLink(link, target, arguments, defer, recipients, invoke);
        } catch (ParserException | RuntimeException failure) {
            recordCallbackFailure(failure);
            throw failure;
        }
    }

    boolean ownsLinkMacro(String name) {
        var location = MacroLocation.parseMacroName(name, null, null);
        return location.getSource() == MacroLocation.MacroSource.library
                && reviewed.namespace().equalsIgnoreCase(location.getLocation())
                && prepared.storedMacros().contains(location.getName())
                && new LibraryManager().getLibrary(reviewed.namespace()).orElse(null) == library;
    }

    IllegalStateException rejectDeferred(String message) {
        return rejectDeferred(message, null);
    }

    IllegalStateException rejectDeferred(String message, Throwable cause) {
        var failure = new IllegalStateException(message, cause);
        retainScriptDenial(failure);
        return failure;
    }

    Runnable beginDeferredCallback(String originPhase) {
        checkSession();
        if (!phase.equals(originPhase)) throw rejectDeferred("Deferred local callback phase changed");
        if (callbackFailure != null) throw callbackFailure;
        if (new LibraryManager().getLibrary(reviewed.namespace()).orElse(null) != library)
            throw rejectDeferred("Deferred local library ownership changed");
        return beginCallback(library);
    }

    void checkDeferredResult() {
        scopedScripts.checkDeadline();
        if (callbackFailure != null) throw callbackFailure;
    }

    ScopedInitializationScripts scopedScripts() {
        return scopedScripts;
    }

    void retainScriptDenial(RuntimeException failure) {
        if (callbackFailure == null) callbackFailure = failure;
    }

    DataStore datastore() {
        return store;
    }

    void activate(String campaignId, OfflineLibraryPreparation.Identity identity) {
        activate(campaignId, identity, false);
    }

    /** Internal admission for the single, fully bound qualification of the reviewed framework. */
    void activateReviewedFramework(String campaignId) {
        requireEdt();
        var target = preparation.current();
        if (target == null || scenario == null || scenario.target() != target
                || !OfflineLibraryPreparation.REVIEWED_FRAMEWORK.equals(target.identity())
                || !ScopedInitializationScripts.PF2E_REST_REGISTRATION.assetKey().equals(target.nativeAssetKey())
                || !ScopedInitializationScripts.PF2E_REST_REGISTRATION.equals(scenario.scripts().registrationOnly())
                || scenario.datastore() == null || scenario.datastore().resources().size() != 55
                || scenario.datastore().readOrder().size() != 55
                || scenario.datastore().maxResourceBytes() != 114_334_336L
                || scenario.datastore().orderedWrites().size() != 48 || scenario.datastore().maxWrites() != 48
                || scenario.datastore().maxValueBytes() != 34_000_000
                || scenario.datastore().maxWriteBytes() > 120_000_000L
                || scenario.rename() == null || !scenario.rename().zoneId().equals(map.getId())
                || !scenario.rename().destination().equals("Player Characters")
                || scenario.macros().size() != 51 || scenario.presentations().size() != 3
                || scenario.deferred().size() != 4 || scenario.mapReads() == null
                || !scenario.executionLimit().equals(Duration.ofSeconds(23))
                || !scenario.cleanupLimit().equals(Duration.ofSeconds(5)))
            throw new IllegalArgumentException("Reviewed framework requires the complete offline qualification scenario");
        activate(campaignId, target.identity(), true);
    }

    private void activate(String campaignId, OfflineLibraryPreparation.Identity identity, boolean reviewedFramework) {
        requireEdt();
        if (admissionSpent || lifecycle.get() != Lifecycle.PREPARED)
            throw new IllegalStateException("Offline activation already attempted or closed");
        var candidate = preparation.current();
        if (!Boolean.getBoolean("maptool.stageOne") || candidate == null
                || (!reviewedFramework && !preparation.isActivationFixture(candidate))
                || (scopedScripts != null && scopedScripts.linked() && scenario == null)
                || (scenario != null && (scenario.target() != candidate || !scenario.zoneId().equals(map.getId())))
                || !reviewed.equals(identity) || !reviewed.equals(candidate.identity())
                || !campaign.getId().toString().equals(campaignId) || !candidate.campaignId().equals(campaignId)
                || campaign.getZone(map.getId()) != map) {
            throw new IllegalArgumentException("Prepared identity is not authorized for this offline campaign and map");
        }
        if (scopedScripts != null) scopedScripts.checkDeadline();
        if (!lifecycle.compareAndSet(Lifecycle.PREPARED, Lifecycle.ACTIVATING))
            throw new IllegalStateException("Offline activation was cancelled before admission");
        admissionSpent = true;
        prepared = candidate;
        library = candidate.library();
        active = this;
        admissionOpen = true;
        try {
            new LibraryManager().registerControlledAddOnLibrary(library, this::advance)
                    .whenComplete((ignored, failure) -> finishNative(failure));
        } catch (RuntimeException failure) {
            finishNative(failure);
        } finally {
            admissionOpen = false;
        }
    }

    void failAdmission(RuntimeException failure) {
        complete(failure);
    }

    private void advance(String next) {
        checkSession();
        if (callbackFailure != null) throw callbackFailure;
        phase = next;
        if ("sheets".equals(next)) {
            if (new LibraryManager().getLibrary(reviewed.namespace()).orElse(null) != library)
                throw new IllegalStateException("Native offline registration was not observed");
        }
    }

    /** Record native insertion even if shutdown raced with the next initialization phase. */
    public static void recordRegistration(AddOnLibrary library) {
        var session = active;
        if (session != null && session.library == library) session.registered = true;
    }

    private void checkSession() {
        requireEdt();
        if (lifecycle.get() != Lifecycle.ACTIVATING)
            throw new CancellationException("Offline activation authority revoked");
        if (active != this || preparation.current() != prepared
                || campaign.getZone(map.getId()) != map
                || !prepared.campaignId().equals(campaign.getId().toString()))
            throw new IllegalStateException("Offline activation authority expired");
        if (scopedScripts != null) scopedScripts.checkDeadline();
        if (scenario != null && callbackFailure != null) throw callbackFailure;
    }

    private void finishNative(Throwable failure) {
        if (deferred == null) complete(failure);
        else deferred.nativeFinished(failure);
    }

    void complete(Throwable failure) {
        if (failure == null && scopedScripts != null) failure = callbackFailure;
        if (failure == null && scopedScripts != null) {
            try {
                scopedScripts.checkDeadline();
            } catch (java.util.concurrent.CompletionException expired) {
                failure = expired;
            }
        }
        if (failure == null && scopedScripts != null) {
            try {
                scopedScripts.requireLinkedCompletion();
                if (mapReads != null) mapReads.requireComplete();
            } catch (IllegalStateException incomplete) {
                failure = incomplete;
            }
        }
        if (failure == null && bulk != null) {
            try {
                bulk.requireComplete();
            } catch (ParserException incomplete) {
                failure = incomplete;
            }
        }
        if (failure == null && scenario != null
                && ((presentation != null && !presentation.allRequiredShown())
                    || (mapRename != null && !renameSpent)
                    || (macroTables != null && !macroTables.allRequiredApplied()))) {
            failure = new IllegalStateException("Required scenario effects are incomplete");
        }
        if (failure == null && registered) {
            if (lifecycle.compareAndSet(Lifecycle.ACTIVATING, Lifecycle.INITIALIZED)) {
                completion.complete(new Result(true, true, true, Outcome.INITIALIZED, "complete", ""));
                return;
            }
            failure = new CancellationException("Offline activation completion fenced");
        }
        if (failure == null) failure = new IllegalStateException("Activation completed without native registration");
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        if (failure instanceof CancellationException && lifecycle.get() != Lifecycle.ACTIVATING) {
            finishFailedScenario(new Result(true, registered, false, Outcome.CANCELLED, phase, ""));
            return;
        }
        System.err.printf("Offline activation failure phase=%s%n", phase);
        Throwable policyDenial = scopedScripts == null ? null : scopedScripts.linkedDenial();
        if (policyDenial == null && mapReads != null) policyDenial = mapReads.denial();
        if (policyDenial == null && bulk != null) policyDenial = bulk.denial();
        if (policyDenial != null) {
            System.err.println(policyDenial);
            var origin = policyDenial.getStackTrace();
            for (int index = 0; index < Math.min(6, origin.length); index++)
                System.err.println("  at " + origin[index]);
        }
        var causeToReport = failure;
        for (int depth = 0; causeToReport != null && depth < 4; depth++, causeToReport = causeToReport.getCause()) {
            System.err.println(causeToReport.getClass().getName());
            var frames = causeToReport.getStackTrace();
            for (int index = 0; index < Math.min(frames.length, 8); index++)
                System.err.println("  at " + frames[index]);
        }
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof InterruptedException
                    || cause instanceof OfflineDeferredExecution.Uncertain) {
                lifecycle.set(Lifecycle.UNCERTAIN);
                if (scenario != null) {
                    preparation.revoke();
                    scheduleDisposal();
                }
                completion.complete(new Result(true, registered, false, Outcome.UNCERTAIN, phase,
                        cause.getClass().getSimpleName()));
                return;
            }
        }
        lifecycle.compareAndSet(Lifecycle.ACTIVATING, Lifecycle.FAILED);
        finishFailedScenario(new Result(true, registered, false, Outcome.FAILED, phase,
                failure.getClass().getSimpleName()));
    }

    private void finishFailedScenario(Result result) {
        if (scenario == null) {
            completion.complete(result);
            return;
        }
        // Revoke before collecting host-side evidence. Script authority cannot be reissued.
        requestShutdown();
        startScenarioCleanupLimit(scenario.cleanupLimit());
        var observer = beforeFailureCleanup;
        beforeFailureCleanup = null;
        try {
            if (observer != null) observer.accept(result);
        } finally {
            scheduleDisposal();
            completion.complete(result);
        }
    }

    Result await(Duration timeout) throws InterruptedException, ExecutionException {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Cannot await activation on the EDT");
        try {
            return completion.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            lifecycle.set(Lifecycle.UNCERTAIN);
            return new Result(true, registered, false, Outcome.UNCERTAIN, phase, "TimeoutException");
        } catch (InterruptedException failure) {
            lifecycle.set(Lifecycle.UNCERTAIN);
            throw failure;
        }
    }

    void requestShutdown() {
        var ownedPreparation = preparation;
        var previous = lifecycle.getAndUpdate(state -> cancellable(state) ? Lifecycle.CANCELLING : state);
        if (presentation != null) presentation.clear();
        if (cancellable(previous)) {
            ownedPreparation.revoke();
            if (previous == Lifecycle.PREPARED)
                completion.complete(new Result(false, false, false, Outcome.CANCELLED, phase, ""));
        }
    }

    private void startScenarioCleanupLimit(Duration limit) {
        CompletableFuture.delayedExecutor(limit.toNanos(), TimeUnit.NANOSECONDS).execute(() -> {
            if (disposal.isDone()) return;
            lifecycle.getAndUpdate(state -> state == Lifecycle.DISPOSED ? state : Lifecycle.UNCERTAIN);
            if (lifecycle.get() == Lifecycle.UNCERTAIN)
                disposal.complete(new Disposal(Lifecycle.UNCERTAIN, "ScenarioCleanupTimeout"));
        });
    }

    private void scheduleDisposal() {
        if (disposalScheduled.compareAndSet(false, true)) {
            completion.thenAccept(result -> {
                if (result.outcome() == Outcome.UNCERTAIN || lifecycle.get() == Lifecycle.UNCERTAIN) {
                    disposal.complete(new Disposal(Lifecycle.UNCERTAIN, result.failureType()));
                } else {
                    EventQueue.invokeLater(this::disposeOnEdt);
                }
            });
        }
    }

    Disposal awaitScenarioCleanup(Duration timeout) throws InterruptedException, ExecutionException, TimeoutException {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Cannot drain offline work on the EDT");
        return disposal.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    Disposal dispose(Duration timeout) throws InterruptedException, ExecutionException {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Cannot drain offline work on the EDT");
        requestShutdown();
        scheduleDisposal();
        var contract = scenario;
        long deadline = contract == null ? timeout.toNanos()
                : Math.min(timeout.toNanos(), contract.cleanupLimit().toNanos());
        try {
            return disposal.get(deadline, TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            lifecycle.getAndUpdate(state -> state == Lifecycle.DISPOSED ? state : Lifecycle.UNCERTAIN);
            disposal.complete(new Disposal(Lifecycle.UNCERTAIN, "TimeoutException"));
            return disposal.join();
        } catch (InterruptedException failure) {
            lifecycle.getAndUpdate(state -> state == Lifecycle.DISPOSED ? state : Lifecycle.UNCERTAIN);
            disposal.complete(new Disposal(Lifecycle.UNCERTAIN, "InterruptedException"));
            throw failure;
        }
    }

    private void disposeOnEdt() {
        if (!lifecycle.compareAndSet(Lifecycle.CANCELLING, Lifecycle.DISPOSING)) return;
        try {
            if (scriptContext != null && !JSScriptEngine.ownsAddOnContext(scriptContextName, scriptContext))
                throw new IllegalStateException("Native add-on context ownership changed");
            if (scopedScripts != null) scopedScripts.dispose();
            if (registered) {
                var registry = new LibraryManager();
                if (registry.getLibrary(reviewed.namespace()).orElse(null) != library)
                    throw new IllegalStateException("Native registry ownership changed");
                registry.deregisterAddOnLibrary(reviewed.namespace());
                if (registry.addOnLibraryExists(reviewed.namespace()))
                    throw new IllegalStateException("Offline library remained in the registry");
            }
            if (scriptContext != null) {
                scriptContext.getBindings("js").removeMember("Markers");
                scriptContext.close();
                scriptContext = null;
                scriptContextName = null;
            }
            if (library != null)
                OfflineMemoryDataStore.disposeNamespace(store, "addon:", reviewed.namespace().toLowerCase(Locale.ROOT));
            preparation.close();
            if (library != null) disposedLibrary = new WeakReference<>(library);
            if (active == this) active = null;
            library = null;
            prepared = null;
            campaign = null;
            map = null;
            preparation = null;
            scriptMarkers = null;
            scopedScripts = null;
            deferred = null;
            mapRename = null;
            macroTables = null;
            scenario = null;
            beforeFailureCleanup = null;
            if (lifecycle.compareAndSet(Lifecycle.DISPOSING, Lifecycle.DISPOSED))
                disposal.complete(new Disposal(Lifecycle.DISPOSED, ""));
        } catch (RuntimeException | net.rptools.parser.ParserException failure) {
            System.err.printf("Offline disposal failed: %s%n", failure.getClass().getName());
            for (int i = 0; i < Math.min(8, failure.getStackTrace().length); i++)
                System.err.println("  at " + failure.getStackTrace()[i]);
            lifecycle.set(Lifecycle.UNCERTAIN);
            disposal.complete(new Disposal(Lifecycle.UNCERTAIN, failure.getClass().getSimpleName()));
        }
    }

    Context ownedScriptContext() {
        requireEdt();
        return scriptContext;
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
        Runnable restore = session.scopedScripts != null && session.scopedScripts.linked()
                ? net.rptools.maptool.client.functions.MacroJavaScriptBridge.getInstance().isolateLinkedCallback()
                : () -> {};
        callback.set(session);
        String phase = session.phase;
        return () -> {
            restore.run();
            callback.remove();
            if (session.deferred != null) session.deferred.parentReturned(phase);
        };
    }

    public static DataStore selectStore(AddOnLibrary library) {
        var session = active;
        if (session == null) {
            if (disposedLibrary.get() == library)
                throw new IllegalStateException("Offline library was disposed");
            return null;
        }
        var state = session.lifecycle.get();
        if (session.library != library || (state != Lifecycle.ACTIVATING && state != Lifecycle.INITIALIZED))
            throw new IllegalStateException("Offline datastore access is outside the authorized library");
        return session.store;
    }

    public static boolean inCallback() {
        return callback.get() != null;
    }

    static boolean initializedOnEdt() {
        var session = active;
        return session != null && EventQueue.isDispatchThread()
                && session.lifecycle.get() == Lifecycle.INITIALIZED;
    }

    public static void checkScriptContext(AddOnLibrary library, String name) {
        var session = active;
        if (session == null) return;
        session.checkSession();
        if (session.library != library || session.scriptContextName != null
                || JSScriptEngine.hasContext(name) || JSScriptEngine.hasAddOnContext(name))
            throw new IllegalStateException("Offline JavaScript context name is unavailable");
        session.scriptContextName = name;
    }

    public static void bindScriptMarkers(AddOnLibrary library, Context context) {
        var session = active;
        if (session == null) return;
        // Retain ownership even if shutdown arrived while the engine was constructing the context.
        if (!session.registered || session.library != library || session.scriptContextName == null
                || !JSScriptEngine.ownsAddOnContext(session.scriptContextName, context))
            throw new IllegalStateException("Offline JavaScript context is not authorized");
        session.scriptContext = context;
        session.checkSession();
        if (session.scriptMarkers != null) context.getBindings("js").putMember("Markers", session.scriptMarkers);
    }

    static OfflineLibraryActivation callbackSession() {
        return callback.get();
    }

    void requireMarkerAccess(AddOnLibrary target, String key) {
        checkSession();
        if (scopedScripts != null || callback.get() != this || target != library || !"order".equals(key)) {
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
        if (callbackFailure == null)
            callbackFailure = new IllegalStateException("Offline script effect failed", error);
    }

    private static void requireEdt() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Offline lifecycle must run on the EDT");
    }
}
