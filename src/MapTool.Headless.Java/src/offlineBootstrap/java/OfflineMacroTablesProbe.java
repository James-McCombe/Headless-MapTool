// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;

/** Exercises actual JavaScript-to-MTScript macro installation on a disposable campaign. */
public final class OfflineMacroTablesProbe {
    private static final String NS = "org.headless.macrotable";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String INIT = "onInit MTScript";
    private static final String GROUP = "Reviewed Offline";
    private static final ScopedInitializationScripts.Effects SCRIPTS =
            new ScopedInitializationScripts.Effects(Set.of(), Set.of(), Set.of(NS + ".bridge"), Map.of(),
                    Set.of("js." + NS + ".install", "js." + NS + ".update"));

    private record Button(boolean gm, String label, String command, String initial, String revised, int index) {
        JsonObject properties(boolean update) {
            var props = new JsonObject();
            props.addProperty("label", label);
            props.addProperty("group", GROUP);
            props.addProperty("command", command);
            props.addProperty("tooltip", update ? revised : initial);
            props.addProperty("fontSize", update ? "1.20em" : "1.00em");
            props.addProperty("color", "blue");
            props.addProperty("autoExecute", 0);
            props.addProperty("playerEditable", 0);
            return props;
        }

        OfflineMacroTables.Rule rule() {
            return new OfflineMacroTables.Rule(gm, FIRST, properties(false), INIT, properties(true));
        }
    }

    private static final Button CAMPAIGN = new Button(false, "Reviewed Campaign", "[r: 17]",
            "Campaign installed", "Campaign updated", 6);
    private static final Button GM = new Button(true, "Reviewed GM", "[r: 23]", "GM installed", "GM updated", 9);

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
            var campaignId = campaign.getId().toString();
            var campaignControl = control(4, "Campaign control", "CampaignPanel");
            var gmControl = control(7, "GM control", "GmPanel");
            EventQueue.invokeAndWait(() -> {
                campaign.saveMacroButtonProperty(campaignControl, false);
                campaign.saveMacroButtonProperty(gmControl, true);
            });
            var before = campaign.toDto();
            snapshot("BEFORE", before);
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(assetKey.equals(prepared.nativeAssetKey()), "Native fixture asset identity");
            var observations = new ArrayList<OfflineMacroTables.Observation>();
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var activation = scenario.equals("missing-grant")
                    ? new OfflineLibraryActivation(campaign, zone, preparation, identity, SCRIPTS, budget)
                    : new OfflineLibraryActivation(campaign, zone, preparation, identity, SCRIPTS, budget,
                            List.of(CAMPAIGN.rule(), GM.rule()), event -> {
                                require(EventQueue.isDispatchThread(), "Macro effect not on EDT");
                                observations.add(event);
                                var button = event.button();
                                System.err.printf("MACRO %s %s table=%s op=%s index=%d uuid=%s label=%s%n",
                                        Instant.now(), event.phase(), event.gm() ? "gm" : "campaign",
                                        event.update() ? "update" : "create", button.getIndex(),
                                        button.getMacroId(), button.getLabel());
                            });
            boolean positive = scenario.equals("named-bridge");
            boolean preAdmission = Set.of("wrong-campaign", "wrong-library", "wrong-session", "expired").contains(scenario);
            var otherPreparation = scenario.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, data) : null;
            var after = new AtomicReference<CampaignDto>();
            try {
                EventQueue.invokeAndWait(() -> {
                    switch (scenario) {
                        case "wrong-campaign" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate("wrong-campaign", identity));
                        case "wrong-library" -> rejected(IllegalArgumentException.class, () -> activation.activate(
                                campaignId, new OfflineLibraryPreparation.Identity(sha, "org.headless.unrelated", "1.0.0")));
                        case "wrong-session" -> {
                            var wrong = new OfflineLibraryActivation(campaign, zone, otherPreparation, identity, SCRIPTS,
                                    budget, List.of(CAMPAIGN.rule(), GM.rule()), null);
                            rejected(IllegalArgumentException.class, () -> wrong.activate(campaignId, identity));
                            otherPreparation.close();
                        }
                        case "expired" -> rejected(CompletionException.class, () -> activation.activate(campaignId, identity));
                        default -> {
                            phase("native activation dispatch");
                            activation.activate(campaignId, identity);
                        }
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
                            "Unexpected activation outcome: " + result);
                    if (!positive) require(rejectionPhase(scenario).equals(result.phase()), "Wrong rejection phase");
                }

                EventQueue.invokeAndWait(() -> {
                    after.set(campaign.toDto());
                    snapshot("AFTER", after.get());
                    require(stripTables(before).equals(stripTables(after.get())) && campaign.getZone(zone.getId()) == zone
                            && Window.getWindows().length == 0, "Unrelated campaign or headless state changed");
                    require(campaign.getMacroButtonPropertiesArray().getFirst() == campaignControl
                            && campaign.getGmMacroButtonPropertiesArray().getFirst() == gmControl,
                            "Unrelated native control reference changed");
                    verifyTable(before.getMacroButtonProperties(0), after.get().getMacroButtonPropertiesList(),
                            after.get().getMacroButtonLastIndex(), CAMPAIGN, observations, expected(scenario, false));
                    verifyTable(before.getGmMacroButtonProperties(0), after.get().getGmMacroButtonPropertiesList(),
                            after.get().getGmMacroButtonLastIndex(), GM, observations, expected(scenario, true));
                    if (!preAdmission)
                        rejected(IllegalStateException.class, () -> activation.activate(campaignId, identity));
                });
            } finally {
                if (after.get() == null)
                    EventQueue.invokeAndWait(() -> snapshot("INTERRUPTED", campaign.toDto()));
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(!new LibraryManager().addOnLibraryExists(NS) && !JSScriptEngine.hasContext(NS + ".bridge")
                        && after.get().equals(campaign.toDto()),
                        "Library disposal left an owned registration or changed campaign-owned macro tables");
                rejected(IllegalStateException.class, () -> activation.activate(campaignId, identity));
            });
            require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                    "Owned datastore namespace survived");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
        }
    }

    private static MacroButtonProperties control(int index, String label, String panel) {
        var control = new MacroButtonProperties(index);
        control.setLabel(label);
        control.setGroup("Unrelated");
        control.setCommand("[r: 1]");
        control.setSaveLocation(panel);
        return control;
    }

    private static String rejectionPhase(String scenario) {
        return switch (scenario) {
            case "unapproved-update", "unrelated", "reindex", "repeat-update", "delete" -> INIT;
            default -> FIRST;
        };
    }

    private static int expected(String scenario, boolean gm) {
        return switch (scenario) {
            case "named-bridge" -> 2;
            case "repeat-update" -> gm ? 1 : 2;
            case "unapproved-update", "unrelated", "reindex", "delete" -> 1;
            case "repeat-create", "wrong-phase" -> gm ? 0 : 1;
            default -> 0;
        };
    }

    private static void verifyTable(MacroButtonPropertiesDto control, List<MacroButtonPropertiesDto> table,
                                    int lastIndex, Button definition, List<OfflineMacroTables.Observation> audit,
                                    int expected) {
        var events = audit.stream().filter(event -> event.gm() == definition.gm()).toList();
        require(events.size() == expected && table.size() == (expected == 0 ? 1 : 2),
                "Wrong native macro effect count: " + events);
        require(control.equals(table.getFirst()), "Unrelated button changed");
        require(lastIndex == (expected == 0 ? 0 : definition.index()), "Native allocator changed unexpectedly");
        if (expected == 0) return;

        var created = events.getFirst().button();
        require(!events.getFirst().update() && FIRST.equals(events.getFirst().phase())
                && created.getLabel().equals(definition.label()) && created.getGroup().equals(GROUP)
                && created.getCommand().equals(definition.command()) && created.getToolTip().equals(definition.initial())
                && created.getFontSize().equals("1.00em") && created.getColorKey().equals("blue")
                && !created.getAutoExecute() && !created.getAllowPlayerEdits()
                && created.getIndex() == definition.index() && !created.getMacroId().equals(control.getMacroId())
                && !created.getMacroId().isBlank()
                && created.getSaveLocation().equals(definition.gm() ? "GmPanel" : "CampaignPanel"),
                "Native creation properties differ: " + created);
        var expectedFinal = expected == 1 ? created
                : created.toBuilder().setToolTip(definition.revised()).setFontSize("1.20em").build();
        if (expected == 2)
            require(events.getLast().update() && INIT.equals(events.getLast().phase())
                    && events.getLast().button().equals(expectedFinal),
                    "Native update changed identity or unapproved properties: " + events.getLast());
        require(table.getLast().equals(expectedFinal), "Installed button differs from observed effects");
    }

    private static CampaignDto stripTables(CampaignDto campaign) {
        return campaign.toBuilder().clearMacroButtonProperties().clearGmMacroButtonProperties()
                .clearMacroButtonLastIndex().clearGmMacroButtonLastIndex().build();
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
