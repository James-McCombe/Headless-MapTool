// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.parser.ParserException;

/** Script effects owned by one admitted offline initialization. Native registries hold the actual definitions. */
public final class ScopedInitializationScripts {
    record Effects(Set<String> staticResources, Set<String> scripts, Set<String> contexts,
                   Map<String, String> mtFunctions, Set<String> jsFunctions) {
        Effects {
            staticResources = Set.copyOf(staticResources);
            scripts = Set.copyOf(scripts);
            contexts = Set.copyOf(contexts);
            mtFunctions = Map.copyOf(mtFunctions);
            jsFunctions = Set.copyOf(jsFunctions);
        }
    }

    private final OfflineLibraryActivation owner;
    private final Effects effects;
    private final long deadline;
    private final Map<String, JSContext> contexts = new LinkedHashMap<>();
    private final Map<String, Runnable> mtFunctions = new LinkedHashMap<>();
    private final Map<String, Runnable> jsFunctions = new LinkedHashMap<>();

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
        owner.retainScriptDenial(failure);
        return failure;
    }

    public static Object readStatic(String namespace, String path) throws ParserException {
        var scope = current();
        var library = scope.owner.callbackLibrary();
        if (!namespace.equals(library.getNamespace().join()) || !scope.effects.staticResources().contains(path))
            throw scope.deny("static resource");
        return new MTScriptDataConversion().convertToMTScriptDereferenceType(scope.read(path));
    }

    public static String readScript(String context, String uri) throws ParserException {
        var scope = current();
        scope.requireContext(context);
        var prefix = "lib://" + scope.owner.callbackLibrary().getNamespace().join() + "/";
        if (!uri.startsWith(prefix)) throw scope.deny("script URI");
        var path = "public/" + uri.substring(prefix.length());
        if (!scope.effects.scripts().contains(path)) throw scope.deny("script resource");
        return scope.read(path).asAsset().getDataAsString();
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
        if (!scope.effects.contexts().contains(name) || JSScriptEngine.hasContext(name)
                || JSScriptEngine.hasAddOnContext(name)) throw scope.deny("named context");
        scope.contexts.put(name, JSScriptEngine.registerContext(name, trusted, makeTrusted));
    }

    public static JSContext contextForEvaluation(String name) {
        return current().requireContext(name);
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

    public static void ownMTFunction(String name, String target, boolean occupied, Runnable remove) {
        var scope = current();
        if (occupied || !target.equals(scope.effects.mtFunctions().get(name)))
            throw scope.deny("MTScript registration");
        scope.mtFunctions.put(name, remove);
    }

    public static void ownJSFunction(String name, JSContext context, boolean occupied, Runnable remove) {
        var scope = current();
        if (occupied || !scope.effects.jsFunctions().contains(name)
                || !(context.context() == scope.owner.ownedScriptContext()
                    || scope.contexts.get(context.name()) == context))
            throw scope.deny("JavaScript registration");
        scope.jsFunctions.put(name, remove);
    }

    boolean ownsFunction(String name) {
        return mtFunctions.containsKey(name) || jsFunctions.containsKey(name);
    }

    public static void checkInvocation(String name, boolean javascript) {
        var scope = current();
        if (!(javascript ? scope.jsFunctions : scope.mtFunctions).containsKey(name))
            throw scope.deny("unowned registered function");
    }

    void dispose() throws ParserException {
        mtFunctions.values().forEach(Runnable::run);
        jsFunctions.values().forEach(Runnable::run);
        mtFunctions.clear();
        jsFunctions.clear();
        for (var context : contexts.values()) {
            requireContext(context.name());
            JSScriptEngine.removeContext(context.name(), true);
            context.context().close();
        }
        contexts.clear();
    }
}
