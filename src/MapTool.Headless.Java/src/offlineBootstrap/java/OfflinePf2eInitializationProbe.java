// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflinePf2eQualificationPlan.require;

import com.google.gson.GsonBuilder;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;
import net.rptools.maptool.server.proto.CampaignDto;

/** The single authorized, review-bound run. Test support only. */
public final class OfflinePf2eInitializationProbe {
    private static final String NS = OfflinePf2eQualificationPlan.NS;
    private static final String PROPERTY_SHA = "5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8";
    private static final String CONTROL = "org.headless.qualification.control";
    private static final com.google.gson.Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping()
            .registerTypeAdapter(Instant.class, (com.google.gson.JsonSerializer<Instant>) (time, type, context) ->
                    new com.google.gson.JsonPrimitive(time.toString()))
            .create();
    private static final Duration CLEANUP = Duration.ofSeconds(5);

    public static void main(String[] args) {
        int status = 1;
        var meter = new OfflineFrameworkPreparationProbe.MemorySamples();
        try {
            IsolatedNetworkGuard.requireMode("offline");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
                IsolatedNetworkGuard.reportProtectedWrites(System.err);
                System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                        IsolatedNetworkGuard.offlineNetworkChecks(), IsolatedNetworkGuard.offlineProtectedWrites());
            }));
            if (args.length == 1 && args[0].equals("--snapshot-preflight")) {
                verifyPartialExporter();
            } else {
                meter.start();
                run(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Long.parseLong(args[3]), meter);
            }
            status = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            meter.close();
        }
        System.exit(status);
    }

    private static void run(Path propertiesFile, Path archive, Path reviewed, long heapCeiling,
                            OfflineFrameworkPreparationProbe.MemorySamples meter) throws Exception {
        require(Runtime.getRuntime().maxMemory() == heapCeiling, "Unexpected Java heap ceiling");
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var input = Files.newInputStream(propertiesFile)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[8192];
            for (int length; (length = input.read(block)) != -1;) digest.update(block, 0, length);
            require(PROPERTY_SHA.equals(HexFormat.of().withUpperCase().formatHex(digest.digest())),
                    "Campaign property digest differs");
        }
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var zone = campaign.getZones().getFirst();
            var properties = OfflineFrameworkPreparationProbe.loadLocalProperties(propertiesFile);
            EventQueue.invokeAndWait(() -> campaign.replaceCampaignProperties(properties));
            var before = campaign.toDto();
            var id = campaign.getId().toString();
            var identity = OfflineLibraryPreparation.REVIEWED_FRAMEWORK;
            var libraries = new LibraryManager();
            require(campaign.getZones().size() == 1 && zone.getName().equals("Grasslands") && zone.getAllTokens().isEmpty()
                    && zone.getInitiativeList().getTokens().isEmpty() && campaign.getMacroButtonPropertiesArray().isEmpty()
                    && campaign.getGmMacroButtonPropertiesArray().isEmpty()
                    && libraries.getLibraries(LibraryType.ADD_ON).isEmpty(), "Unexpected campaign baseline");
            require(campaign.getTokenTypeMap().keySet().containsAll(Set.of("PZ2E_Character", "PZ2E_Item", "PZ2E_Hazard"))
                    && Set.of("Darkvision", "Greater Darkvision", "Low-light").stream()
                            .allMatch(sight -> properties.getSightTypes().get(sight).isPresent()),
                    "Reviewed property or sight definitions missing");
            emit("BASELINE", Map.of("campaign", id, "zone", zone.getId().toString(), "name", zone.getName(),
                    "propertyTypes", campaign.getTokenTypeMap().keySet(), "campaignButtons", 0, "gmButtons", 0));
            var preparation = new OfflineLibraryPreparation(campaign, data);
            OfflineLibraryActivation activation = null;
            try {
                meter.phase("before-import", true);
                var prepared = preparation.prepare(archive, identity, id);
                meter.phase("after-import", false);
                require(prepared.nativeAssetKey().equals("5df93c52ce671e878631834e08521f2e")
                        && prepared.storedMacros().size() == 57 && before.equals(campaign.toDto())
                        && !libraries.addOnLibraryExists(NS), "Prepared library changed the baseline");
                var plan = OfflinePf2eQualificationPlan.derive(prepared, zone, archive, reviewed);
                var grant = UUID.randomUUID();
                var owner = new AtomicReference<OfflineLibraryActivation>();
                activation = new OfflineLibraryActivation(campaign, zone, preparation, plan.scenario(), outcome -> reportPartialEvidence(
                        () -> snapshot(owner.get(), campaign, "PARTIAL", outcome.phase())));
                owner.set(activation);
                require(activation.datastore().getPropertyTypes().get(5, TimeUnit.SECONDS).isEmpty(),
                        "Unexpected initial datastore");
                emit("SCENARIO", Map.ofEntries(Map.entry("grant", grant), Map.entry("campaign", id),
                        Map.entry("zone", zone.getId().toString()), Map.entry("identity", identity),
                        Map.entry("assetKey", prepared.nativeAssetKey()), Map.entry("nativeFileOrder", plan.nativeFiles()),
                        Map.entry("linkedResourceOrder", plan.scripts()),
                        Map.entry("reads", plan.scenario().datastore().readOrder()),
                        Map.entry("writes", plan.scenario().datastore().orderedWrites()),
                        Map.entry("writeBytes", plan.scenario().datastore().maxWriteBytes()),
                        Map.entry("macroDefinitions", plan.scenario().macros()), Map.entry("deferred", plan.scenario().deferred()),
                        Map.entry("presentationRules", plan.scenario().presentations()),
                        Map.entry("registrationOnly", ScopedInitializationScripts.PF2E_REST_REGISTRATION),
                        Map.entry("expectedReadback", plan.finalValues())));
                var current = activation;
                meter.phase("before-dispatch", false);
                EventQueue.invokeAndWait(() -> {
                    try {
                        var control = JSScriptEngine.registerContext(CONTROL, true, true);
                        JSScriptEngine.getJSScriptEngine().evalScript(control,
                                "MTScript.registerMacro('" + CONTROL + ".sentinel', () => 7);", true);
                        require(JSMacro.isFunctionDefined("js." + CONTROL + ".sentinel"), "Preservation control missing");
                        Files.createFile(data.resolve("pf2e-dispatch-begun"));
                    } catch (Exception failure) {
                        throw new IllegalStateException("Could not fence the one authorized dispatch", failure);
                    }
                    emit("DISPATCH", Map.of("grant", grant, "time", Instant.now().toString()));
                    current.activateReviewedFramework(id);
                });
                var outcome = activation.await(Duration.ofSeconds(23));
                meter.phase("after-dispatch", false);
                emit("OUTCOME", outcome);
                if (outcome.outcome() == OfflineLibraryActivation.Outcome.FAILED) {
                    var disposed = activation.awaitScenarioCleanup(CLEANUP);
                    emit("NATIVE_DISPOSAL", disposed);
                    require(disposed.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Failed activation cleanup incomplete");
                    activation = null;
                    verifyDisposed(libraries);
                    throw new IllegalStateException("Native initialization failed: " + outcome.phase());
                }
                require(outcome.initialized(), "Native initialization outcome uncertain");
                var actual = snapshot(activation, campaign, "COMPLETE", outcome.phase());
                require(plan.finalValues().equals(actual), "Native datastore values differ from the reviewed plan");
                var progress = activation.bulk().progress();
                require(progress.writes() == 48 && progress.resources() == 55 && progress.resourceBytes() == 114_334_336L,
                        "Required bulk effects incomplete");
                require(!activation.datastore().getProperty("addon:", NS, "internal:needsInit").get(3, TimeUnit.SECONDS).asBoolean(),
                        "Unexpected native initialization marker");
                require(libraries.addOnLibraryExists(NS) && JSMacro.isFunctionDefined("js.mt.rest_call")
                        && JSMacro.isFunctionDefined("js." + CONTROL + ".sentinel"), "Native registration inventory differs");
                require(zone.getName().equals("Player Characters") && campaign.getZone(zone.getId()) == zone
                        && zone.getAllTokens().isEmpty() && zone.getInitiativeList().getTokens().isEmpty()
                        && Window.getWindows().length == 0, "Unexpected native campaign state");
                verifyButtons(campaign.getMacroButtonPropertiesArray(), plan, false);
                verifyButtons(campaign.getGmMacroButtonPropertiesArray(), plan, true);
                var normalized = campaign.toDto().toBuilder().clearMacroButtonProperties().clearGmMacroButtonProperties()
                        .setMacroButtonLastIndex(before.getMacroButtonLastIndex())
                        .setGmMacroButtonLastIndex(before.getGmMacroButtonLastIndex())
                        .setZones(0, zone.toDto().toBuilder().setName(before.getZones(0).getName()).build()).build();
                require(normalized.equals(before), "Unrelated native campaign state changed");
                require(activation.presentations().size() == 3, "Native presentation inventory differs");
                var disposed = activation.dispose(CLEANUP);
                emit("NATIVE_DISPOSAL", disposed);
                require(disposed.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Successful activation cleanup incomplete");
                activation = null;
                verifyDisposed(libraries);
            } finally {
                if (activation != null) emit("NATIVE_DISPOSAL", activation.dispose(CLEANUP));
                EventQueue.invokeAndWait(preparation::close);
            }
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
        }
    }

    private static Map<String, OfflinePf2eQualificationPlan.Expected> snapshot(OfflineLibraryActivation owner,
            net.rptools.maptool.model.Campaign campaign, String label, String phase) throws Exception {
        var values = new HashMap<String, OfflinePf2eQualificationPlan.Expected>();
        var properties = owner.datastore().getProperties("addon:", NS).get(3, TimeUnit.SECONDS);
        for (DataValue value : properties) {
            if (value.getName().startsWith("internal:")) continue;
            var text = switch (value.getDataType()) {
                case JSON_ARRAY -> value.asJsonArray().toString();
                case JSON_OBJECT -> value.asJsonObject().toString();
                case STRING -> value.asString();
                default -> throw new IllegalStateException("Unexpected datastore type: " + value.getDataType());
            };
            values.put(value.getName(), OfflinePf2eQualificationPlan.expected(value.getDataType(), text));
        }
        emit(label, Map.ofEntries(Map.entry("phase", phase), Map.entry("properties", values),
                Map.entry("progress", owner.bulk().progress()),
                Map.entry("linkedTrace", owner.scopedScripts().linkedTrace()),
                Map.entry("deferredTrace", owner.deferredEvents()), Map.entry("presentation", owner.presentations()),
                Map.entry("campaignButtons", describe(campaign.getMacroButtonPropertiesArray())),
                Map.entry("gmButtons", describe(campaign.getGmMacroButtonPropertiesArray())),
                Map.entry("map", campaign.getZones().getFirst().getName()),
                Map.entry("mapId", campaign.getZones().getFirst().getId().toString())));
        return values;
    }

    private static ArrayList<Map<String, Object>> describe(java.util.List<MacroButtonProperties> buttons) {
        var descriptions = new ArrayList<Map<String, Object>>();
        for (var button : buttons)
            descriptions.add(Map.of("index", button.getIndex(), "label", button.getLabel(), "group", button.getGroup(),
                    "fontSize", button.getFontSize(), "command", button.getCommand(), "tooltip", button.getToolTip(),
                    "identity", button.toDto().toString()));
        return descriptions;
    }

    private static void verifyButtons(java.util.List<MacroButtonProperties> buttons,
                                      OfflinePf2eQualificationPlan.Derived plan, boolean gm) {
        var expected = new HashMap<String, com.google.gson.JsonObject>();
        for (var rule : plan.scenario().macros()) {
            if (rule.gm() == gm) expected.put(rule.definition().get("label").getAsString(), rule.update());
        }
        var indices = new HashSet<Integer>();
        for (var button : buttons) {
            var definition = expected.remove(button.getLabel());
            require(definition != null && indices.add(button.getIndex())
                    && button.getGroup().equals(definition.get("group").getAsString())
                    && button.getCommand().equals(definition.get("command").getAsString())
                    && button.getToolTip().equals(definition.get("tooltip").getAsString())
                    && (!definition.has("fontSize") || button.getFontSize().equals(definition.get("fontSize").getAsString())),
                    "Native macro button differs: " + button.getLabel());
        }
        require(expected.isEmpty(), "Required macro buttons missing");
    }

    private static void verifyDisposed(LibraryManager libraries) {
        require(!libraries.addOnLibraryExists(NS) && !JSMacro.isFunctionDefined("js.mt.rest_call")
                && !JSScriptEngine.hasContext(NS) && JSMacro.isFunctionDefined("js." + CONTROL + ".sentinel"),
                "Owned definitions survived, or unrelated definitions were removed");
    }

    @FunctionalInterface
    private interface PartialEvidence {
        void export() throws Exception;
    }

    private static void reportPartialEvidence(PartialEvidence evidence) {
        try {
            evidence.export();
        } catch (Exception failure) {
            System.err.println("Could not export partial evidence; native failure is recorded separately.");
            failure.printStackTrace(System.err);
        }
    }

    private static void verifyPartialExporter() {
        var event = new OfflineDeferredExecution.Event(Instant.parse("2026-01-01T00:00:00Z"),
                "onFirstInit", "example", OfflineDeferredExecution.State.FAILED, null);
        reportPartialEvidence(() -> emit("PARTIAL", Map.of(
                "properties", Map.of("example", OfflinePf2eQualificationPlan.expected(
                        net.rptools.maptool.model.gamedata.data.DataType.STRING, "retained")),
                "progress", new OfflineBulkInitialization.Progress(1, 8, 1, 8),
                "deferredTrace", java.util.List.of(event), "presentation", java.util.List.of())));
        var nativeFailure = new IllegalStateException("Representative native failure");
        nativeFailure.printStackTrace(System.err);
        reportPartialEvidence(() -> {
            throw new IllegalStateException("Representative export failure");
        });
    }

    private static void emit(String kind, Object evidence) {
        System.out.println(kind + " " + JSON.toJson(evidence));
    }
}
