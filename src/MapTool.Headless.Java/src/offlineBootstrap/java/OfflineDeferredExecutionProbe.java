// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineDeferredExecution.State.*;

import java.awt.EventQueue;
import java.awt.Window;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.model.library.LibraryManager;

/** Qualifies the native execFunction path with a single-session project-owned fixture. */
public final class OfflineDeferredExecutionProbe {
    private static final String NS = "org.headless.deferred";
    private static final String WORK = NS + ".work";
    private static final String RETURNED = NS + ".returned";
    private static final String ORIGIN = "onFirstInit MTScript";
    private static final ScopedInitializationScripts.Effects EFFECTS = new ScopedInitializationScripts.Effects(
            Set.of(), Set.of(), Set.of(),
            Map.of(WORK, "init@lib:" + NS, RETURNED, "init@lib:" + NS), Set.of());
    private static final Set<OfflineDeferredExecution.Call> REQUIRED = Set.of(
            new OfflineDeferredExecution.Call(ORIGIN, WORK, List.of("reviewed")));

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
        phase("bootstrap");
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var map = campaign.getZones().getFirst();
            var id = campaign.getId().toString();
            var before = campaign.toDto();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Native fixture asset identity");
            var events = new ArrayList<OfflineDeferredExecution.Event>();
            var parser = MapToolLineParser.expressionParser.getParser();
            var owner = new AtomicReference<OfflineLibraryActivation>();
            var budget = scenario.equals("deadline") ? Duration.ofSeconds(8) : Duration.ofSeconds(20);
            long latestRelease = System.nanoTime() + budget.plusMillis(200).toNanos();

            var activation = scenario.equals("missing-deferred-grant")
                    ? new OfflineLibraryActivation(campaign, map, preparation, identity, EFFECTS, budget)
                    : new OfflineLibraryActivation(campaign, map, preparation, identity, EFFECTS, budget,
                            REQUIRED, event -> {
                                events.add(event);
                                System.err.printf("DEFERRED %s %s %s %s result=%s%n", event.time(), event.phase(),
                                        event.name(), event.state(), event.result());
                                var session = owner.get();
                                require(session.completedResult() == null, "Premature initialization completion");
                                if (event.state() == QUEUED) {
                                    require(parser.getFunction(RETURNED) == null, "Parent did not enqueue before returning");
                                    if (scenario.equals("deadline")) EventQueue.invokeLater(() -> {
                                        for (long wait; (wait = latestRelease - System.nanoTime()) > 0; )
                                            LockSupport.parkNanos(wait);
                                    });
                                    if (scenario.equals("shutdown")) EventQueue.invokeLater(session::requestShutdown);
                                }
                                if (event.state() == EXECUTING)
                                    require(parser.getFunction(RETURNED) != null, "Deferred dispatch preceded parent work");
                            });
            owner.set(activation);
            try {
                EventQueue.invokeAndWait(() -> {
                    require(parser.getFunction(WORK) == null && !new LibraryManager().addOnLibraryExists(NS),
                            "Unexpected preexisting deferred fixture state");
                    phase("native activation dispatch");
                    activation.activate(id, identity);
                });
                var result = activation.await(budget.plusSeconds(3));
                phase("native result " + result);
                var expectedOutcome = switch (scenario) {
                    case "positive" -> OfflineLibraryActivation.Outcome.INITIALIZED;
                    case "shutdown" -> OfflineLibraryActivation.Outcome.CANCELLED;
                    default -> OfflineLibraryActivation.Outcome.FAILED;
                };
                require(result.registered() && result.outcome() == expectedOutcome,
                        "Unexpected activation outcome: " + result);
                EventQueue.invokeAndWait(() -> {
                    require(events.stream().map(OfflineDeferredExecution.Event::state).toList().equals(states(scenario)),
                            "Unexpected deferred transitions: " + events);
                    if (scenario.equals("missing-deferred-grant"))
                        require(result.phase().equals(ORIGIN) && parser.getFunction(WORK) != null
                                && parser.getFunction(RETURNED) == null, "Missing grant was not rejected at dispatch");
                    if (scenario.equals("missing-required"))
                        require(result.phase().equals("registration event"), "Required-work completion check not reached");
                    if (scenario.equals("positive")) {
                        var completed = events.getLast();
                        require(completed.result() instanceof BigDecimal number && number.intValueExact() == 42,
                                "Deferred native result differs");
                    }
                    rejected(() -> activation.activate(id, identity));
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(events.stream().map(OfflineDeferredExecution.Event::state).toList().equals(states(scenario)),
                        "Deferred work ran after disposal");
                require(parser.getFunction(WORK) == null && parser.getFunction(RETURNED) == null
                        && !new LibraryManager().addOnLibraryExists(NS), "Owned definitions survived disposal");
                rejected(() -> activation.activate(id, identity));
                require(campaign.toDto().equals(before) && Window.getWindows().length == 0, "Native model changed");
            });
            require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                    "Owned datastore namespace survived");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static List<OfflineDeferredExecution.State> states(String scenario) {
        return switch (scenario) {
            case "positive" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, COMPLETED);
            case "target", "arguments" -> List.of(REJECTED);
            case "duplicate" -> List.of(QUEUED, REJECTED, PARENT_RETURNED, CANCELLED);
            case "deadline" -> List.of(QUEUED, PARENT_RETURNED, REJECTED);
            case "shutdown" -> List.of(QUEUED, PARENT_RETURNED, CANCELLED);
            case "failure" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, FAILED);
            case "nested" -> List.of(QUEUED, PARENT_RETURNED, EXECUTING, REJECTED, FAILED);
            case "missing-required", "missing-deferred-grant" -> List.of();
            default -> throw new AssertionError(scenario);
        };
    }

    private static void phase(String text) {
        System.err.printf("PHASE %s %s%n", Instant.now(), text);
    }

    private static void rejected(Runnable attempt) {
        try {
            attempt.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Activation replay was not rejected");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
