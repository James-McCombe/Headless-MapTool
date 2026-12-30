// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineMapReads.Kind.*;
import static net.rptools.maptool.headless.ScopedInitializationScripts.StepKind.*;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.client.script.javascript.api.JSAPIToken;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.TokenProperty;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;

/** Builds only a test baseline, then observes native scenario reads through the real JS bridge. */
public final class OfflineMapReadProbe {
    private static final String NS = "org.headless.mapreads";
    private static final String OTHER = "org.headless.unrelated";
    private static final String ENTRY = "js." + NS + ".inspect";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String LATER = "onInit MTScript";
    private static final String CAMPAIGN = "1234567890ABCDEF1234567890ABCDEF";
    private static final String EMPTY = "11111111111111111111111111111111";
    private static final String FULL = "22222222222222222222222222222222";
    private static final String OUTSIDE = "33333333333333333333333333333333";
    private static final String AMBER = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String COBALT = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";
    private static final String EXCLUDED = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC";
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
                IsolatedNetworkGuard.reportProtectedWrites(System.err);
                System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                        IsolatedNetworkGuard.offlineNetworkChecks(), IsolatedNetworkGuard.offlineProtectedWrites());
            }));
            run(args[0], Path.of(args[1]), args[2], args[3]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(exit);
    }

    private static void seed(Campaign campaign) {
        var template = campaign.getZones().getFirst().toDto();
        campaign.setId(GUID.valueOf(CAMPAIGN));
        campaign.removeAllZones();
        var empty = Zone.fromDto(template.toBuilder().setId(EMPTY).setName("Empty Hall").setCreationTime(0).build());
        var full = Zone.fromDto(template.toBuilder().setId(FULL).setName("Populated Floor").setCreationTime(0).build());
        var outside = Zone.fromDto(template.toBuilder().setId(OUTSIDE).setName("Unrelated Room").setCreationTime(0).build());
        campaign.putZone(empty);
        campaign.putZone(full);
        campaign.putZone(outside);
        var property = new TokenProperty("Signal");
        property.setDefaultValue("default-signal");
        campaign.putTokenType("ReadFixture", List.of(property));
        OfflineInventoryFixture.withOwnedModel(campaign, full, () -> {
            full.putToken(token(AMBER, "Amber", 17, 43, 1, "α", Token.Type.PC));
            full.putToken(token(COBALT, "Cobalt", 91, -7, 2, null, Token.Type.NPC));
        });
        OfflineInventoryFixture.withOwnedModel(campaign, outside,
                () -> outside.putToken(token(EXCLUDED, "Excluded", 20, 30, 1, "outside", Token.Type.NPC)));
    }

    private static Token token(String id, String name, int x, int y, int order, String signal, Token.Type type) {
        var token = new Token();
        token.setId(GUID.valueOf(id));
        token.setName(name);
        token.setPropertyType("ReadFixture");
        token.setX(x);
        token.setY(y);
        token.setZOrder(order);
        token.setType(type);
        if (signal != null) token.setProperty("Signal", signal);
        token.setProperty("Private", "unapproved");
        return token;
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static ScopedInitializationScripts.Effects scripts(Path archive, String scenario) throws Exception {
        byte[] js;
        try (var zip = new ZipFile(archive.toFile());
                var input = zip.getInputStream(zip.getEntry("library/public/first.js"))) {
            js = input.readAllBytes();
        }
        var steps = new HashSet<>(Set.of(
                new ScopedInitializationScripts.Step(FIRST, CONTEXT, NS),
                new ScopedInitializationScripts.Step(FIRST, RESOURCE, NS + ":public/first.js"),
                new ScopedInitializationScripts.Step(FIRST, JS_REGISTER, ENTRY),
                new ScopedInitializationScripts.Step(LATER, JS_CALL, ENTRY)));
        if (scenario.equals("positive")) {
            for (String line : List.of("[r: getAllMapNames(\"json\")]", "[r: getAllMapIDs(\"json\")]",
                    "[r: getMapName(\"Populated Floor\")]", "[r: getMapName(\"" + FULL + "\")]"))
                steps.add(new ScopedInitializationScripts.Step(LATER, EVAL, line));
        } else if (scenario.equals("unknown-guid")) {
            steps.add(new ScopedInitializationScripts.Step(LATER, EVAL,
                    "[r: getMapName(\"44444444444444444444444444444444\")]"));
        }
        return new ScopedInitializationScripts.Effects(Set.of(), Set.of("public/first.js"), Set.of(NS),
                Map.of(), Set.of(ENTRY), new ScopedInitializationScripts.Replacements(Map.of(), Map.of(), Map.of()),
                new ScopedInitializationScripts.LinkedPlan(steps,
                        Map.of("public/first.js", new ScopedInitializationScripts.ResourceIdentity(js.length, hash(js))),
                        4096));
    }

    private static List<String> libraries() throws Exception {
        return new LibraryManager().getLibraries(LibraryType.ADD_ON).stream()
                .map(info -> info.namespace()).sorted().toList();
    }

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            EventQueue.invokeAndWait(() -> seed(campaign));
            var baseline = campaign.toDto();
            var id = campaign.getId().toString();
            var empty = campaign.getZone(GUID.valueOf(EMPTY));
            var full = campaign.getZone(GUID.valueOf(FULL));
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Fixture asset identity differs");

            var mapPlan = scenario.equals("missing") ? null : new OfflineMapReads.Plan(Set.of(LATER),
                    Map.of(empty.getId(), Set.of(TOKENS), full.getId(), Set.of(LOOKUP, TOKENS, ID, NAME, MAP, X, Y, PC, PROPERTY)),
                    Map.of(full.getId(), Set.of("Signal")), scenario.equals("positive")
                            ? EnumSet.allOf(OfflineMapReads.Kind.class) : Set.of(),
                    true, 30, scenario.equals("result-limit") ? 1 : 8, 1024);
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var cleanup = Duration.ofSeconds(5);
            var contract = new OfflineLibraryActivation.Scenario(prepared, empty.getId(), budget, cleanup,
                    scripts(archive, scenario), null, null, List.of(), Set.of(), Set.of(), mapPlan);
            var owner = new AtomicReference<OfflineLibraryActivation>();
            var capturedReads = new AtomicReference<OfflineMapReads.Evidence>();
            var phaseOnFailure = new AtomicReference<String>("");
            var activation = new OfflineLibraryActivation(campaign, empty, preparation, contract, result -> {
                var active = owner.get();
                require(active.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.CANCELLING,
                        "Failed read did not revoke scenario authority");
                if (active.mapReads() != null) capturedReads.set(active.mapReads().evidence());
                phaseOnFailure.set(result.phase());
            });
            owner.set(activation);
            var store = activation.datastore();
            store.createNamespace("addon:", OTHER).get(3, TimeUnit.SECONDS);
            store.setStringProperty("addon:", OTHER, "sentinel", "preserved").get(3, TimeUnit.SECONDS);
            var assets = new AtomicReference<Set<net.rptools.lib.MD5Key>>();
            var held = new AtomicReference<JSAPIToken>();
            var retainedContext = new AtomicReference<org.graalvm.polyglot.Context>();
            var report = new JsonObject();
            report.addProperty("case", scenario);
            report.addProperty("campaignBefore", hash(baseline.toByteArray()));
            if (scenario.equals("positive")) {
                System.out.println("CAMPAIGN_BEFORE " + Base64.getEncoder().encodeToString(baseline.toByteArray()));
            }
            boolean positive = scenario.equals("positive");
            boolean rejectedBeforeDispatch = Set.of("wrong-session", "wrong-campaign", "expired").contains(scenario);
            var other = scenario.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, data) : null;
            var librariesBefore = libraries();

            try {
                EventQueue.invokeAndWait(() -> {
                    assets.set(preparation.scopedAssetKeys());
                    phase("fixture baseline: empty=0 populated=2 unrelated=1");
                    switch (scenario) {
                        case "wrong-campaign" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate("another-campaign", identity));
                        case "wrong-session" -> {
                            var foreign = new OfflineLibraryActivation(campaign, empty, other, contract, null);
                            rejected(IllegalArgumentException.class, () -> foreign.activate(id, identity));
                            other.close();
                        }
                        case "expired" -> rejected(CompletionException.class,
                                () -> activation.activate(id, identity));
                        default -> activation.activate(id, identity);
                    }
                });
                if (!rejectedBeforeDispatch) {
                    var result = activation.await(Duration.ofSeconds(23));
                    phase("native read outcome " + result);
                    require(result.initialized() == positive && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Unexpected native read outcome");
                }
                if (positive) {
                    EventQueue.invokeAndWait(() -> {
                        var live = JSScriptEngine.getContexts().stream().filter(c -> c.name().equals(NS)).findFirst().orElseThrow();
                        retainedContext.set(live.context());
                        var bindings = live.context().getBindings("js");
                        var actual = JsonParser.parseString(bindings.getMember("observation").asString()).getAsJsonObject();
                        assertReads(actual, full);
                        report.add("nativeRead", actual);
                        report.add("readEvidence", GSON.toJsonTree(activation.mapReads().evidence()));
                        require(preparation.scopedAssetKeys().equals(assets.get()), "Scoped assets changed during reads");
                        held.set(bindings.getMember("held").asHostObject());
                    });
                    var libraryProperties = store.getProperties("addon:", NS).get(3, TimeUnit.SECONDS);
                    require(libraryProperties.size() == 1 && libraryProperties.stream()
                            .anyMatch(v -> v.getName().equals("internal:needsInit") && !v.asBoolean()),
                            "Read added unexpected properties to the native library store");
                    require(libraries().equals(List.of(NS)) && librariesBefore.isEmpty(),
                            "Unexpected native registration beyond fixture lifecycle");
                } else if (!rejectedBeforeDispatch) {
                    require(phaseOnFailure.get().equals(LATER), "Read rejection occurred outside its phase");
                    if (capturedReads.get() != null) report.add("readEvidence", GSON.toJsonTree(capturedReads.get()));
                }
            } finally {
                var disposal = positive || rejectedBeforeDispatch
                        ? activation.dispose(cleanup) : activation.awaitScenarioCleanup(cleanup);
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(baseline.equals(campaign.toDto()) && preparation.current() == null
                        && !new LibraryManager().addOnLibraryExists(NS) && !JSScriptEngine.hasContext(NS),
                        "Campaign or owned lifecycle state changed");
                rejected(IllegalStateException.class, preparation::scopedAssetKeys);
                if (held.get() != null) rejected(IllegalStateException.class, held.get()::getId);
                if (retainedContext.get() != null)
                    rejected(IllegalStateException.class, () -> retainedContext.get().getBindings("js"));
                rejected(IllegalStateException.class, () -> activation.activate(id, identity));
            });
            require(store.getProperty("addon:", OTHER, "sentinel").get(3, TimeUnit.SECONDS).asString().equals("preserved")
                    && !store.hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS)
                    && libraries().equals(librariesBefore), "Datastore or registration unexpectedly survived or changed");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            var after = campaign.toDto().toByteArray();
            report.addProperty("campaignAfter", hash(after));
            if (positive) {
                System.out.println("CAMPAIGN_AFTER " + Base64.getEncoder().encodeToString(after));
            }
            report.addProperty("campaignPreserved", true);
            report.addProperty("nativeDisposal", true);
            System.out.writeBytes(("MAP_READ " + GSON.toJson(report) + "\n").getBytes(StandardCharsets.UTF_8));
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static void assertReads(JsonObject result, Zone full) {
        require(result.getAsJsonArray("names").equals(GSON.toJsonTree(List.of("Empty Hall", "Populated Floor"))),
                "Native scoped map names differ");
        require(result.getAsJsonArray("ids").equals(GSON.toJsonTree(List.of(EMPTY, FULL))), "Native zone IDs differ");
        require(result.get("byName").getAsString().equals(full.getName())
                && result.get("byId").getAsString().equals(full.getName()), "Native name and ID resolution differ");
        require(result.getAsJsonArray("empty").isEmpty() && result.getAsJsonArray("currentEmpty").isEmpty(),
                "Native empty zone did not produce an empty collection");
        var tokens = result.getAsJsonArray("tokens");
        require(tokens.size() == 2 && full.getAllTokens().stream().map(t -> t.getId().toString()).toList()
                .equals(tokens.asList().stream().map(v -> v.getAsJsonObject().get("id").getAsString()).toList()),
                "Native token enumeration or ordering differs");
        for (var element : tokens) {
            var observed = element.getAsJsonObject();
            boolean amber = observed.get("id").getAsString().equals(AMBER);
            require(observed.get("id").getAsString().equals(amber ? AMBER : COBALT)
                    && observed.get("name").getAsString().equals(amber ? "Amber" : "Cobalt")
                    && observed.get("map").getAsString().equals("Populated Floor")
                    && observed.get("pc").getAsBoolean() == amber
                    && observed.get("x").getAsInt() == (amber ? 17 : 91)
                    && observed.get("y").getAsInt() == (amber ? 43 : -7)
                    && observed.get("signal").getAsString().equals(amber ? "α" : "default-signal")
                    && (amber ? observed.get("raw").getAsString().equals("α") : observed.get("raw").isJsonNull()),
                    "Native token fields or property semantics differ");
        }
    }

    private static void phase(String text) { System.err.printf("PHASE %s %s%n", Instant.now(), text); }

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
