// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.library.Library;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.parser.ParserException;

/** One reviewed native MTScript invocation in one offline session. */
final class OfflineReviewedMacro {
    static final String APPROVAL_ENV = "MAPTOOL_OFFLINE_MACRO_APPROVAL";
    static final String INVENTORY_APPROVAL_ENV = "MAPTOOL_OFFLINE_INVENTORY_APPROVAL";
    private static final String KEY = "regression.test.value";
    private static final String VALUE = "42";

    record Fixture(OfflineLibraryPreparation.Identity identity, String asset, String name, String body,
                   boolean writesDatastore) {}

    private static final Fixture CALCULATION = new Fixture(new OfflineLibraryPreparation.Identity(
            "4802B73D1F065D24AD417A1E2C2789D1F6E9CAFD4B79F088BD9A2F001F06E0F7",
            "org.headless.calculate", "1.0.0"), "68e5270a56dab9e3dca2079d3ddb39d3",
            "CalculateDouble", "[h: return(0, arg(0) * 2)]", false);
    private static final Fixture DATASTORE = new Fixture(new OfflineLibraryPreparation.Identity(
            "EEFD93CB89BDCC94EB857D059AD1D0EEA85C6C4FAE24CF929D779D61DBE4655B",
            "org.headless.datastore", "1.0.0"), "84cc8e36f0829eb6f469d6e33582cacf",
            "SetTestValue", "[h: setLibProperty(\"regression.test.value\", strformat(\"%s\", arg(0)))]\n[h: return(0, \"written\")]", true);

    private static final Fixture INVENTORY = new Fixture(new OfflineLibraryPreparation.Identity(
            "6D1ED36E427E40D07E916F54019254058F41366929E01D0E1B1949CC03FB6D63",
            "org.headless.inventory", "1.0.0"), "b52565d0d60b27a9e5f121dc67461058",
            "AddItem", "[h: setProperty(\"Inventory\", json.append(getRawProperty(\"Inventory\"), json.set(\"{}\", "
                    + "\"name\", arg(0), \"quantity\", 1)))]\n[h: return(0, \"added\")]", false);

    static Fixture fixture(OfflineLibraryPreparation.Identity identity) {
        if (CALCULATION.identity().equals(identity)) return CALCULATION;
        if (DATASTORE.identity().equals(identity)) return DATASTORE;
        if (INVENTORY.identity().equals(identity)) return INVENTORY;
        return null;
    }

    private static final Set<String> KEYS = Set.of("sessionId", "campaignId", "sha256", "namespace",
            "version", "assetKey", "macro", "argument", "approval");
    private static final Set<String> INVENTORY_KEYS = Set.of("sessionId", "campaignId", "mapId", "tokenId",
            "sha256", "namespace", "version", "assetKey", "macro", "argument", "approval");

    static boolean isInventory(Fixture fixture) { return fixture == INVENTORY; }

    private static final Duration GRANT_LIFE = Duration.ofMinutes(2);
    private static final long EXECUTION_SECONDS = 5;
    private static final int MAX_ARGUMENT = 1000;
    private static final ThreadLocal<Dispatch> NATIVE_DISPATCH = new ThreadLocal<>();

    static boolean inNativeDispatch() {
        return NATIVE_DISPATCH.get() != null;
    }

    static boolean captureWrite(Library library, String key, Object value, Supplier<CompletableFuture<?>> start)
            throws ParserException {
        var dispatch = NATIVE_DISPATCH.get();
        if (dispatch == null) return false;
        dispatch.owner.capture(dispatch, library, key, value, start);
        return true;
    }

    static boolean captureTokenWrite(Token token, String property, String value) throws ParserException {
        var dispatch = NATIVE_DISPATCH.get();
        if (dispatch == null) return false;
        dispatch.owner.captureInventory(dispatch, token, property, value);
        return true;
    }

    private synchronized void captureInventory(Dispatch dispatch, Token token, String property, String value)
            throws ParserException {
        if (closed || phase != Phase.EXECUTING || fixture != INVENTORY || dispatch.denied || dispatch.tokenWrite) {
            dispatch.denied = true;
            throw new ParserException("Token write is outside the reviewed macro grant");
        }
        dispatch.tokenWrite = true;
        inventory.write(token, property, value);
    }

    private static final class Dispatch {
        final OfflineReviewedMacro owner;
        final Library library;
        CompletableFuture<?> write;
        boolean denied;
        boolean tokenWrite;

        Dispatch(OfflineReviewedMacro owner, Library library) {
            this.owner = owner;
            this.library = library;
        }
    }

    private synchronized void capture(Dispatch dispatch, Library library, String key, Object value,
                                      Supplier<CompletableFuture<?>> start) throws ParserException {
        if (closed || phase != Phase.EXECUTING || !fixture.writesDatastore() || dispatch.denied
                || dispatch.write != null || library != dispatch.library || !KEY.equals(key) || !VALUE.equals(value)) {
            dispatch.denied = true;
            throw new ParserException("Datastore write is outside the reviewed macro grant");
        }
        dispatch.write = start.get();
    }

    private record Address(String type, String namespace, String key) {}
    private record Value(DataType type, String text) {
        static Value of(DataValue nativeValue) {
            return new Value(nativeValue.getDataType(), nativeValue.isUndefined() ? null : nativeValue.asString());
        }
    }

    private enum Phase { AVAILABLE, QUEUED, EXECUTING, COMPLETED, FAILED, CANCELLED, UNCERTAIN }

    private final String sessionId = UUID.randomUUID().toString();
    private final Campaign campaign;
    private final Fixture fixture;
    private final String campaignId;
    private final OfflineLibraryPreparation preparation;
    private volatile OfflineInventoryFixture inventory;
    private final long expires = System.nanoTime() + GRANT_LIFE.toNanos();
    private byte[] approval;
    private Phase phase = Phase.AVAILABLE;
    private String executionId;
    private long started;
    private boolean closed;

    OfflineReviewedMacro(Campaign campaign, OfflineLibraryPreparation preparation, Fixture fixture, byte[] approval) {
        this.campaign = campaign;
        this.campaignId = campaign.getId().toString();
        this.preparation = preparation;
        this.fixture = fixture;
        this.approval = approval;
    }

    void seedInventory() {
        if (fixture == INVENTORY) inventory = new OfflineInventoryFixture(campaign);
    }

    synchronized Map<String, Object> status() {
        var state = new LinkedHashMap<String, Object>();
        state.put("sessionId", sessionId);
        state.put("campaignId", campaignId);
        state.put("state", phase.name().toLowerCase(java.util.Locale.ROOT));
        if (executionId != null) state.put("executionId", executionId);
        var character = inventory;
        if (character != null) state.put("initialCharacter", character.character());
        return state;
    }

    void schedule(String id, JsonObject input, OfflineLibraryActivation activation, boolean initialized,
                  Consumer<Map<String, Object>> reply, Runnable fence) {
        String rejection;
        synchronized (this) {
            rejection = validate(input, initialized);
            if (rejection == null) {
                executionId = UUID.randomUUID().toString();
                phase = Phase.QUEUED;
            }
        }
        if (rejection != null) {
            reply.accept(error(id, rejection, "rejected"));
            return;
        }
        String arguments = "[" + input.get("argument") + "]";
        EventQueue.invokeLater(() -> execute(id, input, arguments, activation, reply, fence));
        CompletableFuture.delayedExecutor(EXECUTION_SECONDS, TimeUnit.SECONDS).execute(() -> {
            boolean running;
            synchronized (this) {
                if (closed || (phase != Phase.QUEUED && phase != Phase.EXECUTING)) return;
                running = phase == Phase.EXECUTING;
                phase = running ? Phase.UNCERTAIN : Phase.CANCELLED;
                clearApproval();
            }
            try {
                reply.accept(error(id, running ? "macro_timeout" : "macro_cancelled",
                        running ? "uncertain" : "cancelled"));
            } finally {
                if (running) fence.run();
            }
        });
    }

    private String validate(JsonObject input, boolean initialized) {
        if (closed || phase != Phase.AVAILABLE) return "macro_grant_consumed";
        if (!(fixture == INVENTORY ? INVENTORY_KEYS : KEYS).containsAll(input.keySet()))
            return "invalid_macro_request";
        if (fixture == null) return "macro_identity_mismatch";
        var argument = input.get("argument");
        if (argument == null || !argument.isJsonPrimitive()) return "invalid_macro_argument";
        if (fixture == INVENTORY) {
            if (!OfflineInventoryFixture.ITEM.equals(text(input, "argument"))) return "invalid_macro_argument";
            var character = inventory;
            if (character == null || !character.mapId().equals(text(input, "mapId"))
                    || !character.tokenId().equals(text(input, "tokenId"))) return "macro_identity_mismatch";
        } else if (fixture.writesDatastore()) {
            if (!argument.getAsJsonPrimitive().isString() || !VALUE.equals(argument.getAsString()))
                return "invalid_macro_argument";
        } else if (!argument.getAsJsonPrimitive().isNumber()
                || !argument.getAsString().matches("-?(0|[1-9][0-9]{0,3})")
                || Math.abs(argument.getAsInt()) > MAX_ARGUMENT) return "invalid_macro_argument";
        if (!text(input, "sessionId").equals(sessionId) || !text(input, "campaignId").equals(campaignId)
                || !text(input, "sha256").equals(fixture.identity().sha256())
                || !text(input, "namespace").equals(fixture.identity().namespace())
                || !text(input, "version").equals(fixture.identity().version())
                || !text(input, "assetKey").equals(fixture.asset())
                || !text(input, "macro").equals(fixture.name()) || !initialized) return "macro_identity_mismatch";
        if (approval == null || !MessageDigest.isEqual(approval, text(input, "approval").getBytes(StandardCharsets.US_ASCII)))
            return "macro_not_authorized";
        return expired() ? "macro_grant_expired" : null;
    }

    private boolean expired() {
        return System.nanoTime() - expires >= 0;
    }

    private static String text(JsonObject input, String key) {
        var value = input.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : "";
    }

    private void execute(String id, JsonObject input, String arguments, OfflineLibraryActivation activation,
                         Consumer<Map<String, Object>> reply, Runnable fence) {
        try {
            synchronized (this) {
                if (closed || phase != Phase.QUEUED) return;
            }
            var prepared = preparation.current();
            var library = new LibraryManager().getLibrary(fixture.identity().namespace()).orElseThrow();
            if (prepared == null || prepared.library() != library || !fixture.identity().equals(prepared.identity())
                    || !campaignId.equals(prepared.campaignId()) || !fixture.asset().equals(prepared.nativeAssetKey())
                    || !prepared.storedMacros().equals(java.util.List.of(fixture.name()))
                    || !library.getMTScriptMacroInfo(fixture.name()).join().orElseThrow().macro().strip()
                            .equals(fixture.body()))
                throw new IllegalStateException("Reviewed macro ownership changed");
            var store = activation.datastore();
            var model = modelSnapshot(activation);
            var before = datastoreSnapshot(store);
            var address = new Address("addon:", fixture.identity().namespace(), KEY);
            Value original = null;
            if (fixture.writesDatastore()) {
                original = Value.of(store.getProperty(address.type(), address.namespace(), address.key()).join());
                if (original.type() != DataType.UNDEFINED || before.containsKey(address))
                    throw new IllegalStateException("Reviewed test property was already present");
            }
            var character = inventory;
            var executingToken = character == null ? null : character.ownedToken();
            var inventoryBefore = character == null ? null : character.inventory();
            var unaffectedCampaign = character == null ? null : character.campaignWithoutInventory();
            String rejection;
            synchronized (this) {
                if (closed || phase != Phase.QUEUED) return;
                phase = Phase.AVAILABLE;
                rejection = validate(input, activation.snapshot().registered()
                        && activation.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.INITIALIZED);
                phase = rejection == null ? Phase.EXECUTING : Phase.CANCELLED;
                started = System.nanoTime();
                clearApproval();
            }
            if (rejection != null) {
                reply.accept(error(id, rejection, "cancelled"));
                return;
            }

            var dispatch = new Dispatch(this, library);
            Object returned;
            try {
                if (character != null) character.enter();
                NATIVE_DISPATCH.set(dispatch);
                try {
                    var resolver = new MapToolVariableResolver(executingToken);
                    MapTool.getParser().runMacro(resolver, executingToken,
                            fixture.name() + "@lib:" + fixture.identity().namespace(), arguments);
                    returned = resolver.getVariable("macro.return");
                } finally {
                    NATIVE_DISPATCH.remove();
                    if (character != null) character.leave();
                }
            } catch (ParserException failure) {
                reportFailure(failure);
                boolean settled = dispatch.write == null && !dispatch.tokenWrite && model.equals(modelSnapshot(activation))
                        && before.equals(datastoreSnapshot(store));
                finish(id, settled ? Phase.FAILED : Phase.UNCERTAIN,
                        error(id, "macro_parser_error", settled ? "failed" : "uncertain"), reply, fence);
                return;
            }
            if (fixture.writesDatastore()) {
                if (dispatch.denied || dispatch.write == null || !"written".equals(returned))
                    throw new IllegalStateException("Expected exactly one reviewed write and the native return marker");
                verifyWrite(id, dispatch.write, store, address, original, before, model, activation, returned, reply, fence);
            } else if (character != null) {
                var observed = com.google.gson.JsonParser.parseString(character.inventory()).getAsJsonArray();
                var afterModel = modelSnapshot(activation);
                var expectedModel = new HashMap<>(model);
                expectedModel.put("campaign", unaffectedCampaign);
                var actualModel = new HashMap<>(afterModel);
                actualModel.put("campaign", character.campaignWithoutInventory());
                if (!dispatch.tokenWrite || dispatch.denied || !"added".equals(returned)
                        || !observed.equals(OfflineInventoryFixture.expectedInventory(inventoryBefore))
                        || !expectedModel.equals(actualModel) || !before.equals(datastoreSnapshot(store)))
                    throw new IllegalStateException("Native inventory postcondition was not verified");
                var data = completion(returned);
                data.put("character", character.character());
                data.put("inventoryBefore", com.google.gson.JsonParser.parseString(inventoryBefore));
                data.put("inventoryAfter", observed);
                data.put("HPAfter", executingToken.getProperty("HP"));
                data.put("ACAfter", executingToken.getProperty("AC"));
                data.put("unrelatedStateUnchanged", true);
                finish(id, Phase.COMPLETED, Map.of("id", id, "success", true, "result", data), reply, fence);
            } else if (dispatch.denied || !model.equals(modelSnapshot(activation)) || !before.equals(datastoreSnapshot(store))) {
                finish(id, Phase.UNCERTAIN, error(id, "macro_state_changed", "uncertain"), reply, fence);
            } else {
                if (!(returned instanceof BigDecimal))
                    throw new IllegalStateException("Expected native numeric macro return");
                var data = completion(returned);
                data.put("nativeStateUnchanged", true);
                finish(id, Phase.COMPLETED, Map.of("id", id, "success", true, "result", data), reply, fence);
            }
        } catch (RuntimeException failure) {
            reportFailure(failure);
            finish(id, Phase.UNCERTAIN, error(id, "macro_execution_unverified", "uncertain"), reply, fence);
        }
    }

    private void verifyWrite(String id, CompletableFuture<?> write, DataStore store, Address address, Value original,
                             Map<Address, Value> before, Map<String, Object> model, OfflineLibraryActivation activation,
                             Object returned, Consumer<Map<String, Object>> reply, Runnable fence) {
        write.thenCompose(ignored -> store.getProperty(address.type(), address.namespace(), address.key()))
                .whenCompleteAsync((nativeValue, failure) -> {
                    if (!executing()) return;
                    try {
                        if (failure != null) throw new java.util.concurrent.CompletionException(failure);
                        var readback = Value.of(nativeValue);
                        var after = datastoreSnapshot(store);
                        var expected = new HashMap<>(before);
                        expected.put(address, new Value(DataType.STRING, VALUE));
                        EventQueue.invokeLater(() -> {
                            if (!executing()) return;
                            try {
                                if (!expected.get(address).equals(readback) || !expected.equals(after)
                                        || !model.equals(modelSnapshot(activation))) {
                                    finish(id, Phase.UNCERTAIN, error(id, "macro_state_changed", "uncertain"), reply, fence);
                                    return;
                                }
                                var data = completion(returned);
                                data.put("datastore", Map.of("type", address.type(), "namespace", address.namespace(),
                                        "key", address.key(), "beforeType", original.type().name(),
                                        "afterType", readback.type().name(), "readback", readback.text(),
                                        "unrelatedStateUnchanged", true));
                                finish(id, Phase.COMPLETED, Map.of("id", id, "success", true, "result", data), reply, fence);
                            } catch (RuntimeException error) {
                                unverifiedWrite(id, error, reply, fence);
                            }
                        });
                    } catch (RuntimeException error) {
                        unverifiedWrite(id, error, reply, fence);
                    }
                });
    }

    private synchronized boolean executing() {
        return !closed && phase == Phase.EXECUTING;
    }

    private void unverifiedWrite(String id, RuntimeException failure, Consumer<Map<String, Object>> reply, Runnable fence) {
        reportFailure(failure);
        finish(id, Phase.UNCERTAIN, error(id, "macro_write_unverified", "uncertain"), reply, fence);
    }

    private Map<String, Object> completion(Object returned) {
        var data = new LinkedHashMap<String, Object>();
        data.put("executionId", executionId);
        data.put("sessionId", sessionId);
        data.put("campaignId", campaignId);
        data.put("sha256", fixture.identity().sha256());
        data.put("namespace", fixture.identity().namespace());
        data.put("version", fixture.identity().version());
        data.put("assetKey", fixture.asset());
        data.put("macro", fixture.name());
        data.put("state", "completed");
        data.put("returnValue", returned);
        data.put("executionMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return data;
    }

    private void finish(String id, Phase terminal, Map<String, Object> result,
                        Consumer<Map<String, Object>> reply, Runnable fence) {
        synchronized (this) {
            if (closed || (phase != Phase.EXECUTING && phase != Phase.QUEUED)) return;
            clearApproval();
            phase = terminal;
        }
        try {
            reply.accept(result);
        } finally {
            if (terminal == Phase.UNCERTAIN) fence.run();
        }
    }

    private Map<String, Object> modelSnapshot(OfflineLibraryActivation activation) {
        return Map.of("campaign", campaign.toDto(), "datastoreAssets", activation.datastore().getAssets().join(),
                "scopedAssets", preparation.scopedAssetKeys(), "library", activation.snapshot());
    }

    private static Map<Address, Value> datastoreSnapshot(DataStore store) {
        var data = new HashMap<Address, Value>();
        for (var type : store.getPropertyTypes().join()) {
            for (var namespace : store.getPropertyNamespaces(type).join()) {
                for (var value : store.getProperties(type, namespace).join())
                    data.put(new Address(type, namespace, value.getName()), Value.of(value));
            }
        }
        return data;
    }

    synchronized boolean stop() {
        closed = true;
        if (phase == Phase.QUEUED || phase == Phase.AVAILABLE) phase = Phase.CANCELLED;
        if (phase == Phase.EXECUTING) phase = Phase.UNCERTAIN;
        clearApproval();
        return phase == Phase.UNCERTAIN;
    }

    private void clearApproval() {
        if (approval != null) Arrays.fill(approval, (byte) 0);
        approval = null;
    }

    private static void reportFailure(Throwable failure) {
        for (int depth = 0; failure != null && depth < 3; depth++, failure = failure.getCause()) {
            System.err.printf("Reviewed offline macro failure: %s%n", failure.getClass().getName());
            var frames = failure.getStackTrace();
            for (int i = 0; i < Math.min(6, frames.length); i++)
                System.err.printf("  at %s%n", frames[i]);
        }
    }

    private static Map<String, Object> error(String id, String code, String state) {
        return Map.of("id", id, "success", false, "error", Map.of("code", code,
                "message", "Reviewed offline macro invocation did not complete", "state", state));
    }
}
