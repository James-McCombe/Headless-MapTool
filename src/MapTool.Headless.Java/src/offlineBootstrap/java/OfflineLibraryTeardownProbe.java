// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.awt.Window;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.library.AddOnsAddedEvent;
import net.rptools.maptool.model.library.AddOnsRemovedEvent;
import net.rptools.maptool.model.library.LibraryManager;
import org.graalvm.polyglot.Context;

/** Guarded assertions for cancellation and teardown of the same reviewed marker fixture. */
public final class OfflineLibraryTeardownProbe {
    private static final String TYPE = "addon:";
    private static final String NAMESPACE = "org.headless.activation";
    private static final String UNRELATED = "org.headless.unrelated";
    private static final String ORDER = "order";
    private static final String FIRST = "first-js";
    private static final Duration DRAIN = Duration.ofSeconds(8);

    public static final class Events {
        private int added;
        private int removed;

        @Subscribe public void added(AddOnsAddedEvent event) {
            if (event.addOns().stream().anyMatch(info -> info.namespace().equals(NAMESPACE))) added++;
        }

        @Subscribe public void removed(AddOnsRemovedEvent event) {
            if (event.addOns().stream().anyMatch(info -> info.namespace().equals(NAMESPACE))) removed++;
        }
    }

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 4 && Set.of("before", "during", "after", "failure", "timeout", "alpha", "beta").contains(args[0]),
                    "Unknown teardown case");
            run(args[0], Path.of(args[1]),
                    new OfflineLibraryPreparation.Identity(args[2], NAMESPACE, "1.0.0"), args[3]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            if (!reportGuard()) exit = 1;
        }
        System.exit(exit);
    }

    private static boolean reportGuard() {
        IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
        IsolatedNetworkGuard.reportProtectedWrites(System.err);
        int network = IsolatedNetworkGuard.offlineNetworkChecks();
        int writes = IsolatedNetworkGuard.offlineProtectedWrites();
        System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n", network, writes);
        return network == 0 && writes == 0;
    }

    private static void run(String scenario, Path archive, OfflineLibraryPreparation.Identity identity,
                            String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            boolean isolatedPeer = scenario.equals("alpha") || scenario.equals("beta");
            boolean success = scenario.equals("after") || isolatedPeer;
            var campaign = OfflineBootstrap.createCampaign(data);
            var map = edt(() -> campaign.getZones().getFirst());
            var before = edt(campaign::toDto);
            var campaignId = campaign.getId().toString();
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var markerEntries = new AtomicInteger();
            var lateWriteRejected = new AtomicBoolean();
            var marker = new OfflineLibraryActivationProbe.MarkerApi(scenario,
                    session -> afterFirstMarker(scenario, session, started, release, markerEntries, lateWriteRejected));
            var activation = new OfflineLibraryActivation(campaign, map, preparation, identity, marker);
            marker.attach(activation);
            var store = activation.datastore();
            await(store.createNamespace(TYPE, UNRELATED));
            await(store.setStringProperty(TYPE, UNRELATED, ORDER, "preserved"));
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(prepared.nativeAssetKey().equals(assetKey), "Wrong reviewed asset");
            var events = new Events();
            var bus = new MapToolEventBus().getMainEventBus();
            var unrelated = edt(() -> {
                bus.register(events);
                return success
                        ? JSScriptEngine.registerContext("headless-unrelated", true, true).context() : null;
            });
            Context owned = null;
            try {
                edt(() -> {
                    activation.activate(campaignId, identity);
                    if (scenario.equals("before")) activation.requestShutdown();
                    rejects(IllegalStateException.class, () -> activation.activate(campaignId, identity));
                    return null;
                });
                if (scenario.equals("during") || scenario.equals("timeout")) {
                    require(started.await(8, TimeUnit.SECONDS), "First callback did not start");
                    require(await(store.getProperty(TYPE, NAMESPACE, ORDER)).asString().equals(FIRST),
                            "Expected one in-flight callback marker");
                    activation.requestShutdown();
                    if (scenario.equals("timeout")) {
                        var timed = activation.dispose(Duration.ofMillis(100));
                        require(timed.state() == OfflineLibraryActivation.Lifecycle.UNCERTAIN
                                && timed.failureType().equals("TimeoutException"), "Expected uncertain drain");
                        require(reportGuard(), "Unexpected guarded I/O");
                        System.out.println("TIMEOUT uncertain first-js retained; waiting for owned-process deadline");
                        // Test double stays pending past the supervisor's deadline.
                        if (!release.await(40, TimeUnit.SECONDS)) throw new AssertionError("Supervisor deadline missed");
                        return;
                    }
                    var pending = CompletableFuture.supplyAsync(() -> dispose(activation));
                    try {
                        pending.get(150, TimeUnit.MILLISECONDS);
                        throw new AssertionError("Disposal completed while the callback was running");
                    } catch (TimeoutException expected) {
                        // The normal drain is still waiting. Release the controlled callback below.
                    } finally {
                        release.countDown();
                    }
                    require(await(pending).state() == OfflineLibraryActivation.Lifecycle.DISPOSED,
                            "Running callback did not drain and dispose");
                    require(lateWriteRejected.get(), "Callback write fence did not reject a late write");
                } else if (!scenario.equals("before")) {
                    var initialized = activation.await(DRAIN);
                    require(initialized.outcome() == (scenario.equals("failure")
                            ? OfflineLibraryActivation.Outcome.FAILED : OfflineLibraryActivation.Outcome.INITIALIZED),
                            "Wrong initialization outcome " + initialized);
                    require(initialized.registered() && initialized.initialized() != scenario.equals("failure"),
                            "Native registration and completion state mismatch");
                    if (scenario.equals("failure")) {
                        require(initialized.phase().equals("onInit JavaScript")
                                && initialized.failureType().equals("PolyglotException"), "Wrong callback failure");
                    }
                    String expected = scenario.equals("failure") ? "first-js|first-mts|init-js"
                            : "first-js|first-mts|init-js|init-mts";
                    require(await(store.getProperty(TYPE, NAMESPACE, ORDER)).asString().equals(expected),
                            "Wrong callback order before disposal");
                    owned = edt(activation::ownedScriptContext);
                    require(owned != null, "No owned Graal context");
                    if (isolatedPeer) {
                        try (var control = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                            System.out.printf("READY %s campaign=%s map=%s%n", scenario, campaignId, map.getId());
                            String command;
                            while ("check".equals(command = control.readLine())) {
                                require(await(store.getProperty(TYPE, NAMESPACE, "session")).asString().equals(scenario)
                                        && await(store.getProperty(TYPE, NAMESPACE, ORDER)).asString().equals(expected)
                                        && await(prepared.library().getMTScriptMacroInfo("first")).isPresent()
                                        && edt(() -> JSScriptEngine.ownsAddOnContext(TYPE + NAMESPACE,
                                                activation.ownedScriptContext())),
                                        "Active peer lost its own data, assets or context");
                                System.out.println("CHECKED " + scenario);
                            }
                            require("stop".equals(command), "Expected explicit peer shutdown");
                        }
                    }
                }
                var disposed = activation.dispose(DRAIN);
                require(disposed.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Disposal failed " + disposed);
                require(disposed.equals(activation.dispose(DRAIN)), "Repeated disposal changed the result");
                var result = activation.await(DRAIN);
                var expected = switch (scenario) {
                    case "after", "alpha", "beta" -> OfflineLibraryActivation.Outcome.INITIALIZED;
                    case "failure" -> OfflineLibraryActivation.Outcome.FAILED;
                    default -> OfflineLibraryActivation.Outcome.CANCELLED;
                };
                require(result.outcome() == expected, "Actual activation outcome was lost " + result);
                require(markerEntries.get() == (scenario.equals("before") ? 0 : 1), "Unexpected first callback count");
                var closed = owned;
                edt(() -> {
                    rejects(IllegalStateException.class, () -> activation.activate(campaignId, identity));
                    require(!new LibraryManager().addOnLibraryExists(NAMESPACE), "Registry entry survived disposal");
                    require(!JSScriptEngine.hasAddOnContext(TYPE + NAMESPACE)
                            && !JSScriptEngine.hasContext(TYPE + NAMESPACE), "Script context survived disposal");
                    if (closed != null) rejects(IllegalStateException.class, () -> closed.getBindings("js"));
                    if (unrelated != null) require(unrelated.eval("js", "1+2").asInt() == 3,
                            "Unrelated context changed");
                    require(events.added == (success ? 1 : 0) && events.removed == 1,
                            "Wrong native add/remove events");
                    require(activation.ownedScriptContext() == null && preparation.current() == null,
                            "Activation retained prepared context or assets");
                    require(campaign.toDto().equals(before) && campaign.getZones().getFirst() == map
                            && map.getAllTokens().isEmpty(), "Unrelated campaign or map changed");
                    return null;
                });
                require(!await(store.hasPropertyNamespace(TYPE, NAMESPACE))
                        && !await(store.getPropertyNamespaces(TYPE)).contains(NAMESPACE)
                        && await(store.getProperties(TYPE, NAMESPACE)).isEmpty()
                        && await(store.getProperty(TYPE, UNRELATED, ORDER)).asString().equals("preserved"),
                        "Namespace index, values or unrelated data mismatch");
                require(await(prepared.library().getMTScriptMacroInfo("first")
                        .handle((macro, error) -> error != null || macro.isEmpty())), "Scoped script survived disposal");
                require(!AssetManager.hasAssetInMemory(prepared.library().getAssetKey())
                        && Window.getWindows().length == 0, "Unexpected global archive or window");
                System.out.printf("PASS %s outcome=%s callbacks=%d added=%d removed=%d disposal=%s%n",
                        scenario, expected, markerEntries.get(), events.added, events.removed, disposed.state());
            } finally {
                release.countDown();
                edt(() -> {
                    bus.unregister(events);
                    if (unrelated != null) {
                        JSScriptEngine.removeContext("headless-unrelated", true);
                        unrelated.close();
                    }
                    return null;
                });
            }
        }
    }

    private static void afterFirstMarker(String scenario, OfflineLibraryActivation session,
                                         CountDownLatch started, CountDownLatch release, AtomicInteger markerEntries,
                                         AtomicBoolean lateWriteRejected) {
        markerEntries.incrementAndGet();
        if (!scenario.equals("during") && !scenario.equals("timeout")) return;
        var library = session.callbackLibrary();
        started.countDown();
        try {
            require(release.await(40, TimeUnit.SECONDS), "Controlled callback release missed");
            rejects(CancellationException.class, () -> session.requireMarkerAccess(library, ORDER));
            require(await(session.datastore().getProperty(TYPE, NAMESPACE, ORDER)).asString().equals(FIRST),
                    "A late effect changed the marker sequence");
            lateWriteRejected.set(true);
        } catch (Exception failure) {
            throw new IllegalStateException("Controlled callback failed", failure);
        }
    }

    private static OfflineLibraryActivation.Disposal dispose(OfflineLibraryActivation activation) {
        try {
            return activation.dispose(DRAIN);
        } catch (Exception failure) {
            throw new IllegalStateException("Disposal wait failed", failure);
        }
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("Expected rejection");
    }

    private static <T> T edt(Callable<T> operation) throws Exception {
        var task = new FutureTask<>(operation);
        EventQueue.invokeLater(task);
        return await(task);
    }

    private static <T> T await(Future<T> task) throws Exception {
        return task.get(8, TimeUnit.SECONDS);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
