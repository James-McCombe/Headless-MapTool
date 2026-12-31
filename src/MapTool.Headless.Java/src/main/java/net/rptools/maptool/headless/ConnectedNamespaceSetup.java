// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.Library;
import org.graalvm.polyglot.Context;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;

/** Qualification boundary for native namespace setup. No script context is entered. */
final class ConnectedNamespaceSetup {
    private static final String DATA_TYPE = "addon:";
    private static final String NEEDS_INIT = "internal:needsInit";
    private static final List<String> PHASES = List.of("register", "sheets", "data namespace lookup",
            "data namespace", "create data namespace", "data initial flag", "needs initialization");

    record FirstWrite(String property, String value, String nextJsonProperty) {
        FirstWrite(String property, String value) { this(property, value, null); }
    }
    record Result(boolean namespaceCommandCompleted, boolean markerCommandCompleted,
                  List<String> phases, Throwable failure, boolean contextCreated,
                  boolean callbackEntered, boolean writeCompleted, boolean resolverRestored, int linkedEvaluations) {}

    private static final class SetupFinished extends RuntimeException {}
    // A ParserException can be caught by MTScript. Unwind the reviewed callback before
    // the next instruction, and let the existing lifecycle future record the stop.
    private static final class FirstWriteFinished extends Error {}
    private static final class CallbackFailed extends Error {
        CallbackFailed(Throwable cause) { super(cause); }
    }
    private static final ThreadLocal<ConnectedNamespaceSetup> CALLBACK = new ThreadLocal<>();

    private final AddOnLibrary library;
    private final String namespace;
    private final Runnable checkOwner;
    private final FirstWrite firstWrite;
    private final List<String> phases = new ArrayList<>();
    private boolean registrationWindow;
    private boolean admitted;
    private boolean disposed;
    private Context addOnContext;
    private String addOnContextName;
    private boolean callbackEntered;
    private int writeAttempts;
    private boolean writeCompleted;
    private boolean resolverRestored;
    private int linkedEvaluations;

    ConnectedNamespaceSetup(AddOnLibrary library, String namespace, Runnable checkOwner, FirstWrite firstWrite) {
        this.library = library;
        this.namespace = namespace.toLowerCase(Locale.ROOT);
        this.checkOwner = checkOwner;
        this.firstWrite = firstWrite;
    }

    CompletableFuture<Result> start(LibraryManager manager) {
        var store = new DataStoreManager().getDefaultDataStore();
        return store.hasPropertyNamespace(DATA_TYPE, namespace).thenComposeAsync(exists -> {
            checkOwner.run();
            if (exists) throw new IllegalStateException("Namespace setup requires an absent namespace");
            registrationWindow = true;
            try {
                return manager.registerControlledAddOnLibrary(library, this::advance);
            } finally {
                registrationWindow = false;
            }
        }, EventQueue::invokeLater).handleAsync((ignored, failure) -> {
            var cause = failure instanceof CompletionException ? failure.getCause() : failure;
            boolean created = phases.contains("data initial flag");
            boolean marker = phases.contains("needs initialization");
            if (cause instanceof CallbackFailed && cause.getCause() != null) cause = cause.getCause();
            if (!(cause instanceof SetupFinished || cause instanceof FirstWriteFinished && writeCompleted)) {
                return CompletableFuture.completedFuture(failed(created, marker,
                        cause == null ? new IllegalStateException("Native setup did not stop at the marker") : cause));
            }
            return store.getProperty(DATA_TYPE, namespace, NEEDS_INIT).handleAsync((value, readFailure) -> {
                try {
                    checkOwner.run();
                    if (readFailure != null) throw new CompletionException(readFailure);
                    if (value == null || value.getDataType() != DataType.BOOLEAN || !value.asBoolean())
                        throw new IllegalStateException("Native Boolean setup marker differs");
                    if (firstWrite != null) {
                        var written = store.getProperty(DATA_TYPE, namespace, firstWrite.property()).join();
                        if (written.getDataType() != DataType.STRING || !firstWrite.value().equals(written.asString())
                                || !resolverRestored || linkedEvaluations == 0)
                            throw new IllegalStateException("First datastore write or resolver evidence differs");
                        if (firstWrite.nextJsonProperty() != null && store.getProperty(DATA_TYPE, namespace,
                                firstWrite.nextJsonProperty()).join().getDataType() != DataType.JSON_OBJECT)
                            throw new IllegalStateException("Second datastore write is not a native JSON object");
                    }
                    return result(created, marker, null);
                } catch (RuntimeException error) {
                    return failed(created, marker, error);
                }
            }, EventQueue::invokeLater);
        }, EventQueue::invokeLater).thenCompose(result -> result);
    }

    private Result failed(boolean created, boolean marker, Throwable cause) {
        try {
            dispose();
        } catch (RuntimeException cleanupFailure) {
            cause.addSuppressed(cleanupFailure);
        }
        return result(created, marker, cause);
    }

    private Result result(boolean created, boolean marker, Throwable cause) {
        return new Result(created, marker, List.copyOf(phases), cause, addOnContext != null, callbackEntered,
                writeCompleted, resolverRestored, linkedEvaluations);
    }

    boolean verifyRegistration() {
        if (!registrationWindow || admitted || disposed) return false;
        checkOwner.run();
        admitted = true;
        return true;
    }

    boolean isSheetPhase() {
        if (!registrationWindow || !admitted || disposed || phases.size() != 2) return false;
        checkOwner.run();
        return true;
    }

    private void advance(String phase) {
        checkOwner.run();
        var tail = List.of("first initialization required", "JavaScript context",
                "onFirstInit JavaScript resource", "onFirstInit MTScript");
        int index = phases.size();
        var expected = index < PHASES.size() ? PHASES.get(index)
                : firstWrite != null && index - PHASES.size() < tail.size() ? tail.get(index - PHASES.size()) : "";
        if (!admitted || disposed || !phase.equals(expected))
            throw new IllegalStateException("Unexpected namespace setup phase");
        if (phase.equals("JavaScript context") && (!JSScriptEngine.getContexts().isEmpty()
                || JSScriptEngine.hasAddOnContext("addon:" + namespace) || !JSMacro.registeredContexts().isEmpty()
                || UserDefinedMacroFunctions.getInstance().getAliases().length != 0))
            throw new IllegalStateException("First-write qualification requires an unused script registry");
        phases.add(phase);
        if (firstWrite == null && phase.equals("needs initialization")) throw new SetupFinished();
    }

    void observeContext(String name, Context context) {
        checkOwner.run();
        if (firstWrite == null || !"JavaScript context".equals(phases.getLast())
                || !JSScriptEngine.ownsAddOnContext(name, context) || addOnContext != null)
            throw new IllegalStateException("Unexpected add-on context");
        addOnContextName = name;
        addOnContext = context;
    }

    Runnable beginCallback() {
        checkOwner.run();
        if (firstWrite == null || disposed || callbackEntered || CALLBACK.get() != null
                || !"onFirstInit MTScript".equals(phases.getLast()) || addOnContext == null
                || !JSScriptEngine.ownsAddOnContext(addOnContextName, addOnContext))
            throw new IllegalStateException("Unexpected first initialization callback");
        callbackEntered = true;
        var bridge = MacroJavaScriptBridge.getInstance();
        var previous = bridge.getVariableResolver();
        CALLBACK.set(this);
        return () -> {
            resolverRestored = bridge.getVariableResolver() == previous;
            CALLBACK.remove();
        };
    }

    static ConnectedNamespaceSetup callback() { return CALLBACK.get(); }

    void linkedEvaluation(String context, String uri) {
        checkOwner.run();
        if (writeAttempts != 0 || !context.equals(namespace) || !uri.startsWith("lib://" + namespace + "/")
                || !JSScriptEngine.hasContext(context))
            throw new IllegalStateException("Unexpected linked initialization evaluation");
        linkedEvaluations++;
    }

    void write(Library target, String property, Object value, Supplier<CompletableFuture<?>> start) {
        try {
            checkOwner.run();
            boolean initial = writeAttempts == 0 && firstWrite.property().equals(property) && firstWrite.value().equals(value);
            boolean second = writeAttempts == 1 && firstWrite.nextJsonProperty() != null
                    && firstWrite.nextJsonProperty().equals(property) && value instanceof com.google.gson.JsonObject;
            if (linkedEvaluations == 0 || target != library || !(initial || second))
                throw new IllegalStateException("Unexpected initialization write");
            writeAttempts++;
            start.get().get(5, TimeUnit.SECONDS);
            if (initial && firstWrite.nextJsonProperty() != null) return;
            writeCompleted = true;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new CallbackFailed(failure instanceof java.util.concurrent.ExecutionException
                    && failure.getCause() != null ? failure.getCause() : failure);
        }
        throw new FirstWriteFinished();
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        if (addOnContext != null) {
            var contexts = JSScriptEngine.getContexts();
            JSScriptEngine.resetContexts();
            UserDefinedMacroFunctions.getInstance().clearUserDefinedFunctions();
            try {
                for (var context : contexts) context.context().close();
            } finally {
                addOnContext.close();
            }
        }
        var manager = new LibraryManager();
        if (admitted && manager.addOnLibraryExists(namespace)
                && manager.getLibrary(namespace).orElse(null) == library)
            manager.deregisterAddOnLibrary(namespace);
    }
}
