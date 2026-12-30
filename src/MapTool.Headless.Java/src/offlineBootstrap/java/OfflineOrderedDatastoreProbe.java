// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineBulkInitialization.Category.CREATE;
import static net.rptools.maptool.headless.OfflineBulkInitialization.Category.UPDATE;
import static net.rptools.maptool.model.gamedata.data.DataType.JSON_ARRAY;
import static net.rptools.maptool.model.gamedata.data.DataType.JSON_OBJECT;
import static net.rptools.maptool.model.gamedata.data.DataType.STRING;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import net.rptools.maptool.headless.OfflineBulkInitialization.Category;
import net.rptools.maptool.headless.OfflineBulkInitialization.OrderedWrite;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.parser.ParserException;

/** Runs native callback writes, with independent host-side snapshots after success or revocation. */
public final class OfflineOrderedDatastoreProbe {
    private static final String NS = "org.headless.ordered";
    private static final String OTHER = "org.headless.unrelated";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String LATER = "onInit MTScript";
    private static final String INITIAL = "[\"starter\",\"\u96ea\",\"002\"]";
    private static final String DEFAULT = "[\"framework-default\"]";
    private static final String OBJECTS = """
            [{"id":"\u00e9","mix":[1,"1",2.5,true,null],"empty":[]},{"id":"second"}]""";
    private static final String GLOSSARY = "{\"a\":{\"items\":[1,\"1\",[]]}}";
    private static final String THEMES = "{\"a\":{\"accent\":\"\u7d2b\"}}";
    private static final String MERGED_GLOSSARY = "{\"a\":{\"items\":[1,\"1\",[]]},\"b\":\"\u00e9lan\"}";
    private static final String MERGED_THEMES = "{\"a\":{\"accent\":\"\u7d2b\"},\"b\":{\"accent\":\"blue\"}}";
    private static final String FIRST_RESOURCE = "public/first.js";
    private static final String LATER_RESOURCE = "public/init.js";
    private static final Duration CLEANUP = Duration.ofSeconds(5);
    private static final Set<String> PREFLIGHT = Set.of("wrong-campaign", "wrong-session", "wrong-library", "expired");

    record Snapshot(OfflineBulkInitialization.Progress progress, Map<String, DataType> types,
                    JsonObject values, int retainedBytes, boolean needsInit) {}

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

    private static void run(String test, Path archive, String sha, String assetKey) throws Exception {
        var directory = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(directory);
            var zone = campaign.getZones().getFirst();
            var baseline = campaign.toDto();
            var campaignId = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, directory);
            var prepared = preparation.prepareActivationFixture(archive, identity, campaignId);
            require(assetKey.equals(prepared.nativeAssetKey()), "Wrong fixture asset identity");
            var paths = Set.of(FIRST_RESOURCE, LATER_RESOURCE);
            var effects = new ScopedInitializationScripts.Effects(paths, paths, Set.of(), Map.of(), Set.of());
            var plan = test.equals("missing") ? null : plan(archive, test);
            var execution = test.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(23);
            var scenario = new OfflineLibraryActivation.Scenario(prepared, zone.getId(), execution,
                    CLEANUP, effects, plan, null, List.of(), Set.of(), Set.of());
            var activationRef = new AtomicReference<OfflineLibraryActivation>();
            var beforeCleanup = new AtomicReference<Snapshot>();
            var activation = new OfflineLibraryActivation(campaign, zone, preparation, scenario, failure -> {
                var owner = activationRef.get();
                require(failure.outcome() == OfflineLibraryActivation.Outcome.FAILED
                        && owner.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.CANCELLING,
                        "Failure readback began before revocation");
                expectRevoked(owner, prepared);
                try {
                    beforeCleanup.set(snapshot(owner));
                } catch (Exception error) {
                    throw new AssertionError("Could not capture failure state", error);
                }
            });
            activationRef.set(activation);
            var store = activation.datastore();
            store.createNamespace("addon:", OTHER).get(3, TimeUnit.SECONDS);
            store.setStringProperty("addon:", OTHER, "sentinel", "preserved").get(3, TimeUnit.SECONDS);
            require(!store.hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS), "Unexpected owned baseline");
            var foreign = test.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, directory) : null;
            var start = System.nanoTime();
            EventQueue.invokeAndWait(() -> {
                switch (test) {
                    case "wrong-campaign" -> reject(IllegalArgumentException.class,
                            () -> activation.activate("foreign-campaign", identity));
                    case "wrong-library" -> reject(IllegalArgumentException.class,
                            () -> activation.activate(campaignId,
                                new OfflineLibraryPreparation.Identity(sha, OTHER, "1.0.0")));
                    case "wrong-session" -> {
                        var wrong = new OfflineLibraryActivation(campaign, zone, foreign, scenario, null);
                        reject(IllegalArgumentException.class, () -> wrong.activate(campaignId, identity));
                        foreign.close();
                    }
                    case "expired" -> reject(CompletionException.class, () -> activation.activate(campaignId, identity));
                    default -> activation.activate(campaignId, identity);
                }
            });

            boolean positive = test.equals("positive");
            boolean preflight = PREFLIGHT.contains(test);
            long activationMillis;
            Snapshot observed;
            if (preflight) {
                require(activation.completedResult() == null && !new LibraryManager().addOnLibraryExists(NS),
                        "Rejected grant dispatched callbacks");
                observed = snapshot(activation);
                activationMillis = elapsed(start);
                dispose(activation.dispose(CLEANUP));
            } else {
                var result = activation.await(Duration.ofSeconds(25));
                activationMillis = elapsed(start);
                require(result.outcome() == (positive ? OfflineLibraryActivation.Outcome.INITIALIZED
                        : OfflineLibraryActivation.Outcome.FAILED) && result.initialized() == positive,
                        "Unexpected native completion " + result);
                if (positive) {
                    require(new LibraryManager().addOnLibraryExists(NS), "Owned library registration missing");
                    observed = snapshot(activation);
                    EventQueue.invokeAndWait(() -> expectRevoked(activation, prepared));
                    dispose(activation.dispose(CLEANUP));
                } else {
                    observed = beforeCleanup.get();
                    dispose(activation.awaitScenarioCleanup(CLEANUP));
                }
            }
            require(observed != null, "Missing bounded native snapshot");
            assertSnapshot(test, observed);
            EventQueue.invokeAndWait(() -> {
                expectRevoked(activation, prepared);
                reject(IllegalStateException.class, () -> activation.activate(campaignId, identity));
                require(preparation.current() == null && !new LibraryManager().addOnLibraryExists(NS)
                        && baseline.equals(campaign.toDto()), "Unexpected surviving native state");
                reject(IllegalStateException.class, preparation::scopedAssetKeys);
            });
            require(!store.hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS)
                    && store.getProperty("addon:", OTHER, "sentinel").get(3, TimeUnit.SECONDS).asString()
                            .equals("preserved"), "Cleanup changed the wrong namespace");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0
                    && IsolatedNetworkGuard.offlineProtectedWrites() == 0, "Unexpected guarded I/O");
            var report = Map.of("case", test, "snapshot", observed, "activationMillis", activationMillis,
                    "elapsedMillis", elapsed(start), "automaticCleanup", !positive && !preflight,
                    "finalNamespaceRemoved", true, "finalDatastoreBytes", 0);
            System.out.writeBytes(("ORDERED " + new Gson().toJson(report) + "\n").getBytes(StandardCharsets.UTF_8));
            System.out.printf("PASS %s assetKey=%s%n", test, assetKey);
        }
    }

    private static OfflineBulkInitialization.Plan plan(Path archive, String test) throws Exception {
        try (var zip = new ZipFile(archive.toFile())) {
            var first = resource(zip, FIRST, FIRST_RESOURCE);
            var later = resource(zip, LATER, LATER_RESOURCE);
            return new OfflineBulkInitialization.Plan(Set.of(first, later),
                    Set.of(new OfflineBulkInitialization.Read(LATER, "enabledSources"),
                           new OfflineBulkInitialization.Read(LATER, "glossary"),
                           new OfflineBulkInitialization.Read(LATER, "themes")),
                    List.of(rule(test.equals("wrong-phase") ? LATER : FIRST, "strings", CREATE, JSON_ARRAY, INITIAL),
                            rule(FIRST, "objects", CREATE, JSON_ARRAY, OBJECTS),
                            rule(FIRST, "empty", CREATE, JSON_ARRAY, "[]"),
                            rule(FIRST, "enabledSources", CREATE, JSON_ARRAY, INITIAL),
                            rule(FIRST, "glossary", CREATE, JSON_OBJECT, GLOSSARY),
                            rule(FIRST, "themes", CREATE, JSON_OBJECT, THEMES),
                            rule(LATER, "enabledSources", UPDATE, JSON_ARRAY, DEFAULT),
                            rule(LATER, "enabledSources", UPDATE, JSON_ARRAY,
                                    INITIAL),
                            rule(LATER, "glossary", UPDATE, JSON_OBJECT, MERGED_GLOSSARY),
                            rule(LATER, "themes", UPDATE, JSON_OBJECT, MERGED_THEMES),
                            rule(LATER, "completion", CREATE, STRING, "both-phases")),
                    first.bytes() + later.bytes(), 57_000_000, 34_000_000, 11);
        }
    }

    private static OrderedWrite rule(String phase, String property, Category category, DataType type, String value)
            throws Exception {
        var effect = new OfflineBulkInitialization.Write(phase, property, category, type);
        return new OrderedWrite(effect, digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static OfflineBulkInitialization.Resource resource(ZipFile archive, String phase, String path)
            throws Exception {
        var entry = archive.getEntry("library/" + path);
        try (var input = archive.getInputStream(entry)) {
            return new OfflineBulkInitialization.Resource(phase, path, Math.toIntExact(entry.getSize()),
                    digest(input.readAllBytes()));
        }
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Snapshot snapshot(OfflineLibraryActivation owner) throws Exception {
        DataStore store = owner.datastore();
        var types = new TreeMap<String, DataType>();
        var values = new JsonObject();
        int retained = 0;
        boolean needsInit = false;
        for (var value : store.getProperties("addon:", NS).get(3, TimeUnit.SECONDS)) {
            String key = value.getName();
            if (key.equals("internal:needsInit")) {
                needsInit = value.asBoolean();
                continue;
            }
            types.put(key, value.getDataType());
            switch (value.getDataType()) {
                case JSON_ARRAY -> values.add(key, value.asJsonArray());
                case JSON_OBJECT -> values.add(key, value.asJsonObject());
                case STRING -> values.addProperty(key, value.asString());
                default -> throw new AssertionError("Unexpected native datastore type " + value.getDataType());
            }
            retained += (value.getDataType() == STRING ? value.asString() : values.get(key).toString())
                    .getBytes(StandardCharsets.UTF_8).length;
        }
        var progress = owner.bulk() == null ? new OfflineBulkInitialization.Progress(0, 0, 0, 0)
                : owner.bulk().progress();
        return new Snapshot(progress, types, values, retained, needsInit);
    }

    private static void assertSnapshot(String test, Snapshot snapshot) {
        int expectedWrites = switch (test) {
            case "positive", "after-sequence" -> 11;
            case "extra" -> 8;
            case "partial", "wrong-restore", "out-of-order", "replay", "incomplete" -> 7;
            case "wrong-default", "wrong-property" -> 6;
            default -> 0;
        };
        require(snapshot.progress().writes() == expectedWrites, "Wrong number of completed writes: " + snapshot);
        if (expectedWrites == 0) {
            require(snapshot.values().size() == 0, "Rejected write changed owned properties");
            return;
        }
        boolean positive = expectedWrites == 11;
        String selection = expectedWrites == 7 ? DEFAULT : INITIAL;
        json(snapshot, "strings", INITIAL, JSON_ARRAY);
        json(snapshot, "objects", OBJECTS, JSON_ARRAY);
        json(snapshot, "empty", "[]", JSON_ARRAY);
        json(snapshot, "enabledSources", selection, JSON_ARRAY);
        json(snapshot, "glossary", positive ? MERGED_GLOSSARY : GLOSSARY, JSON_OBJECT);
        json(snapshot, "themes", positive ? MERGED_THEMES : THEMES, JSON_OBJECT);
        require(!snapshot.needsInit() && snapshot.values().size() == (positive ? 7 : 6),
                "Unexpected native completion inventory");
        if (positive) require(snapshot.values().get("completion").getAsString().equals("both-phases"),
                "Completion marker differs");
    }

    private static void json(Snapshot snapshot, String name, String expected, DataType type) {
        require(snapshot.types().get(name) == type && JsonParser.parseString(expected).equals(snapshot.values().get(name)),
                "Unexpected native value or type for " + name);
    }

    private static void expectRevoked(OfflineLibraryActivation owner, OfflineLibraryPreparation.Prepared prepared) {
        if (owner.bulk() == null) return;
        try {
            owner.bulk().write(prepared.library(), "completion", "after-authority");
        } catch (CancellationException expected) {
            return;
        } catch (ParserException error) {
            throw new AssertionError("Wrong post-authority failure", error);
        }
        throw new AssertionError("Post-authority write succeeded");
    }

    private static void reject(Class<? extends RuntimeException> type, Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void dispose(OfflineLibraryActivation.Disposal disposal) {
        require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
