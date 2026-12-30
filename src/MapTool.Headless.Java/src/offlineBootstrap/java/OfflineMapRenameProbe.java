// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.CampaignDto;

/** Qualifies native setMapName in the reviewed inert offline initialization fixture. */
public final class OfflineMapRenameProbe {
    private static final String NS = "org.headless.maprename";
    private static final String ORIGINAL = "Grasslands";
    private static final String DESTINATION = "Headless Rename Fixture";
    private static final ScopedInitializationScripts.Effects SCRIPT_EFFECTS =
            new ScopedInitializationScripts.Effects(Set.of(), Set.of(), Set.of(), Map.of(), Set.of());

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
            var zone = campaign.getZones().getFirst();
            var campaignId = campaign.getId();
            var zoneId = zone.getId();
            var grid = zone.getGrid();
            var background = zone.getBackgroundPaint();
            var initiative = zone.getInitiativeList();
            var before = campaign.toDto();
            require(before.getZonesCount() == 1 && ORIGINAL.equals(zone.getName()), "Unexpected default zone");
            snapshot("BEFORE", before);
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId.toString());
            require(assetKey.equals(prepared.nativeAssetKey()), "Native fixture asset identity");

            boolean positive = Set.of("positive", "by-guid", "blank").contains(scenario);
            boolean preAdmission = Set.of("wrong-campaign", "expired").contains(scenario);
            boolean applied = positive || scenario.equals("replay");
            String approvedName = scenario.equals("blank") ? "" : DESTINATION;
            String finalName = applied ? approvedName : ORIGINAL;
            var zoneGrant = scenario.equals("wrong-zone") ? new GUID() : zoneId;
            require(!scenario.equals("wrong-zone") || !zoneGrant.equals(zoneId), "Fixture zone identifiers collided");
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var activation = scenario.equals("missing-rename-grant")
                    ? new OfflineLibraryActivation(campaign, zone, preparation, identity, SCRIPT_EFFECTS, budget)
                    : new OfflineLibraryActivation(campaign, zone, preparation, identity, SCRIPT_EFFECTS, budget,
                            new OfflineLibraryActivation.MapRename(zoneGrant, approvedName));
            try {
                EventQueue.invokeAndWait(() -> {
                    require(campaign.getZone(zoneId) == zone && !new LibraryManager().addOnLibraryExists(NS),
                            "Unexpected preactivation state");
                    if (scenario.equals("wrong-campaign")) {
                        rejected(IllegalArgumentException.class, () -> activation.activate("wrong-campaign", identity));
                    } else if (scenario.equals("expired")) {
                        rejected(CompletionException.class, () -> activation.activate(campaignId.toString(), identity));
                    } else {
                        phase("dispatching native initialization for " + scenario);
                        activation.activate(campaignId.toString(), identity);
                    }
                    if (preAdmission) {
                        require(!new LibraryManager().addOnLibraryExists(NS) && activation.completedResult() == null,
                                "Pre-admission rejection registered a library");
                        phase("rejected before callback: " + scenario);
                    }
                });
                if (!preAdmission) {
                    var result = activation.await(Duration.ofSeconds(22));
                    phase("native result " + result);
                    require(result.registered() && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Unexpected native activation outcome: " + result);
                    if (!positive)
                        require("onFirstInit MTScript".equals(result.phase()) && "ParserException".equals(result.failureType()),
                                "Negative case failed outside the expected native rename callback");
                    if (positive)
                        phase("native macro assertions verified return and name/GUID lookup for " + scenario);
                }
                EventQueue.invokeAndWait(() -> {
                    var after = campaign.toDto();
                    snapshot("AFTER", after);
                    var expected = before.toBuilder().setZones(0, before.getZones(0).toBuilder().setName(finalName)).build();
                    require(after.equals(expected), "Native campaign differs outside the authorized name");
                    require(campaign.getId().equals(campaignId) && campaign.getZone(zoneId) == zone
                            && zone.getId().equals(zoneId) && zone.getGrid() == grid
                            && zone.getBackgroundPaint() == background && zone.getInitiativeList() == initiative
                            && zone.getAllTokens().isEmpty() && Window.getWindows().length == 0,
                            "Native identity, model references or headless state changed");
                    require(campaign.getZones().stream().filter(z -> finalName.equals(z.getName())).findFirst().orElse(null) == zone,
                            "Native campaign name enumeration did not return the same zone");
                    if (applied)
                        require(campaign.getZones().stream().noneMatch(z -> ORIGINAL.equals(z.getName())),
                                "Old name still resolves");
                    if (!preAdmission)
                        rejected(IllegalStateException.class, () -> activation.activate(campaignId.toString(), identity));
                    phase("campaign=" + campaignId + " zone=" + zoneId + " before=\"" + ORIGINAL
                            + "\" after=\"" + finalName + "\" onlyNameDelta=" + applied);
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(!new LibraryManager().addOnLibraryExists(NS), "Library remains registered");
                require(campaign.getZone(zoneId) == zone && finalName.equals(zone.getName()),
                        "Map changed during native teardown");
                rejected(IllegalStateException.class, () -> activation.activate(campaignId.toString(), identity));
            });
            require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                    "Owned datastore namespace survived");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
        }
    }

    private static void snapshot(String phase, CampaignDto campaign) {
        System.out.printf("SNAPSHOT %s%n%sEND SNAPSHOT %s%n", phase, campaign, phase);
    }

    private static void phase(String text) {
        System.err.printf("PHASE %s %s%n", Instant.now(), text);
    }

    private static void rejected(Class<? extends RuntimeException> kind, Runnable attempt) {
        try {
            attempt.run();
        } catch (RuntimeException failure) {
            if (kind.isInstance(failure)) return;
            throw new AssertionError("Wrong authority rejection", failure);
        }
        throw new AssertionError("Expected authority rejection: " + kind.getSimpleName());
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
