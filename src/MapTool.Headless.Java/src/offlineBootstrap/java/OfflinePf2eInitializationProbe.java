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
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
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
        var pipe = args.length == 5 && args[4].equals("--mcp-discovery")
                ? new OfflineDiscoveryPipe(System.out) : null;
        if (pipe != null) System.setOut(System.err);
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
                boolean credits = args.length == 5 && args[4].equals("--credits");
                boolean discovery = args.length == 5 && args[4].equals("--discovery");
                boolean buttonBoundary = args.length == 5 && args[4].equals("--button-boundary");
                boolean personalButton = args.length == 5 && args[4].equals("--personal-button");
                require(args.length == 4 || credits || discovery || buttonBoundary || personalButton || pipe != null,
                        "Unexpected qualification arguments");
                run(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Long.parseLong(args[3]), meter,
                        credits, discovery, buttonBoundary, personalButton, pipe);
                if (pipe != null) pipe.finish();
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
                            OfflineFrameworkPreparationProbe.MemorySamples meter, boolean credits, boolean discovery,
                            boolean buttonBoundary, boolean personalButton, OfflineDiscoveryPipe pipe) throws Exception {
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
            var startupProcessor = MapTool.getChatProcessor();
            if (personalButton) {
                MapTool.initializeHeadlessApplication();
                var startupLibraries = new LibraryManager();
                var builtIns = startupLibraries.getLibraries(LibraryType.BUILT_IN).size();
                var processed = startupProcessor.process("Startup :)");
                require(MapTool.getClient() == null && MapTool.getServer() == null
                        && NativeContext.currentZone() == null && Window.getWindows().length == 0
                        && NativeContext.scopedOfflineCampaign() == null
                        && startupLibraries.getLibraries(LibraryType.ADD_ON).isEmpty()
                        && !JSScriptEngine.hasContext(NS) && builtIns > 0
                        && startupProcessor == MapTool.getChatProcessor()
                        && processed.contains("cp://net/rptools/maptool/client/image/smiley/emsmile.png"),
                        "Unexpected application service or lifecycle state");
                emit("APPLICATION_READY", Map.of("client", false, "server", false, "campaign", false,
                        "pf2e", false, "windows", 0, "builtInLibraries", builtIns,
                        "nativeChatTranslation", processed, "sameProcessor", true));
            }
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
                if (pipe != null) {
                    var initialized = campaign.toDto();
                    pipe.serve(campaign);
                    require(initialized.equals(campaign.toDto()) && Window.getWindows().length == 0
                            && actual.equals(snapshot(activation, campaign, "AFTER", "mcpDiscovery")),
                            "MCP discovery changed native state");
                }
                if (discovery) {
                    var initialized = campaign.toDto();
                    var task = new FutureTask<>(() -> verifyDiscovery(campaign, prepared));
                    EventQueue.invokeLater(task);
                    task.get(5, TimeUnit.SECONDS);
                    require(initialized.equals(campaign.toDto()) && Window.getWindows().length == 0
                            && actual.equals(snapshot(activation, campaign, "AFTER", "discovery")),
                            "Discovery changed native state");
                }
                if (credits) {
                    require(!NativeContext.usesOfflineTooltipPreferences(), "Offline preferences escaped the EDT");
                    var initialized = campaign.toDto();
                    var task = new FutureTask<>(() -> executeCredits(prepared));
                    EventQueue.invokeLater(task);
                    var result = task.get(5, TimeUnit.SECONDS);
                    EventQueue.invokeAndWait(() -> {});
                    require(initialized.equals(campaign.toDto()) && Window.getWindows().length == 0
                            && actual.equals(snapshot(activation, campaign, "AFTER", "credits"))
                            && !activation.datastore().getProperty("addon:", NS, "internal:needsInit")
                                    .get(3, TimeUnit.SECONDS).asBoolean(), "Credits changed native state");
                    emit("CREDITS", result);
                }
                if (buttonBoundary || personalButton) {
                    var initialized = campaign.toDto();
                    var start = new FutureTask<>(() -> {
                        MapTool.startPersonalServer(campaign);
                        return null;
                    });
                    var task = new FutureTask<>(() -> {
                        var priorZone = NativeContext.currentZone();
                        OfflineInventoryFixture.withOwnedModel(campaign, zone,
                                () -> probeButtonBoundary(campaign, prepared, personalButton));
                        require(NativeContext.currentZone() == priorZone && NativeContext.scopedOfflineCampaign() == null,
                                "Button scope leaked native model context");
                        return null;
                    });
                    try {
                        if (personalButton) {
                            EventQueue.invokeLater(start);
                            start.get(5, TimeUnit.SECONDS);
                            require(startupProcessor == MapTool.getChatProcessor(),
                                    "Personal session replaced the application chat processor");
                        }
                        EventQueue.invokeLater(task);
                        task.get(5, TimeUnit.SECONDS);
                    } finally {
                        if (personalButton) EventQueue.invokeAndWait(() -> {
                            if (!MapTool.isPersonalServer()) return;
                            var client = MapTool.getClient();
                            var server = MapTool.getServer();
                            MapTool.closeHeadlessPersonalServer();
                            require(client.getState() == net.rptools.maptool.client.MapToolClient.State.Closed
                                    && !client.getConnection().isAlive()
                                    && server.getState() == net.rptools.maptool.server.MapToolServer.State.Stopped
                                    && MapTool.getClient() == null && MapTool.getServer() == null,
                                    "Native personal session survived shutdown");
                            emit("PERSONAL_DISPOSAL", Map.of("client", client.getState(), "server", server.getState(),
                                    "directConnectionAlive", client.getConnection().isAlive()));
                        });
                    }
                    require(initialized.equals(campaign.toDto()) && Window.getWindows().length == 0
                            && actual.equals(snapshot(activation, campaign, "AFTER", "buttonBoundary"))
                            && !activation.datastore().getProperty("addon:", NS, "internal:needsInit")
                                    .get(3, TimeUnit.SECONDS).asBoolean(), "Button attempt changed native state");
                }
                var disposed = activation.dispose(CLEANUP);
                emit("NATIVE_DISPOSAL", disposed);
                require(disposed.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Successful activation cleanup incomplete");
                activation = null;
                verifyDisposed(libraries);
                if (personalButton) require(startupProcessor == MapTool.getChatProcessor(),
                        "Application chat processor was discarded during native session disposal");
                if (credits) EventQueue.invokeAndWait(() -> require(!NativeContext.usesOfflineTooltipPreferences(),
                        "Offline preferences survived disposal"));
            } finally {
                if (activation != null) emit("NATIVE_DISPOSAL", activation.dispose(CLEANUP));
                EventQueue.invokeAndWait(preparation::close);
            }
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
        }
    }

    private static Object verifyDiscovery(net.rptools.maptool.model.Campaign campaign,
                                          OfflineLibraryPreparation.Prepared prepared) {
        var context = Map.<String, Object>of("mapId", "", "tokenIds", java.util.List.of());
        var counts = new java.util.LinkedHashMap<String, Object>();
        for (var expected : Map.of("addon", 57, "gm", 50, "campaign", 1).entrySet()) {
            var scope = expected.getKey();
            var query = new com.google.gson.JsonObject();
            query.addProperty("scope", scope);
            if (scope.equals("addon")) query.addProperty("namespace", NS);
            var list = JSON.toJsonTree(NativeMacroDiscovery.execute("list_macros", campaign, context, query))
                    .getAsJsonObject().getAsJsonArray("macros");
            require(list.size() == expected.getValue(), "Wrong macro inventory: " + scope);
            var identity = list.asList().stream().map(com.google.gson.JsonElement::getAsJsonObject)
                    .filter(entry -> !scope.equals("addon") || entry.get("name").getAsString().equals("Credits"))
                    .findFirst().orElseThrow();
            var inspect = new com.google.gson.JsonObject();
            inspect.addProperty("category", scope);
            for (var key : scope.equals("addon") ? java.util.List.of("namespace", "version", "assetKey", "name")
                    : java.util.List.of("index", "id")) inspect.add(key, identity.get(key));
            var result = JSON.toJsonTree(NativeMacroDiscovery.execute("inspect_macro", campaign, context, inspect))
                    .getAsJsonObject();
            var definition = result.getAsJsonObject("definition");
            if (scope.equals("addon")) {
                require(definition.get("macro").getAsString().equals(prepared.library().getMTScriptMacroInfo("Credits")
                        .join().orElseThrow().macro()), "Public macro source differs");
                inspect.addProperty("assetKey", "wrong");
                try {
                    NativeMacroDiscovery.execute("inspect_macro", campaign, context, inspect);
                    throw new IllegalStateException("Wrong asset key accepted");
                } catch (IllegalArgumentException expectedRejection) {
                    // Stale identity must not resolve to another definition.
                }
            } else {
                require(definition.has("command"), "Button definition missing command");
            }
            counts.put(scope, list.size());
        }
        for (var entry : Map.of("javascript", "js.ca.pz2e.build_credits",
                "user_defined", "ca.pz2e.Credits", "native", "getLibProperty").entrySet()) {
            var query = new com.google.gson.JsonObject();
            query.addProperty("kind", entry.getKey());
            var list = JSON.toJsonTree(NativeMacroDiscovery.execute("list_functions", campaign, context, query))
                    .getAsJsonObject().getAsJsonArray("functions");
            query.addProperty("name", entry.getValue());
            var function = JSON.toJsonTree(NativeMacroDiscovery.execute("inspect_function", campaign, context, query));
            require(list.contains(function), "Function identity does not round-trip");
            if (entry.getKey().equals("javascript"))
                require(list.asList().stream().filter(item -> item.getAsJsonObject().get("name").getAsString()
                        .matches("js\\.(ca\\.pz2e\\..+|mt\\.rest_call)")).count() == 134,
                        "Unexpected framework JavaScript registrations");
            counts.put(entry.getKey(), list.size());
        }
        emit("DISCOVERY", counts);
        return counts;
    }

    private static void probeButtonBoundary(net.rptools.maptool.model.Campaign campaign,
                                            OfflineLibraryPreparation.Prepared prepared, boolean personalButton) {
        var zone = NativeContext.currentZone();
        require(EventQueue.isDispatchThread() && MapTool.getFrame() == null
                && (MapTool.getClient() != null) == personalButton
                && NativeContext.scopedOfflineCampaign() == campaign && zone == campaign.getZones().getFirst(),
                "Expected the owned windowless native campaign and zone on the EDT");
        var context = Map.<String, Object>of("mapId", zone.getId().toString(), "tokenIds", java.util.List.of());
        var query = new com.google.gson.JsonObject();
        query.addProperty("scope", "gm");
        var list = JSON.toJsonTree(NativeMacroDiscovery.execute("list_macros", campaign, context, query))
                .getAsJsonObject().getAsJsonArray("macros");
        require(list.size() == 50, "Unexpected native GM button inventory");
        var matches = list.asList().stream().map(com.google.gson.JsonElement::getAsJsonObject)
                .filter(entry -> entry.get("label").getAsString().equals("<b>Compendium</b>")).toList();
        require(matches.size() == 1, "Expected one Compendium GM button");
        var identity = matches.getFirst();
        var inspect = new com.google.gson.JsonObject();
        inspect.addProperty("category", "gm");
        inspect.add("index", identity.get("index"));
        inspect.add("id", identity.get("id"));
        var result = JSON.toJsonTree(NativeMacroDiscovery.execute("inspect_macro", campaign, context, inspect))
                .getAsJsonObject();
        var button = campaign.getGmMacroButtonPropertiesArray().stream()
                .filter(entry -> entry.getIndex() == identity.get("index").getAsInt()
                        && entry.getMacroUUID().equals(identity.get("id").getAsString()))
                .findFirst().orElseThrow();
        require(button.getCommand().equals(result.getAsJsonObject("definition").get("command").getAsString())
                && button.getAutoExecute() && !button.getIncludeLabel(), "Unexpected native button configuration");
        emit("BUTTON", Map.of("discovery", result, "nativeIdentity", button.toDto().toString(),
                "edt", EventQueue.isDispatchThread(), "frameAvailable", MapTool.getFrame() != null,
                "clientAvailable", MapTool.getClient() != null, "currentZoneId", zone.getId().toString()));
        if (personalButton) {
            var client = MapTool.getClient();
            var server = MapTool.getServer();
            var player = MapTool.getPlayer();
            require(MapTool.isPersonalServer() && server.getPort() == -1
                    && client.getState() == net.rptools.maptool.client.MapToolClient.State.Connected
                    && client.getCampaign() == campaign && client.getPlayer() == player && player.isGM()
                    && server.getPlayerDatabase() instanceof net.rptools.maptool.model.player.PersonalServerPlayerDatabase db
                    && db.getPlayer() == player,
                    "Native personal client and player are inconsistent");
            emit("PERSONAL_SESSION", Map.of("client", client.getState(), "role", player.getRole(),
                    "effectiveRole", player.getEffectiveRole(), "sameNativePlayer", true,
                    "campaign", campaign.getId().toString(), "port", server.getPort()));
            var observations = new ArrayList<NativePresentation.Observation>();
            var bridge = MacroJavaScriptBridge.getInstance();
            var previous = bridge.getVariableResolver();
            try (var scope = new NativePresentation.Scope(prepared.library(), observations, "personalButton")) {
                button.executeMacro();
            } finally {
                emit("BUTTON_RESULT", Map.of("observations", observations,
                        "resolverRestored", bridge.getVariableResolver() == previous));
            }
            return;
        }
        try {
            button.executeMacro();
        } catch (NullPointerException failure) {
            failure.printStackTrace(System.err);
            var frames = failure.getStackTrace();
            var first = frames[0];
            var message = String.valueOf(failure.getMessage());
            boolean frameFailure = first.getClassName().equals(MacroButtonProperties.class.getName())
                    && first.getMethodName().equals("executeCommand")
                    && message.contains("MapTool.getFrame()")
                    && (message.contains("getCommandPanel()") || message.contains("getCurrentZoneRenderer()"));
            boolean playerFailure = first.getClassName().equals(MapTool.class.getName())
                    && first.getMethodName().equals("getPlayer")
                    && frames[1].getClassName().equals(MacroButtonProperties.class.getName())
                    && frames[1].getMethodName().equals("executeCommand") && message.contains("MapTool.client");
            require(frameFailure || playerFailure, "Unexpected native button failure");
            emit("BUTTON_BOUNDARY", Map.of("exception", failure.getClass().getName(), "message", message,
                    "stack", java.util.Arrays.stream(frames).map(StackTraceElement::toString).toList(),
                    "playerLookupReached", playerFailure, "commitCommandReached", false,
                    "macroManagerReached", false, "runMacroReached", false));
            return;
        }
        throw new IllegalStateException("Button crossed the expected native failure boundary");
    }

    private static Map<String, Object> executeCredits(OfflineLibraryPreparation.Prepared prepared) throws Exception {
        require(NativeContext.usesOfflineTooltipPreferences(), "Offline tooltip preferences unavailable");
        var library = prepared.library();
        require(new LibraryManager().getLibrary(NS).orElseThrow() == library
                && prepared.identity().equals(OfflineLibraryPreparation.REVIEWED_FRAMEWORK)
                && JSMacro.isFunctionDefined("js.ca.pz2e.build_credits"), "Wrong initialized library");
        var inventory = new ArrayList<Map<String, Object>>();
        for (var name : prepared.storedMacros()) {
            var info = library.getMTScriptMacroInfo(name).join().orElseThrow();
            var function = NS + "." + name;
            require(name.equals(info.name()) && UserDefinedMacroFunctions.getInstance().isFunctionDefined(function),
                    "Missing native registration " + function);
            inventory.add(Map.of("target", name + "@Lib:" + NS, "function", function, "definition", info,
                    "path", "mtscript/public/" + name + ".mts"));
        }
        emit("INVENTORY", inventory);
        var macro = library.getMTScriptMacroInfo("Credits").join().orElseThrow();
        var digest = MessageDigest.getInstance("SHA-256");
        require(macro.trusted() && HexFormat.of().withUpperCase().formatHex(
                digest.digest(macro.macro().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .equals("E963141C5DA492C165C8FD117F137EBD051A91DD05DA55EEB7F2DBC9877FA65A"),
                "Unreviewed Credits definition");
        var target = macro.name() + "@Lib:" + NS;
        var bridge = MacroJavaScriptBridge.getInstance();
        var previous = bridge.getVariableResolver();
        var resolver = new MapToolVariableResolver(null);
        var observations = new ArrayList<NativePresentation.Observation>();
        String output;
        try (var scope = new NativePresentation.Scope(library, observations, "credits");
             var binding = bridge.bindLinkedResolver(resolver)) {
            require(bridge.getVariableResolver() == resolver, "Resolver binding missing");
            output = MapTool.getParser().runMacro(resolver, null, target, "", true);
        }
        require(bridge.getVariableResolver() == previous && observations.size() == 1
                && !observations.getFirst().blocksReadiness(), "Unexpected resolver or presentation state");
        var frame = observations.getFirst().details();
        require("FRAME".equals(frame.get("kind")) && Boolean.TRUE.equals(frame.get("html5"))
                && "Credits".equals(frame.get("macro")) && "Credits".equals(frame.get("name"))
                && ("lib:" + NS).equalsIgnoreCase((String) frame.get("macroLocation"))
                && !frame.containsKey("tokenId") && new NativePresentation.FrameOptions(
                        "Credits", "Credits", 300, 600, false, false, null).equals(frame.get("options")),
                "Unexpected Credits frame");
        var document = org.jsoup.Jsoup.parse((String) frame.get("html"));
        var css = "lib://ca.pz2e/css/argrinyxia.css";
        require(document.select("h1").text().equals("Credits") && document.select("[href], [src]").size() == 1
                && css.equals(document.select("link[rel=stylesheet]").attr("href")), "Unexpected Credits body");
        var asset = library.getLibraryData().join().getStaticData("public" + java.net.URI.create(css).getPath())
                .join().asAsset().getData();
        var cssHash = HexFormat.of().withUpperCase().formatHex(digest.digest(asset));
        require(asset.length == 5575 && cssHash.equals(
                "1149BC9CE719721C6075E6F96D1A03F6C7045C903AD1F9957E54EB217D6E2E6D"),
                "Credits stylesheet changed");
        return Map.of("target", target, "arguments", "", "output", output,
                "macro.return", resolver.getVariable("macro.return"), "frame", frame,
                "stylesheet", css, "stylesheetSha256", cssHash, "resolverRestored", true,
                "campaign", prepared.campaignId(), "identity", prepared.identity());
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
