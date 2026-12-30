// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineBulkInitialization.Category.*;
import static net.rptools.maptool.model.gamedata.data.DataType.*;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import java.util.zip.ZipFile;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.library.LibraryManager;

/** Uses reviewed native initialization callbacks and reads the resulting native datastore directly. */
public final class OfflineBulkDatastoreProbe {
    private static final String NS = "org.headless.bulk";
    private static final String OTHER = "org.headless.unrelated";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String LATER = "onInit MTScript";
    private static final String SELECTION = """
            {"enabled":["starter","homebrew"]}""";
    private static final String GLOSSARY = """
            {"base":"雪","nested":{"items":[1,"002",true,null]}}""";
    private static final String FULL_GLOSSARY = """
            {"base":"雪","nested":{"items":[1,"002",true,null]},"added":"élan"}""";
    private static final String THEMES = """
            {"dark":{"accent":"紫"}}""";
    private static final String FULL_THEMES = """
            {"dark":{"accent":"紫"},"light":{"accent":"blue"}}""";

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

    private static OfflineBulkInitialization.Write create(String phase, String key, DataType type) {
        return new OfflineBulkInitialization.Write(phase, key, CREATE, type);
    }

    private static OfflineBulkInitialization.Resource resource(ZipFile zip, String phase,
                                                              String path, boolean badIdentity) throws Exception {
        var entry = zip.getEntry("library/" + path);
        try (var input = zip.getInputStream(entry)) {
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));
            return new OfflineBulkInitialization.Resource(phase, path, Math.toIntExact(entry.getSize()),
                    badIdentity ? "0".repeat(64) : digest);
        }
    }

    private static OfflineBulkInitialization.Plan plan(Path archive, String scenario) throws Exception {
        try (var zip = new ZipFile(archive.toFile())) {
            var first = resource(zip, FIRST, "public/first.js", scenario.equals("resource-identity"));
            var later = resource(zip, LATER, "public/init.js", false);
            return new OfflineBulkInitialization.Plan(Set.of(first, later),
                    Set.of(new OfflineBulkInitialization.Read(LATER, "glossary"),
                           new OfflineBulkInitialization.Read(LATER, "themes"),
                           new OfflineBulkInitialization.Read(LATER, "enabledSources")),
                    Set.of(create(FIRST, "glossary", JSON_OBJECT), create(FIRST, "themes", JSON_OBJECT),
                           create(FIRST, "enabledSources", JSON_OBJECT), create(FIRST, "count", LONG),
                           create(FIRST, "ratio", DOUBLE), create(FIRST, "bulkA", JSON_OBJECT),
                           new OfflineBulkInitialization.Write(LATER, "glossary", UPDATE, JSON_OBJECT),
                           new OfflineBulkInitialization.Write(LATER, "themes", UPDATE, JSON_OBJECT),
                           create(LATER, "bulkB", JSON_OBJECT), create(LATER, "bulkC", JSON_OBJECT),
                           create(LATER, "completion", STRING)),
                    scenario.equals("resource-limit") ? first.bytes() - 1 : first.bytes() + later.bytes(),
                    scenario.equals("aggregate") ? 60 : 57_000_000,
                    scenario.equals("oversize") ? 100 : 34_000_000,
                    scenario.equals("write-limit") ? 1 : 11);
        }
    }

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        phase("bootstrap");
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var zone = campaign.getZones().getFirst();
            var baseline = campaign.toDto();
            var id = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Fixture asset identity differs");

            var resources = Set.of("public/first.js", "public/init.js");
            var effects = new ScopedInitializationScripts.Effects(resources, resources, Set.of(), Map.of(), Set.of());
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(23);
            var review = plan(archive, scenario);
            if (scenario.startsWith("scenario-")) {
                runScenario(scenario, assetKey, campaign, zone, preparation, prepared, effects, review, budget);
                return;
            }
            var activation = scenario.equals("missing")
                    ? new OfflineLibraryActivation(campaign, zone, preparation, identity, effects, budget)
                    : new OfflineLibraryActivation(campaign, zone, preparation, identity, effects, budget, review);
            var store = activation.datastore();
            store.createNamespace("addon:", OTHER).get(3, TimeUnit.SECONDS);
            store.setStringProperty("addon:", OTHER, "sentinel", "preserved").get(3, TimeUnit.SECONDS);
            require(!store.hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS), "Unexpected owned baseline");
            boolean preflight = Set.of("wrong-campaign", "wrong-library", "wrong-session", "expired").contains(scenario);
            boolean positive = scenario.equals("positive");
            boolean partial = scenario.equals("partial");
            var other = scenario.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, data) : null;
            long start = System.nanoTime();

            try {
                EventQueue.invokeAndWait(() -> {
                    phase("activation request " + scenario);
                    switch (scenario) {
                        case "wrong-campaign" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate("another-campaign", identity));
                        case "wrong-library" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate(id, new OfflineLibraryPreparation.Identity(
                                        sha, OTHER, "1.0.0")));
                        case "wrong-session" -> {
                            var unprepared = new OfflineLibraryActivation(campaign, zone, other, identity, effects,
                                    budget, review);
                            rejected(IllegalArgumentException.class, () -> unprepared.activate(id, identity));
                            other.close();
                        }
                        case "expired" -> rejected(CompletionException.class, () -> activation.activate(id, identity));
                        default -> activation.activate(id, identity);
                    }
                    if (preflight) require(!new LibraryManager().addOnLibraryExists(NS), "Rejected grant registered");
                });

                if (!preflight) {
                    var result = activation.await(Duration.ofSeconds(25));
                    phase("qualification outcome " + result);
                    require(result.registered() && result.initialized() == positive && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Incorrect completion state");
                    if (partial) require(result.phase().equals(LATER), "Deliberate failure was outside phase two");
                    EventQueue.invokeAndWait(() -> rejected(IllegalStateException.class,
                            () -> activation.activate(id, identity)));
                }
                long activationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

                var progress = activation.bulk() == null
                        ? new OfflineBulkInitialization.Progress(0, 0, 0, 0) : activation.bulk().progress();
                var permitted = switch (scenario) {
                    case "positive" -> 11;
                    case "partial" -> 7;
                    case "incomplete" -> 10;
                    case "oversize" -> 5;
                    case "replay", "unrelated", "aggregate", "write-limit" -> 1;
                    default -> 0;
                };
                require(progress.writes() == permitted, "Unexpected completed writes " + progress);
                var properties = new java.util.TreeMap<String, String>();
                long retained = 0;
                for (var value : store.getProperties("addon:", NS).get(3, TimeUnit.SECONDS)) {
                    String key = value.getName();
                    if (key.startsWith("internal:")) continue;
                    properties.put(key, value.getDataType().name());
                    if (key.startsWith("bulk")) {
                        int size = positive ? (key.equals("bulkA") ? 32_526_000 : 11_567_000) : 128;
                        String body = value.asJsonObject().get("payload").getAsString();
                        int expected = key.equals("bulkA") ? 'x' : 'y';
                        require(body.length() == size && body.chars().allMatch(c -> c == expected),
                                "Native bulk payload differs " + key);
                        retained += size + "{\"payload\":\"\"}".length();
                    } else {
                        String text = switch (value.getDataType()) {
                            case JSON_OBJECT -> value.asJsonObject().toString();
                            case STRING -> value.asString();
                            case LONG -> Long.toString(value.asLong());
                            case DOUBLE -> Double.toString(value.asDouble());
                            default -> throw new AssertionError("Unexpected native property type");
                        };
                        retained += text.getBytes(StandardCharsets.UTF_8).length;
                    }
                }
                if (positive || partial || scenario.equals("incomplete")) {
                    require(properties.keySet().equals(positive
                            ? Set.of("glossary", "themes", "enabledSources", "count", "ratio", "bulkA",
                                     "bulkB", "bulkC", "completion")
                            : partial ? Set.of("glossary", "themes", "enabledSources", "count", "ratio", "bulkA")
                                      : Set.of("glossary", "themes", "enabledSources", "count", "ratio", "bulkA", "bulkB", "bulkC")),
                            "Unexpected owned property inventory " + properties);
                    json(store, "glossary", FULL_GLOSSARY);
                    json(store, "themes", partial ? THEMES : FULL_THEMES);
                    json(store, "enabledSources", SELECTION);
                    require(get(store, NS, "count").asLong() == 42 && get(store, NS, "ratio").asDouble() == 1.25,
                            "Native numeric conversion differs");
                    require(get(store, NS, "internal:needsInit").getDataType() == BOOLEAN
                            && !get(store, NS, "internal:needsInit").asBoolean(), "Wrong first-init flag");
                    if (positive)
                        require(get(store, NS, "completion").asString().equals("both-phases"), "Missing completion marker");
                    else
                        require(get(store, NS, "completion").isUndefined(), "Failure reported complete");
                } else {
                    require(properties.size() == permitted, "Rejected case changed unexpected properties");
                    if (permitted == 1) json(store, "glossary", GLOSSARY);
                }

                require(get(store, OTHER, "sentinel").asString().equals("preserved")
                        && baseline.equals(campaign.toDto()), "Unrelated state changed");
                System.out.println("BULK " + new Gson().toJson(Map.ofEntries(
                        Map.entry("case", scenario), Map.entry("activationMillis", activationMillis),
                        Map.entry("resources", progress.resources()), Map.entry("resourceBytes", progress.resourceBytes()),
                        Map.entry("writes", progress.writes()), Map.entry("writeBytes", progress.writeBytes()),
                        Map.entry("retainedBytes", retained), Map.entry("nativePropertyTypes", properties))));
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }
            EventQueue.invokeAndWait(() -> {
                require(!new LibraryManager().addOnLibraryExists(NS) && preparation.current() == null,
                        "Owned library or preparation survived");
                rejected(IllegalStateException.class, preparation::scopedAssetKeys);
                rejected(IllegalStateException.class, () -> activation.activate(id, identity));
                if (activation.bulk() != null) {
                    try {
                        activation.bulk().write(prepared.library(), "completion", "after-disposal");
                        throw new AssertionError("Write after disposal was allowed");
                    } catch (java.util.concurrent.CancellationException expected) {
                        phase("post-disposal write rejected");
                    } catch (net.rptools.parser.ParserException error) {
                        throw new AssertionError("Unexpected disposal rejection", error);
                    }
                }
            });
            require(!store.hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS)
                    && get(store, OTHER, "sentinel").asString().equals("preserved"),
                    "Owned datastore survived disposal or unrelated namespace changed");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static void runScenario(String scenario, String assetKey, Campaign campaign, Zone zone,
                                    OfflineLibraryPreparation preparation, OfflineLibraryPreparation.Prepared prepared,
                                    ScopedInitializationScripts.Effects effects, OfflineBulkInitialization.Plan review,
                                    Duration budget) throws Exception {
        var rule = new NativePresentation.Rule(LATER, "init", "Reviewed scenario");
        var cleanup = Duration.ofSeconds(5);
        String campaignId = campaign.getId().toString();
        var approvedZone = scenario.equals("scenario-target") ? new GUID() : zone.getId();
        var contract = new OfflineLibraryActivation.Scenario(prepared, approvedZone, budget, cleanup, effects,
                review, null, java.util.List.of(), Set.of(rule), Set.of());
        var owner = new AtomicReference<OfflineLibraryActivation>();
        var observed = new AtomicReference<OfflineBulkInitialization.Progress>();
        var activation = new OfflineLibraryActivation(campaign, zone, preparation, contract, result -> {
            var session = owner.get();
            require(session.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.CANCELLING
                    && result.outcome() == OfflineLibraryActivation.Outcome.FAILED,
                    "Failure evidence collected before authority was revoked");
            try {
                json(session.datastore(), "enabledSources", SELECTION);
                json(session.datastore(), "glossary", FULL_GLOSSARY);
                observed.set(session.bulk().progress());
                phase("scenario revoked before bounded readback " + observed.get());
            } catch (Exception error) {
                throw new AssertionError("Native scenario failure readback failed", error);
            }
        });
        owner.set(activation);
        var baseline = campaign.toDto();
        boolean positive = scenario.equals("scenario-success");
        boolean targetRejected = scenario.equals("scenario-target");
        var start = System.nanoTime();
        EventQueue.invokeAndWait(() -> {
            if (targetRejected)
                rejected(IllegalArgumentException.class, () -> activation.activate(campaignId, prepared.identity()));
            else
                activation.activate(campaignId, prepared.identity());
        });

        OfflineBulkInitialization.Progress progress;
        if (targetRejected) {
            require(activation.completedResult() == null && observed.get() == null, "Rejected target acquired authority");
            progress = activation.bulk().progress();
            require(activation.dispose(cleanup).state() == OfflineLibraryActivation.Lifecycle.DISPOSED,
                    "Rejected scenario cleanup failed");
        } else {
            var result = activation.await(Duration.ofSeconds(25));
            require(result.initialized() == positive && result.outcome() == (positive
                    ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                    "Unexpected scenario outcome " + result);
            if (positive) {
                require(observed.get() == null && activation.presentations().size() == 1
                        && activation.presentations().getFirst().html().contains("Scenario complete"),
                        "Required scenario presentation missing");
                json(activation.datastore(), "enabledSources", SELECTION);
                require(get(activation.datastore(), NS, "completion").asString().equals("both-phases"),
                        "Required scenario datastore completion missing");
                progress = activation.bulk().progress();
                require(progress.writes() == 11, "Bulk effects escaped their shared scenario");
                require(activation.dispose(cleanup).state() == OfflineLibraryActivation.Lifecycle.DISPOSED,
                        "Successful scenario cleanup failed");
            } else {
                // Observe scheduled cleanup without requesting it in this test.
                require(activation.awaitScenarioCleanup(cleanup).state() == OfflineLibraryActivation.Lifecycle.DISPOSED,
                        "Failed scenario did not initiate its cleanup");
                progress = observed.get();
                require(progress != null && progress.writes() == (scenario.equals("scenario-partial") ? 7 : 11),
                        "Unexpected failure readback before disposal");
            }
        }
        EventQueue.invokeAndWait(() -> {
            require(activation.presentations().isEmpty() && !new LibraryManager().addOnLibraryExists(NS)
                    && preparation.current() == null && baseline.equals(campaign.toDto()),
                    "Scenario left native state or pending presentation");
            rejected(IllegalStateException.class, () -> activation.activate(campaignId, prepared.identity()));
        });
        require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                "Scenario-owned datastore survived");
        require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                "Unexpected guarded I/O");
        System.out.println("BULK " + new Gson().toJson(Map.of("case", scenario, "writes", progress.writes(),
                "resources", progress.resources(), "resourceBytes", progress.resourceBytes(),
                "writeBytes", progress.writeBytes(), "elapsedMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                "automaticCleanup", !positive && !targetRejected)));
        System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, campaignId, assetKey);
    }

    private static DataValue get(DataStore store, String ns, String key) throws Exception {
        return store.getProperty("addon:", ns, key).get(3, TimeUnit.SECONDS);
    }

    private static void json(DataStore store, String key, String expected) throws Exception {
        var value = get(store, NS, key);
        require(value.getDataType() == JSON_OBJECT && value.asJsonObject().equals(JsonParser.parseString(expected)),
                "Native JSON differs " + key);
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
