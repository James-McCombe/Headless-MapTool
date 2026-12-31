// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.client.macro.MacroLocation;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.DataStore;
import net.rptools.maptool.model.gamedata.MemoryDataStore;
import net.rptools.maptool.model.gamedata.OfflineMemoryDataStore;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.library.Library;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.parser.ParserException;
import org.graalvm.polyglot.Context;

/** One explicitly admitted native add-on and its resources in a detached campaign. */
public final class DetachedLibraryRegistration {
    private static volatile DetachedLibraryRegistration active;
    private final Campaign campaign;
    private final AddOnLibrary library;
    private final String namespace;
    private final ReviewedLinkedInitialization profile;
    private final List<LinkedCallback> callbacks = new java.util.ArrayList<>();
    private LinkedCallback openCallback;
    private boolean reregistering;
    private boolean contextRecreated;
    private Context retiredContext;
    private final MemoryDataStore store = OfflineMemoryDataStore.create();
    private boolean admitting;
    private boolean admissionUsed;
    private Context context;
    private String contextName;

    DetachedLibraryRegistration(Campaign campaign, OfflineLibraryPreparation.Prepared prepared) {
        this.campaign = campaign;
        library = prepared.library();
        namespace = prepared.identity().namespace();
        profile = ReviewedLinkedInitialization.select(namespace, prepared.identity().version());
        if (!campaign.getId().toString().equals(prepared.campaignId()))
            throw new IllegalArgumentException("Prepared library belongs to a different campaign");
    }

    CompletableFuture<Void> start() {
        requireOwner();
        if (active != null || new LibraryManager().getLibrary(namespace).isPresent())
            throw new IllegalStateException("Native library namespace is already in use");
        active = this;
        return register();
    }

    CompletableFuture<Void> reregister() {
        requireOwner();
        if (active != this || !supportsReregistration() || !available())
            throw new IllegalStateException("Reviewed library is unavailable for re-registration");
        callbacks.clear();
        reregistering = true;
        contextRecreated = false;
        retiredContext = context;
        removeRegistration();
        return register();
    }

    private CompletableFuture<Void> register() {
        admissionUsed = false;
        admitting = true;
        try {
            return new LibraryManager().registerControlledAddOnLibrary(library, ignored -> requireOwner());
        } finally {
            admitting = false;
        }
    }

    private void requireOwner() {
        if (!EventQueue.isDispatchThread() || MapTool.getCampaign() != campaign
                || MapTool.getClient() != null || MapTool.getServer() != null)
            throw new IllegalStateException("Expected the owning detached campaign on the EDT");
    }

    public static boolean verifyRegistration(AddOnLibrary library) {
        var owner = active;
        if (owner == null || owner.library != library) return false;
        owner.requireOwner();
        if (!owner.admitting || owner.admissionUsed)
            throw new IllegalStateException("Detached registration was already admitted");
        owner.admissionUsed = true;
        return true;
    }

    public static boolean owns(AddOnLibrary library) {
        var owner = active;
        return owner != null && owner.library == library;
    }

    public static DataStore store(AddOnLibrary library) {
        var owner = active;
        return owner != null && owner.library == library ? owner.store : null;
    }

    public static void reserveContextName(AddOnLibrary library, String name) {
        var owner = active;
        if (owner != null && owner.library == library) owner.contextName = name;
    }

    public static void recordContext(AddOnLibrary library, String name, Context context) {
        var owner = active;
        if (owner == null || owner.library != library) return;
        owner.contextName = name;
        owner.context = context;
        if (owner.reregistering) {
            owner.contextRecreated = owner.retiredContext != context;
            owner.retiredContext = null;
        }
    }

    public static boolean reviewedCallbackAllowed(AddOnLibrary library, Map<String, String> callbacks,
                                                  Map<String, String> javascriptEvents) {
        var owner = active;
        return owner != null && owner.library == library && owner.profile != null
                && callbacks.equals(owner.profile.callbacks) && javascriptEvents.equals(owner.profile.javascriptEvents());
    }

    private static final class LinkedCallback {
        final String event;
        final boolean needsInit;
        final String property;
        final long expectedValue;
        final boolean requiresResource;
        boolean directJavaScript;
        MapToolVariableResolver directResolver;
        boolean returned;
        Boolean needsInitAfter;
        boolean resolverRestored;
        boolean contextObserved;
        MD5Key asset;
        boolean writeSubmitted;
        boolean writeCompleted;
        Map<String, Object> applied = Map.of();

        LinkedCallback(String event, boolean needsInit, String property, long expectedValue, boolean requiresResource) {
            this.event = event;
            this.needsInit = needsInit;
            this.property = property;
            this.expectedValue = expectedValue;
            this.requiresResource = requiresResource;
        }

        Map<String, Object> summary() {
            return Map.of("callback", event, "state", returned ? "completed" : "failed",
                    "linkedAssetKey", asset == null ? "" : asset.toString(), "needsInit", needsInit,
                    "resolverRestored", resolverRestored, "contextObserved", contextObserved, "edt", true,
                    "writes", applied.isEmpty() ? List.of() : List.of(applied));
        }
    }

    public static Runnable beginLinkedCallback(AddOnLibrary library, String event, boolean javascript) {
        var owner = active;
        if (event == null || owner == null || owner.library != library) return null;
        owner.requireOwner();
        if (owner.profile == null
                || !(javascript ? owner.profile.javascriptEvents() : owner.profile.callbacks).containsKey(event)
                || owner.openCallback != null || !owner.available()
                || owner.callbacks.stream().anyMatch(callback -> callback.event.equals(event)
                    && callback.directJavaScript == javascript))
            throw new IllegalStateException("Reviewed linked callback is not available");
        var callback = owner.reviewCallback(event, javascript);
        callback.directJavaScript = javascript;
        var bridge = MacroJavaScriptBridge.getInstance();
        var previous = bridge.getVariableResolver();
        var previousContext = currentContext();
        var previousParserContext = MapTool.getParser().getContext();
        if (javascript) callback.directResolver = new MapToolVariableResolver(null);
        Runnable restore = bridge.isolateLinkedCallback();
        var binding = javascript ? bridge.bindLinkedResolver(callback.directResolver) : null;
        owner.callbacks.add(callback);
        owner.openCallback = callback;
        return () -> {
            try {
                if (binding != null) binding.close();
                restore.run();
                callback.resolverRestored = bridge.getVariableResolver() == previous
                        && currentContext() == previousContext
                        && MapTool.getParser().getContext() == previousParserContext;
                if (owner.tracksInitializationFlag())
                    callback.needsInitAfter = owner.needsInitialization();
            } finally {
                callback.directResolver = null;
                owner.openCallback = null;
            }
        };
    }

    private LinkedCallback reviewCallback(String event, boolean javascript) {
        boolean needsInit = "onFirstInit".equals(event);
        if (needsInitialization() != needsInit)
            throw new IllegalStateException("Reviewed callback saw an unexpected initialization flag");
        if (tracksInitializationFlag())
            return reviewFirstJavaScriptCallback(event, javascript, needsInit);
        if (profile == ReviewedLinkedInitialization.FIRST_ONLY)
            return new LinkedCallback(event, needsInit, "result", 42, true);
        if (needsInit)
            return new LinkedCallback(event, true, "first", 7, false);
        var first = store.getProperty("addon:", namespace, "first").join();
        if (profile == ReviewedLinkedInitialization.DIRECT_JS) {
            if (first.getDataType() != DataType.LONG || first.asLong() != 7)
                throw new IllegalStateException("Reviewed onInit lacks native first-initialization data");
            var script = store.getProperty("addon:", namespace, "script").join();
            if (javascript)
                return new LinkedCallback(event, false, "script",
                        script.isUndefined() ? 1 : Math.addExact(script.asLong(), 1), true);
            if (script.getDataType() != DataType.LONG || callbacks.isEmpty()
                    || !callbacks.getLast().directJavaScript || !callbacks.getLast().returned
                    || !callbacks.getLast().resolverRestored)
                throw new IllegalStateException("Reviewed MTScript onInit requires completed JavaScript");
            return new LinkedCallback(event, false, "seen", script.asLong(), false);
        }
        var runs = store.getProperty("addon:", namespace, "runs").join();
        if (first.getDataType() != DataType.LONG || first.asLong() != 7
                || (!runs.isUndefined() && runs.getDataType() != DataType.LONG))
            throw new IllegalStateException("Reviewed onInit lacks native first-initialization data");
        long nextRun = runs.isUndefined() ? 1 : Math.addExact(runs.asLong(), 1);
        return new LinkedCallback(event, false, "runs", nextRun, true);
    }

    private boolean needsInitialization() {
        var flag = store.getProperty("addon:", namespace, "internal:needsInit").join();
        if (flag.getDataType() != DataType.BOOLEAN)
            throw new IllegalStateException("Reviewed initialization flag is unavailable");
        return flag.asBoolean();
    }

    private LinkedCallback reviewFirstJavaScriptCallback(String event, boolean javascript, boolean needsInit) {
        if (needsInit && javascript)
            return new LinkedCallback(event, true, "jsFirst", 11, true);
        if (needsInit) {
            if (!Long.valueOf(11).equals(readLong("jsFirst").get("value")))
                throw new IllegalStateException("Reviewed MTScript onFirstInit lacks the JavaScript first write");
            return new LinkedCallback(event, true, "mtsFirst", 12, false);
        }
        if (!Long.valueOf(12).equals(readLong("mtsFirst").get("value")))
            throw new IllegalStateException("Reviewed onInit lacks the MTScript first write");
        var prior = readLong("jsInit").get("value");
        if (javascript) {
            long next = prior == null ? 1 : Math.addExact((Long) prior, 1);
            return new LinkedCallback(event, false, "jsInit", next, true);
        }
        if (!callbacks.getLast().directJavaScript || !callbacks.getLast().returned
                || !callbacks.getLast().resolverRestored || prior == null)
            throw new IllegalStateException("Reviewed MTScript onInit requires completed JavaScript");
        return new LinkedCallback(event, false, "mtsInit", (Long) prior, false);
    }

    public static void callbackReturned(AddOnLibrary library) {
        var owner = linkedOwner();
        if (owner == null || owner.library != library) return;
        var callback = owner.openCallback;
        if (!callback.writeCompleted || callback.applied.isEmpty()
                || (callback.requiresResource && (callback.asset == null || !callback.contextObserved)))
            throw new IllegalStateException("Reviewed callback verification failed");
        callback.returned = true;
    }

    private static net.rptools.maptool.client.script.javascript.JSContext currentContext() {
        try {
            return JSScriptEngine.getCurrentContext();
        } catch (java.util.EmptyStackException empty) {
            return null;
        }
    }

    public static void observeResolverRead(String name) throws ParserException {
        var owner = linkedOwner();
        if (owner == null) return;
        var callback = owner.openCallback;
        boolean reviewedVariable = switch (owner.profile) {
            case FIRST_ONLY -> "seed".equals(name);
            case REPEATED -> "firstValue".equals(name) || "runs".equals(name);
            case DIRECT_JS, DIRECT_JS_FIRST, PARTIAL_INIT, PARTIAL_FIRST_INIT -> callback.directJavaScript && "next".equals(name);
        };
        if (!reviewedVariable) throw new ParserException("Unexpected reviewed callback variable");
        owner.requireScriptContext();
        callback.contextObserved = true;
    }

    private void requireScriptContext() throws ParserException {
        var context = currentContext();
        var resolver = MacroJavaScriptBridge.getInstance().getVariableResolver();
        if (openCallback.asset == null || context == null || context.context() != this.context
                || !context.trusted() || resolver == null
                || (openCallback.directJavaScript && resolver != openCallback.directResolver))
            throw new ParserException("Reviewed linked callback lost its native context or resolver");
    }

    public static MacroLocation directEventMacroSource(String line) throws ParserException {
        var owner = linkedOwner();
        if (owner == null || !owner.openCallback.directJavaScript) return null;
        owner.requireScriptContext();
        String write = "[h: setLibProperty(\"" + owner.openCallback.property + "\", next, \""
                + owner.namespace + "\")]";
        boolean reviewedRead = owner.readableProperties().stream().anyMatch(property ->
                line.equals("[r: getLibProperty(\"" + property + "\", \"" + owner.namespace + "\")]"));
        if (!reviewedRead && !write.equals(line))
            throw new ParserException("Unexpected reviewed JavaScript event macro");
        return MacroLocation.parseMacroName(ReviewedLinkedInitialization.JS_HANDLER + "@lib:" + owner.namespace,
                null, null);
    }

    public static boolean inLinkedCallback() {
        return linkedOwner() != null;
    }

    private static DetachedLibraryRegistration linkedOwner() {
        var owner = active;
        if (owner == null || !EventQueue.isDispatchThread() || owner.openCallback == null) return null;
        owner.requireOwner();
        return owner;
    }

    public static void verifyEventSource(AddOnLibrary library, String path, Asset asset) throws java.io.IOException {
        var owner = linkedOwner();
        if (owner == null || owner.library != library || !owner.openCallback.directJavaScript
                || !ReviewedLinkedInitialization.JS_HANDLER.equals(path))
            throw new java.io.IOException("Unexpected reviewed JavaScript event resource");
        byte[] source = asset.getData();
        owner.profile.verifyEntry("library/" + path, source);
        var key = new MD5Key(source);
        if (!key.equals(asset.getMD5Key()))
            throw new java.io.IOException("Reviewed JavaScript event asset identity differs");
        owner.openCallback.asset = key;
    }

    public static void requireLinkedTarget(String context, String uri) throws ParserException {
        var owner = linkedOwner();
        if (owner == null || !owner.openCallback.requiresResource || owner.openCallback.directJavaScript
                || owner.openCallback.asset != null
                || !("lib://" + owner.namespace + "/calculate.js").equals(uri)
                || !owner.contextName.equals(context)
                || !JSScriptEngine.ownsAddOnContext(context, owner.context))
            throw new ParserException("Unexpected reviewed linked resource target");
    }

    public static void verifyLinkedSource(Library library, java.net.URL uri, String script)
            throws java.io.IOException, ParserException {
        var owner = linkedOwner();
        if (owner == null || owner.library != library || MacroJavaScriptBridge.getInstance().getVariableResolver() == null)
            throw new ParserException("Reviewed linked resource lacks its native owner or resolver");
        byte[] bytes = script.getBytes(StandardCharsets.UTF_8);
        owner.profile.verifyResource(bytes);
        var key = new MD5Key(bytes);
        if (library.getAssetKey(uri).join().filter(key::equals).isEmpty())
            throw new ParserException("Reviewed linked resource asset identity differs");
        owner.openCallback.asset = key;
    }

    public static void authorizeLinkedRead(Library library, String property) throws ParserException {
        var owner = linkedOwner();
        if (owner == null) return;
        if (owner.library != library || !owner.readableProperties().contains(property))
            throw new ParserException("Unexpected reviewed linked callback read");
    }

    private List<String> readableProperties() {
        return switch (profile) {
            case FIRST_ONLY -> List.of();
            case REPEATED -> openCallback.needsInit ? List.of() : List.of("first", "runs");
            case DIRECT_JS -> openCallback.needsInit ? List.of() : List.of("script");
            case DIRECT_JS_FIRST, PARTIAL_INIT, PARTIAL_FIRST_INIT -> {
                if (openCallback.directJavaScript)
                    yield openCallback.needsInit ? List.of("mtsFirst") : List.of("mtsFirst", "jsInit");
                yield openCallback.needsInit ? List.of("jsFirst") : List.of("jsInit");
            }
        };
    }

    public static boolean completeLinkedWrite(Library library, String property, Object value,
                                               Supplier<CompletableFuture<?>> start) throws ParserException {
        var owner = linkedOwner();
        if (owner == null) return false;
        var callback = owner.openCallback;
        if (owner.library != library || !callback.property.equals(property) || callback.writeCompleted
                || (callback.requiresResource && !callback.contextObserved)
                || !(value instanceof Number number) || number.doubleValue() != callback.expectedValue)
            throw new ParserException("Unexpected reviewed linked callback write");
        try {
            var completion = start.get();
            callback.writeSubmitted = true;
            completion.get(5, TimeUnit.SECONDS);
            callback.writeCompleted = true;
            var applied = owner.readLong(property);
            callback.applied = applied;
            if (!Long.valueOf(callback.expectedValue).equals(applied.get("value")))
                throw new ParserException("Reviewed linked callback write did not match native readback");
            return true;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new ParserException(failure);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new ParserException(failure);
        }
    }

    private Map<String, Object> readLong(String property) {
        var value = store.getProperty("addon:", namespace, property).join();
        if (value.isUndefined()) return Map.of();
        if (value.getDataType() != DataType.LONG)
            throw new IllegalStateException("Unexpected reviewed callback datastore type");
        return Map.of("namespace", namespace, "property", property, "type", value.getDataType().name(),
                "value", value.asLong());
    }

    boolean contextCreated() { return context != null; }

    boolean callbackEntered() { return !callbacks.isEmpty(); }

    boolean supportsReregistration() {
        return profile != null && profile != ReviewedLinkedInitialization.FIRST_ONLY;
    }

    private boolean tracksInitializationFlag() {
        return profile == ReviewedLinkedInitialization.DIRECT_JS_FIRST || reportsPartialInitialization();
    }

    boolean reportsPartialInitialization() {
        return profile == ReviewedLinkedInitialization.PARTIAL_INIT
                || profile == ReviewedLinkedInitialization.PARTIAL_FIRST_INIT;
    }

    String failureMarker() { return profile.failureMarker; }

    String callbackField() { return supportsReregistration() ? "initialization" : "callback"; }

    Map<String, Object> callbackSummary(boolean completed) {
        requireOwner();
        if (!callbackEntered() && (!completed || profile == null)) return Map.of();
        if (completed) {
            var expected = switch (profile) {
                case FIRST_ONLY -> List.of("result");
                case REPEATED -> reregistering ? List.of("runs") : List.of("first", "runs");
                case DIRECT_JS -> reregistering ? List.of("script", "seen") : List.of("first", "script", "seen");
                case DIRECT_JS_FIRST, PARTIAL_INIT, PARTIAL_FIRST_INIT -> reregistering ? List.of("jsInit", "mtsInit")
                        : List.of("jsFirst", "mtsFirst", "jsInit", "mtsInit");
            };
            if ((reregistering && !contextRecreated)
                    || !callbacks.stream().map(c -> c.property).toList().equals(expected)
                    || callbacks.stream().anyMatch(c -> !c.returned || !c.resolverRestored))
                throw new IllegalStateException("Reviewed callback sequence did not complete");
        }
        if (!supportsReregistration()) {
            var result = new java.util.LinkedHashMap<>(callbacks.getFirst().summary());
            result.remove("needsInit");
            return result;
        }
        var properties = switch (profile) {
            case DIRECT_JS_FIRST, PARTIAL_INIT, PARTIAL_FIRST_INIT -> List.of("jsFirst", "mtsFirst", "jsInit", "mtsInit");
            case DIRECT_JS -> List.of("first", "script", "seen");
            default -> List.of("first", "runs");
        };
        var datastore = properties.stream().map(this::readLong).filter(property -> !property.isEmpty()).toList();
        var result = new java.util.LinkedHashMap<String, Object>(Map.of(
                "callbacks", callbacks.stream().map(this::eventSummary).toList(),
                "datastore", datastore, "contextRecreated", contextRecreated));
        if (tracksInitializationFlag()) {
            boolean flag = needsInitialization();
            if (completed && (flag || callbacks.stream().anyMatch(c -> !Boolean.valueOf(c.needsInit).equals(c.needsInitAfter))))
                throw new IllegalStateException("Reviewed initialization flag changed at an unexpected boundary");
            result.put("needsInit", flag);
        }
        if (reportsPartialInitialization()) {
            boolean applied = callbacks.stream().anyMatch(c -> !c.applied.isEmpty());
            result.put("state", completed ? "initialized" : applied ? "partially_initialized" : "failed");
            result.put("nativeRegistered", available());
        }
        return result;
    }

    private Map<String, Object> eventSummary(LinkedCallback callback) {
        if (profile == ReviewedLinkedInitialization.REPEATED) return callback.summary();
        var result = new java.util.LinkedHashMap<>(callback.summary());
        result.put("language", callback.directJavaScript ? "javascript" : "mtscript");
        if (callback.directJavaScript) result.put("resource", ReviewedLinkedInitialization.JS_HANDLER);
        if (callback.needsInitAfter != null) result.put("needsInitAfter", callback.needsInitAfter);
        if (reportsPartialInitialization()) {
            result.put("writeSubmitted", callback.writeSubmitted);
            result.put("writeCompleted", callback.writeCompleted);
        }
        return result;
    }

    boolean available() {
        requireOwner();
        return context != null && JSScriptEngine.ownsAddOnContext(contextName, context)
                && new LibraryManager().getLibrary(namespace).orElse(null) == library;
    }

    void dispose() {
        requireOwner();
        if (active != this) return;
        removeRegistration();
        store.clear();
        active = null;
    }

    private void removeRegistration() {
        var manager = new LibraryManager();
        if (context != null && (!JSScriptEngine.ownsAddOnContext(contextName, context)
                || manager.getLibrary(namespace).orElse(null) != library))
            throw new IllegalStateException("Native library ownership changed during disposal");
        if (manager.addOnLibraryExists(namespace) && manager.getLibrary(namespace).orElse(null) == library) {
            if (context == null && contextName != null && JSScriptEngine.hasAddOnContext(contextName))
                throw new IllegalStateException("Unexpected native library context during disposal");
            manager.deregisterAddOnLibrary(namespace);
            if (manager.addOnLibraryExists(namespace))
                throw new IllegalStateException("Native library is still registered");
        }
        if (context != null) {
            if (JSScriptEngine.hasAddOnContext(contextName))
                throw new IllegalStateException("Native library context is still registered");
            context.close();
            context = null;
        }
    }
}
