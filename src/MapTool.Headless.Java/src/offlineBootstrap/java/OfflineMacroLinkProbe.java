// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineDeferredExecution.State.*;

import com.google.gson.GsonBuilder;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Runs actual execLink and the native local evaluator without a client or renderer. */
public final class OfflineMacroLinkProbe {
    private static final String NS = "org.headless.macrolink";
    private static final String PHASE = "onFirstInit MTScript";
    private static final String TARGET = "first@lib:" + NS;
    private static final String ARGS = "reviewed +& / two";
    private static final String NATIVE_LINK = "macro://" + TARGET + "/none/Impersonated?reviewed+%2B%26+%2F+two";

    public static void main(String[] args) {
        int status = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
                IsolatedNetworkGuard.reportProtectedWrites(System.err);
                System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                        IsolatedNetworkGuard.offlineNetworkChecks(), IsolatedNetworkGuard.offlineProtectedWrites());
            }));
            run(args[0], Path.of(args[1]), args[2], args[3]);
            status = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(status);
    }

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        phase("native bootstrap");
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var map = campaign.getZones().getFirst();
            var baseline = campaign.toDto();
            var campaignId = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(assetKey.equals(prepared.nativeAssetKey()) && prepared.storedMacros().contains("first"),
                    "Reviewed native target or asset identity absent");

            boolean all = scenario.equals("all-local");
            boolean positive = all || scenario.equals("deferred-self");
            var effects = new ScopedInitializationScripts.Effects(Set.of(),
                    Set.of("public/first.js", "public/init.js"), Set.of(),
                    all ? Map.of(NS + ".work", "init@lib:" + NS) : Map.of(), Set.of());
            var budget = scenario.equals("deadline") ? Duration.ofSeconds(8) : Duration.ofSeconds(20);
            long release = System.nanoTime() + budget.plusMillis(250).toNanos();
            Set<OfflineDeferredExecution.Request> requests = new HashSet<>();
            if (!scenario.equals("missing")) {
                String phase = scenario.equals("wrong-phase") ? "onInit MTScript" : PHASE;
                requests.add(new OfflineDeferredExecution.Link(phase, TARGET, ARGS, all ? "all" : "self", !all));
            }
            if (all) requests.add(new OfflineDeferredExecution.Call(PHASE, NS + ".work", List.of("parent")));

            var events = new ArrayList<OfflineDeferredExecution.Event>();
            var owner = new AtomicReference<OfflineLibraryActivation>();
            var activation = new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget,
                    Set.of(new NativePresentation.Rule(PHASE, "first", "Link result")), requests, event -> {
                events.add(event);
                System.err.printf("LINK %s %s %s %s%n", event.time(), event.phase(), event.name(), event.state());
                var session = owner.get();
                require(session.completedResult() == null, "Initialization completed before owned dispatch");
                if (event.state() == QUEUED) {
                    if (scenario.equals("shutdown")) EventQueue.invokeLater(session::requestShutdown);
                    if (scenario.equals("deadline")) EventQueue.invokeLater(() -> {
                        for (long wait; (wait = release - System.nanoTime()) > 0; ) LockSupport.parkNanos(wait);
                    });
                }
                if (event.state() == COMPLETED && event.result() instanceof OfflineDeferredExecution.Delivery) {
                    require(session.presentations().size() == 1,
                            "Local target did not finish before reporting delivery disposition");
                }
            });
            owner.set(activation);
            require(activation.presentations().isEmpty(), "Unexpected preexisting capture");
            try {
                EventQueue.invokeAndWait(() -> {
                    phase("native activate");
                    if (scenario.equals("wrong-library")) {
                        try {
                            activation.activate(campaignId, new OfflineLibraryPreparation.Identity(
                                    sha, "org.headless.other", "1.0.0"));
                            throw new AssertionError("Wrong library acquired activation");
                        } catch (IllegalArgumentException expected) {
                            require(!new LibraryManager().addOnLibraryExists(NS), "Rejected library registered");
                        }
                    } else {
                        activation.activate(campaignId, identity);
                    }
                });
                if (!scenario.equals("wrong-library")) {
                    var result = activation.await(budget.plusSeconds(3));
                    phase("native outcome " + result);
                    var outcome = positive ? OfflineLibraryActivation.Outcome.INITIALIZED
                            : scenario.equals("shutdown") ? OfflineLibraryActivation.Outcome.CANCELLED
                            : OfflineLibraryActivation.Outcome.FAILED;
                    require(result.registered() && result.outcome() == outcome, "Wrong native outcome " + result);
                }
                var gson = new GsonBuilder().serializeNulls().create();
                EventQueue.invokeAndWait(() -> {
                    var states = events.stream().map(OfflineDeferredExecution.Event::state).toList();
                    require(states.equals(states(scenario)), "Unexpected link trace " + events);
                    var captures = activation.presentations();
                    require(captures.size() == (positive ? 1 : 0), "Wrong presentation count");
                    if (positive) {
                        var linkedEvents = events.stream().filter(e -> e.name().equals(TARGET)).toList();
                        require(linkedEvents.stream().filter(e -> e.state() == EXECUTING).count() == 1,
                                "Local target must execute exactly once");
                        var delivery = (OfflineDeferredExecution.Delivery) linkedEvents.getLast().result();
                        require(delivery.nativeLink().equals(NATIVE_LINK) && delivery.arguments().equals(ARGS)
                                && delivery.recipient().equals(all ? "all" : "self")
                                && delivery.remoteUnavailable() == all, "Incorrect native link or recipient disposition");
                        var capture = captures.getFirst();
                        require(capture.campaignId().equals(campaignId) && capture.library().equals(NS)
                                && capture.phase().equals(PHASE) && capture.macro().equals("first")
                                && capture.macroLocation().equals("lib:" + NS) && capture.tokenId() == null,
                                "Incorrect linked macro context");
                        System.out.println("DELIVERY " + gson.toJson(delivery));
                        System.out.println("CAPTURE " + gson.toJson(capture));
                    }
                    require(baseline.equals(campaign.toDto()) && Window.getWindows().length == 0,
                            "Unexpected model or desktop state");
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }
            EventQueue.invokeAndWait(() -> {
                require(activation.presentations().isEmpty() && !new LibraryManager().addOnLibraryExists(NS)
                        && !JSScriptEngine.hasAddOnContext("addon:" + NS)
                        && MapToolLineParser.expressionParser.getParser().getFunction(NS + ".work") == null
                        && events.stream().map(OfflineDeferredExecution.Event::state).toList().equals(states(scenario))
                        && baseline.equals(campaign.toDto()), "Owned state or execution survived disposal");
            });
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
        }
    }

    private static List<OfflineDeferredExecution.State> states(String scenario) {
        return switch (scenario) {
            case "all-local" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, EXECUTING, COMPLETED, COMPLETED);
            case "deferred-self" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, COMPLETED);
            case "missing", "wrong-target", "wrong-arguments", "wrong-phase", "recipient" -> List.of(REJECTED);
            case "duplicate" -> List.of(QUEUED, REJECTED, PARENT_RETURNED, CANCELLED);
            case "deadline" -> List.of(QUEUED, PARENT_RETURNED, REJECTED);
            case "shutdown" -> List.of(QUEUED, PARENT_RETURNED, CANCELLED);
            case "failure" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, FAILED);
            case "wrong-library", "malformed", "token", "missing-required" -> List.of();
            default -> throw new AssertionError(scenario);
        };
    }

    private static void phase(String detail) {
        System.err.printf("PHASE %s %s%n", Instant.now(), detail);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
