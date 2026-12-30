// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.GsonBuilder;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Runs a reviewed frame5 fixture through the native initialization lifecycle. */
public final class OfflinePresentationProbe {
    private static final String NS = "org.headless.presentation";
    private static final String NAME = "Headless Welcome";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String INIT = "onInit MTScript";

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
            var before = campaign.toDto();
            var campaignId = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(assetKey.equals(prepared.nativeAssetKey()), "Native fixture asset identity differs");
            var effects = new ScopedInitializationScripts.Effects(Set.of(), Set.of("public/first.js", "public/init.js"),
                    Set.of(), Map.of(), Set.of());
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var later = new NativePresentation.Rule(INIT, "init", NAME);
            var rules = scenario.equals("wrong-phase") ? Set.of(later)
                    : Set.of(new NativePresentation.Rule(FIRST, "first", NAME), later);
            var activation = scenario.equals("missing")
                    ? new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget)
                    : new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget, rules);
            var unrelated = new OfflineLibraryActivation(campaign, map, preparation, identity, effects, budget, rules);
            boolean rejectedBeforeDispatch = Set.of("wrong-campaign", "wrong-library", "expired", "shutdown")
                    .contains(scenario);
            boolean positive = scenario.equals("capture");
            phase("prepared fixture " + sha + " with no owned presentation or native registration");
            require(activation.presentations().isEmpty(), "Pre-existing owned presentation");

            try {
                if (scenario.equals("shutdown")) activation.requestShutdown();
                EventQueue.invokeAndWait(() -> {
                    switch (scenario) {
                        case "wrong-campaign" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate("another-campaign", identity));
                        case "wrong-library" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate(campaignId, new OfflineLibraryPreparation.Identity(
                                        sha, "org.headless.other", "1.0.0")));
                        case "expired" -> rejected(CompletionException.class,
                                () -> activation.activate(campaignId, identity));
                        case "shutdown" -> rejected(IllegalStateException.class,
                                () -> activation.activate(campaignId, identity));
                        default -> activation.activate(campaignId, identity);
                    }
                    if (rejectedBeforeDispatch)
                        require(!new LibraryManager().addOnLibraryExists(NS), "Rejected activation registered library");
                });
                if (!rejectedBeforeDispatch) {
                    var result = activation.await(Duration.ofSeconds(23));
                    phase("native result " + result);
                    require(result.registered() && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Unexpected activation result");
                    if (!positive)
                        require(FIRST.equals(result.phase()) && result.failureType().equals("ParserException"),
                                "Unexpected presentation rejection phase or cause");
                }

                List<NativePresentation.Captured> records = activation.presentations();
                require(records.size() == (positive ? 2 : scenario.equals("replay") ? 1 : 0),
                        "Unexpected capture count");
                require(unrelated.presentations().isEmpty(), "Capture leaked to an unrelated activation");
                var gson = new GsonBuilder().serializeNulls().create();
                for (int index = 0; index < records.size(); index++) {
                    var record = records.get(index);
                    require(record.operation().equals("show") && record.type().equals("frame") && record.html5()
                            && record.name().equals(NAME) && record.sequence() == index + 1
                            && record.sessionId().equals(records.getFirst().sessionId()), "Presentation identity or order");
                    require(record.campaignId().equals(campaignId) && record.library().equals(NS)
                            && record.libraryVersion().equals("1.0.0") && record.tokenId() == null
                            && record.macroLocation().equals("lib:" + NS)
                            && record.macro().equals(index == 0 ? "first" : "init")
                            && record.phase().equals(index == 0 ? FIRST : INIT), "Native presentation context differs");
                    require(record.options().equals(new NativePresentation.FrameOptions(
                            "Fixture Title", "Fixture Tab", 640, 320, true, true, "fixture")),
                            "Native frame options differ");
                    System.out.println("CAPTURE " + gson.toJson(record));
                }
                EventQueue.invokeAndWait(() -> {
                    if (!rejectedBeforeDispatch)
                        rejected(IllegalStateException.class, () -> activation.activate(campaignId, identity));
                    require(before.equals(campaign.toDto()) && Window.getWindows().length == 0,
                            "Campaign changed or an AWT window exists");
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }
            EventQueue.invokeAndWait(() -> {
                require(activation.presentations().isEmpty() && unrelated.presentations().isEmpty()
                        && !new LibraryManager().addOnLibraryExists(NS)
                        && !JSScriptEngine.hasAddOnContext("addon:" + NS)
                        && before.equals(campaign.toDto()) && Window.getWindows().length == 0,
                        "Presentation or native state remained after session disposal");
                rejected(IllegalStateException.class, () -> activation.activate(campaignId, identity));
            });
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            phase("presentation cleared, native campaign preserved and activation fenced");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
        }
    }

    private static void phase(String detail) {
        System.err.printf("PHASE %s %s%n", Instant.now(), detail);
    }

    private static void rejected(Class<? extends RuntimeException> type, Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw new AssertionError("Wrong rejection", failure);
        }
        throw new AssertionError("Expected rejection: " + type.getSimpleName());
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
