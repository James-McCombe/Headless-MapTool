// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.script.ScriptException;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.parser.ParserException;
import org.graalvm.polyglot.Value;

/** Script effects owned by one admitted offline initialization. Native registries hold the actual definitions. */
public final class ScopedInitializationScripts {
    record JavaScriptReplacement(String phase, String context, String resource) {}

    record Replacements(Map<String, String> contexts, Map<String, String> mtFunctions,
                        Map<String, JavaScriptReplacement> jsFunctions) {
        Replacements {
            contexts = Map.copyOf(contexts);
            mtFunctions = Map.copyOf(mtFunctions);
            jsFunctions = Map.copyOf(jsFunctions);
        }
    }

    enum StepKind { CONTEXT, LIST, RESOURCE, MT_REGISTER, JS_REGISTER, MT_CALL, JS_CALL, EVAL }
    record Step(String phase, StepKind kind, String target) {}
    record ResourceIdentity(int bytes, String sha256) {}
    record LinkedPlan(Set<Step> required, Map<String, ResourceIdentity> resources, long maxResourceBytes) {
        LinkedPlan {
            required = Set.copyOf(required);
            resources = Map.copyOf(resources);
            if (required.isEmpty() || resources.isEmpty() || maxResourceBytes <= 0
                    || resources.values().stream().anyMatch(r -> r.bytes() <= 0
                            || !r.sha256().matches("[A-Fa-f0-9]{64}")))
                throw new IllegalArgumentException("Invalid linked script scenario plan");
        }
    }

    record Effects(Set<String> staticResources, Set<String> scripts, Set<String> contexts,
                   Map<String, String> mtFunctions, Set<String> jsFunctions, Replacements replacements, LinkedPlan linked) {
        Effects(Set<String> staticResources, Set<String> scripts, Set<String> contexts,
                Map<String, String> mtFunctions, Set<String> jsFunctions, Replacements replacements) {
            this(staticResources, scripts, contexts, mtFunctions, jsFunctions, replacements, null);
        }

        Effects(Set<String> staticResources, Set<String> scripts, Set<String> contexts,
                Map<String, String> mtFunctions, Set<String> jsFunctions) {
            this(staticResources, scripts, contexts, mtFunctions, jsFunctions,
                    new Replacements(Map.of(), Map.of(), Map.of()));
        }

        Effects {
            staticResources = Set.copyOf(staticResources);
            scripts = Set.copyOf(scripts);
            contexts = Set.copyOf(contexts);
            mtFunctions = Map.copyOf(mtFunctions);
            jsFunctions = Set.copyOf(jsFunctions);
            java.util.Objects.requireNonNull(replacements);
        }
    }

    private record Function(Object nativeDefinition, Runnable remove) {}
    private record Evaluation(JSContext context, String path) {}

    private final OfflineLibraryActivation owner;
    private final Effects effects;
    private final long deadline;
    private final Map<String, JSContext> contexts = new LinkedHashMap<>();
    private final Map<String, Function> mtFunctions = new LinkedHashMap<>();
    private final Map<String, Function> jsFunctions = new LinkedHashMap<>();
    private final List<JSContext> retiredContexts = new ArrayList<>();
    private final Set<String> replacedContexts = new HashSet<>();
    private final Set<String> repeatedMTFunctions = new HashSet<>();
    private final Set<String> replacedJSFunctions = new HashSet<>();
    private Evaluation evaluation;
    private final List<Step> linkedTrace = new ArrayList<>();
    private final Set<Step> linkedSpent = new HashSet<>();
    private long linkedBytes;
    private IllegalStateException linkedDenial;

    ScopedInitializationScripts(OfflineLibraryActivation owner, Effects effects, Duration duration) {
        if (duration.isZero() || duration.isNegative())
            throw new IllegalArgumentException("Positive initialization deadline required");
        this.owner = owner;
        this.effects = effects;
        this.deadline = System.nanoTime() + duration.toNanos();
    }

    boolean expired() {
        return deadline - System.nanoTime() <= 0;
    }

    long remainingNanos() { return Math.max(0, deadline - System.nanoTime()); }

    void checkDeadline() {
        if (expired())
            throw new CompletionException(new TimeoutException("Offline script initialization deadline exceeded"));
    }

    private static ScopedInitializationScripts current() {
        var activation = OfflineLibraryActivation.callbackSession();
        var scripts = activation == null ? null : activation.scopedScripts();
        if (scripts == null) {
            var failure = new IllegalStateException("Offline script effects require initialization authority");
            if (activation != null) activation.retainScriptDenial(failure);
            throw failure;
        }
        activation.callbackLibrary();
        return scripts;
    }

    private IllegalStateException deny(String effect) {
        var failure = new IllegalStateException("Unapproved offline initialization effect: " + effect);
        if (linked() && linkedDenial == null) linkedDenial = failure;
        owner.retainScriptDenial(failure);
        return failure;
    }

    boolean linked() { return effects.linked() != null; }

    IllegalStateException linkedDenial() { return linkedDenial; }

    List<Step> linkedTrace() { return List.copyOf(linkedTrace); }

    void requireLinkedCompletion() {
        if (linked() && linkedSpent.size() != effects.linked().required().size())
            throw deny("required linked script steps incomplete");
    }

    private void step(StepKind kind, String target) {
        if (!linked()) return;
        var step = new Step(phase(), kind, target);
        if (!effects.linked().required().contains(step) || !linkedSpent.add(step))
            throw deny("linked " + kind + " step");
        linkedTrace.add(step);
    }

    public static void checkLinkedList() {
        var activation = OfflineLibraryActivation.callbackSession();
        if (activation != null && activation.scopedScripts() != null && activation.scopedScripts().linked())
            current().step(StepKind.LIST, "");
    }

    public static void checkLinkedEvaluation(String source) {
        var activation = OfflineLibraryActivation.callbackSession();
        if (activation != null && activation.scopedScripts() != null && activation.scopedScripts().linked())
            current().step(StepKind.EVAL, source);
    }

    public static boolean checkLinkedInvocation(String name, JSContext context) {
        var scope = current();
        if (!scope.linked()) return false;
        if (context == null || scope.requireContext(context.name()) != context)
            throw scope.deny("linked JavaScript context ownership");
        scope.step(StepKind.JS_CALL, name);
        return true;
    }

    private String linkedSource(String context, String path) throws ParserException {
        step(StepKind.RESOURCE, context + ":" + path);
        var identity = effects.linked().resources().get(path);
        if (identity == null || identity.bytes() > effects.linked().maxResourceBytes() - linkedBytes)
            throw deny("linked resource byte budget");
        var value = read(path);
        if (value.getDataType() != net.rptools.maptool.model.gamedata.data.DataType.ASSET)
            throw deny("linked resource asset type");
        var asset = value.asAsset();
        var bytes = asset.getData();
        try {
            if (bytes.length != identity.bytes() || !HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)).equalsIgnoreCase(identity.sha256()))
                throw deny("linked resource identity");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        linkedBytes += bytes.length;
        return asset.getDataAsString();
    }

    public static Object readStatic(String namespace, String path) throws ParserException {
        var scope = current();
        var library = scope.owner.callbackLibrary();
        if (!namespace.equals(library.getNamespace().join()) || !scope.effects.staticResources().contains(path))
            throw scope.deny("static resource");
        var bulk = scope.owner.bulk();
        if (bulk != null) scope.owner.requireNoCallbackFailure();
        var resource = bulk == null ? null : bulk.authorizeResource(path);
        var value = scope.read(path);
        if (bulk != null) bulk.acceptResource(resource, value);
        return new MTScriptDataConversion().convertToMTScriptDereferenceType(value);
    }

    public static Value evalNamedScript(String name, String uri, boolean trusted)
            throws ParserException, ScriptException {
        var scope = current();
        var context = scope.requireContext(name);
        var prefix = "lib://" + scope.owner.callbackLibrary().getNamespace().join() + "/";
        if (!uri.startsWith(prefix)) throw scope.deny("script URI");
        var path = "public/" + uri.substring(prefix.length());
        if (!scope.effects.scripts().contains(path)) throw scope.deny("script resource");
        var source = scope.linked() ? scope.linkedSource(name, path) : scope.read(path).asAsset().getDataAsString();
        var prior = scope.evaluation;
        scope.evaluation = new Evaluation(context, path);
        try {
            return JSScriptEngine.getJSScriptEngine().evalScript(context, source, trusted);
        } finally {
            scope.evaluation = prior;
        }
    }

    private DataValue read(String path) throws ParserException {
        var result = owner.callbackLibrary().getLibraryData().thenCompose(data -> data.getStaticData(path));
        var value = await(result);
        if (value.isUndefined()) throw deny("missing resource");
        return value;
    }

    private <T> T await(CompletableFuture<T> result) throws ParserException {
        checkDeadline();
        try {
            var value = result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            owner.callbackLibrary();
            return value;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            owner.recordCallbackFailure(failure);
            throw new ParserException(failure);
        } catch (ExecutionException | TimeoutException failure) {
            owner.recordCallbackFailure(failure);
            throw new ParserException(failure);
        }
    }

    public static void createContext(String name, boolean trusted, boolean makeTrusted) throws ParserException {
        var scope = current();
        var existing = scope.contexts.get(name);
        if (!scope.effects.contexts().contains(name) || JSScriptEngine.hasAddOnContext(name))
            throw scope.deny("named context");
        if (existing != null) {
            scope.requireContext(name);
            if (!trusted || existing.trusted() != makeTrusted
                    || !scope.phase().equals(scope.effects.replacements().contexts().get(name))
                    || !scope.replacedContexts.add(name))
                throw scope.deny("named context replacement");
        } else if (JSScriptEngine.hasContext(name)) {
            throw scope.deny("unowned named context");
        }
        scope.step(StepKind.CONTEXT, name);
        scope.contexts.put(name, JSScriptEngine.registerContext(name, trusted, makeTrusted));
        if (existing != null) scope.retiredContexts.add(existing);
    }

    List<JSContext> retiredContexts() {
        return List.copyOf(retiredContexts);
    }

    private String phase() {
        return owner.snapshot().phase();
    }

    private JSContext requireContext(String name) {
        var context = contexts.get(name);
        if (context == null || !JSScriptEngine.getContexts().contains(context))
            throw deny("unowned named context");
        return context;
    }

    public static void rejectUnscopedEvaluation() {
        throw current().deny("arbitrary JavaScript or context removal");
    }

    public static void ownMTFunction(String name, String target, boolean occupied, Object existing,
                                     Object candidate, boolean identical, Runnable remove) {
        var scope = current();
        var owned = scope.mtFunctions.get(name);
        if (!target.equals(scope.effects.mtFunctions().get(name)))
            throw scope.deny("MTScript registration target");
        scope.step(StepKind.MT_REGISTER, name);
        if (occupied || owned != null) {
            if (owned == null || owned.nativeDefinition() != existing || !identical
                    || !scope.phase().equals(scope.effects.replacements().mtFunctions().get(name))
                    || !scope.repeatedMTFunctions.add(name))
                throw scope.deny("MTScript registration repeat");
            // The native same-target path keeps the old definition and its cleanup handle.
            return;
        }
        scope.mtFunctions.put(name, new Function(candidate, remove));
    }

    public static void ownJSFunction(String name, JSContext context, Object existing,
                                     Object candidate, Runnable remove) {
        var scope = current();
        var owned = scope.jsFunctions.get(name);
        if (!scope.effects.jsFunctions().contains(name)
                || !(context.context() == scope.owner.ownedScriptContext()
                    || scope.contexts.get(context.name()) == context))
            throw scope.deny("JavaScript registration");
        if (scope.linked()) {
            if (scope.evaluation == null || scope.evaluation.context() != context)
                throw scope.deny("linked JavaScript registration source");
            scope.step(StepKind.JS_REGISTER, name);
        }
        if (existing != null || owned != null) {
            var approved = scope.effects.replacements().jsFunctions().get(name);
            var source = scope.evaluation;
            if (owned == null || owned.nativeDefinition() != existing || approved == null || source == null
                    || source.context() != context || !approved.phase().equals(scope.phase())
                    || !approved.context().equals(context.name()) || !approved.resource().equals(source.path())
                    || !scope.replacedJSFunctions.add(name))
                throw scope.deny("JavaScript registration replacement");
        }
        scope.jsFunctions.put(name, new Function(candidate, remove));
    }

    boolean ownsFunction(String name) {
        return mtFunctions.containsKey(name) || jsFunctions.containsKey(name);
    }

    public static void checkInvocation(String name, boolean javascript) {
        var scope = current();
        if (!(javascript ? scope.jsFunctions : scope.mtFunctions).containsKey(name))
            throw scope.deny("unowned registered function");
        if (!javascript) scope.step(StepKind.MT_CALL, name);
    }

    void dispose() throws ParserException {
        mtFunctions.values().forEach(function -> function.remove().run());
        jsFunctions.values().forEach(function -> function.remove().run());
        mtFunctions.clear();
        jsFunctions.clear();
        for (var context : contexts.values()) {
            requireContext(context.name());
            JSScriptEngine.removeContext(context.name(), true);
            context.context().close();
        }
        contexts.clear();
        retiredContexts.forEach(context -> context.context().close());
        retiredContexts.clear();
    }
}
