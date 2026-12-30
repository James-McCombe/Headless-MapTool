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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Exercises a native local link, Graal MTScript.evalMacro, and the inline overlay boundary. */
public final class OfflineOverlayProbe {
    private static final String NS = "org.headless.overlay";
    private static final String PHASE = "onFirstInit MTScript";
    private static final String TARGET = "first@lib:" + NS;
    private static final String NAME = "Inert Party";

    record NativeState(String campaignId, String zoneId, String beforeName, String afterName,
                       int beforeTokens, int afterTokens, boolean wholeCampaignPreserved) {}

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
            String campaignId = campaign.getId().toString();
            String zoneId = map.getId().toString();
            String beforeName = map.getName();
            int beforeTokens = map.getAllTokens().size();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(assetKey.equals(prepared.nativeAssetKey()), "Fixture asset identity differs");
            boolean uppercaseLocation = Set.of("exact-location", "wrong-location").contains(scenario);
            String location = uppercaseLocation ? "Lib:" : "lib:";
            String target = scenario.equals("exact-location") ? "first@" + location + NS : TARGET;
            String actualTarget = "first@" + location + NS;
            var effects = new ScopedInitializationScripts.Effects(Set.of(), Set.of("public/first.js", "public/init.js"),
                    Set.of(NS), Map.of(NS + ".update", "init@" + location + NS), Set.of("js." + NS + ".capture"));
            Set<OfflineDeferredExecution.Request> requests = Set.of(
                    new OfflineDeferredExecution.Call(PHASE, NS + ".update", List.of("parent")),
                    new OfflineDeferredExecution.Link(PHASE, target, "overlay probe", "all", false));
            var budget = Duration.ofSeconds(20);
            boolean positive = Set.of("overlay", "defaults", "exact-location").contains(scenario);
            var overlay = scenario.equals("defaults") ? new NativePresentation.OverlayOptions(0, false, null)
                    : new NativePresentation.OverlayOptions(7, true, "reviewed");
            var rule = new NativePresentation.Rule(PHASE, scenario.equals("wrong-macro") ? "first" : "<javascript>",
                    NAME, overlay);
            var events = new ArrayList<OfflineDeferredExecution.Event>();
            var owner = new AtomicReference<OfflineLibraryActivation>();
            java.util.function.Consumer<OfflineDeferredExecution.Event> observer = event -> {
                events.add(event);
                var session = owner.get();
                phase("dispatch " + event.name() + " " + event.state());
                require(session.completedResult() == null, "Initialization completed before owned work");
                if (event.result() instanceof OfflineDeferredExecution.Delivery delivery) {
                    require(session.presentations().size() == 1 && delivery.remoteUnavailable()
                            && delivery.recipient().equals("all"),
                            "Remote unavailable disposition preceded local overlay capture");
                }
            };
            var activation = scenario.equals("missing")
                    ? new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget,
                            requests, observer)
                    : new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget,
                            Set.of(rule), requests, observer);
            owner.set(activation);
            try {
                EventQueue.invokeAndWait(() -> {
                    phase("native activation with empty capture");
                    require(activation.presentations().isEmpty(), "Presentation capture already populated");
                    activation.activate(campaignId, identity);
                });
                var outcome = activation.await(budget.plusSeconds(3));
                phase("native outcome " + outcome);
                require(outcome.registered() && outcome.outcome() == (positive
                        ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                        "Wrong activation outcome");
                var gson = new GsonBuilder().serializeNulls().create();
                EventQueue.invokeAndWait(() -> {
                    var states = events.stream().map(OfflineDeferredExecution.Event::state).toList();
                    var expected = positive
                            ? List.of(QUEUED, PARENT_RETURNED, EXECUTING, EXECUTING, COMPLETED, COMPLETED)
                            : scenario.equals("wrong-location")
                                ? List.of(QUEUED, PARENT_RETURNED, EXECUTING, REJECTED, FAILED)
                                : List.of(QUEUED, PARENT_RETURNED, EXECUTING, EXECUTING, FAILED, FAILED);
                    require(states.equals(expected), "Unexpected native execution order " + events);
                    require(events.stream().filter(event -> event.name().equals(actualTarget)
                            && event.state() == EXECUTING).count() == (scenario.equals("wrong-location") ? 0 : 1),
                            "Unexpected local target dispatch count");
                    var captures = activation.presentations();
                    require(captures.size() == (positive || scenario.equals("replay") ? 1 : 0),
                            "Unexpected owned overlay record count");
                    for (var capture : captures) {
                        require(capture.operation().equals("show") && capture.type().equals("overlay")
                                && capture.sequence() == 1 && capture.html5() && capture.name().equals(NAME)
                                && capture.options().equals(overlay), "Incorrect native overlay options or identity");
                        require(capture.campaignId().equals(campaignId) && capture.zoneId().equals(zoneId)
                                && capture.library().equals(NS) && capture.libraryVersion().equals("1.0.0")
                                && capture.phase().equals(PHASE) && capture.macro().equals("<javascript>")
                                && capture.macroLocation().equals(location + NS) && capture.tokenId() == null,
                                "Incorrect native JavaScript overlay context");
                        System.out.println("CAPTURE " + gson.toJson(capture));
                    }
                    if (positive) {
                        var delivery = (OfflineDeferredExecution.Delivery) events.get(4).result();
                        require(delivery.nativeLink().equals("macro://" + actualTarget + "/none/Impersonated?overlay+probe")
                                && delivery.arguments().equals("overlay probe"), "Incorrect native link or argument");
                        System.out.println("DELIVERY " + gson.toJson(delivery));
                    }
                    boolean preserved = baseline.equals(campaign.toDto());
                    require(preserved && Window.getWindows().length == 0, "Unexpected model or desktop state");
                    System.out.println("STATE " + gson.toJson(new NativeState(campaignId, zoneId,
                            beforeName, map.getName(), beforeTokens, map.getAllTokens().size(), preserved)));
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }
            EventQueue.invokeAndWait(() -> {
                var parser = MapToolLineParser.expressionParser.getParser();
                require(activation.presentations().isEmpty() && !new LibraryManager().addOnLibraryExists(NS)
                        && !JSScriptEngine.hasAddOnContext("addon:" + NS) && !JSScriptEngine.hasContext(NS)
                        && parser.getFunction(NS + ".update") == null
                        && parser.getFunction("js." + NS + ".capture") == null
                        && baseline.equals(campaign.toDto()) && events.size() == (scenario.equals("wrong-location") ? 5 : 6),
                        "Native state or capture survived disposal");
            });
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
        }
    }

    private static void phase(String detail) {
        System.err.printf("PHASE %s %s%n", Instant.now(), detail);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
