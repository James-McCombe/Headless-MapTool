// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import net.rptools.parser.ParserException;

/** Required deferred native function calls owned by one offline activation and its original deadline. */
final class OfflineDeferredExecution {
    record Call(String phase, String name, List<Object> arguments) {
        Call {
            arguments = List.copyOf(arguments);
            if (arguments.stream().anyMatch(argument -> !(argument instanceof String
                    || argument instanceof BigDecimal || argument instanceof Boolean)))
                throw new IllegalArgumentException("Deferred function grants require immutable scalar arguments");
        }
    }

    enum State { QUEUED, PARENT_RETURNED, EXECUTING, COMPLETED, REJECTED, CANCELLED, FAILED, UNCERTAIN }
    record Event(Instant time, String phase, String name, State state, Object result) {}

    private static final class Work {
        private State state = State.QUEUED;
    }

    private final OfflineLibraryActivation owner;
    private final Set<Call> required;
    private final Consumer<Event> observe;
    private final Map<Call, Work> calls = new LinkedHashMap<>();
    private boolean running;
    private boolean nativeDone;
    private boolean finished;
    private Throwable failure;

    OfflineDeferredExecution(OfflineLibraryActivation owner, Set<Call> required, Consumer<Event> observe) {
        this.owner = owner;
        this.required = Set.copyOf(required);
        this.observe = observe;
    }

    void enqueue(String name, List<Object> arguments, boolean defer, Collection<String> targets,
                 NativeDispatch.LocalFunction invoke) {
        var phase = owner.snapshot().phase();
        var approved = required.stream().filter(call -> call.phase().equals(phase) && call.name().equals(name)
                && call.arguments().equals(arguments)).findFirst().orElse(null);
        if (running || !defer || targets.size() != 1 || !targets.iterator().next().equalsIgnoreCase("self")
                || approved == null || calls.containsKey(approved) || !owner.scopedScripts().ownsFunction(name)) {
            emit(phase, name, State.REJECTED, null);
            throw owner.rejectDeferred("Unapproved, duplicate or nested deferred local call");
        }
        owner.callbackLibrary();
        var work = new Work();
        calls.put(approved, work);
        transition(approved, work, State.QUEUED, null);
        try {
            EventQueue.invokeLater(() -> run(approved, work, invoke));
        } catch (RuntimeException error) {
            transition(approved, work, State.REJECTED, null);
            throw owner.rejectDeferred("Unable to schedule deferred local call", error);
        }
    }

    void parentReturned(String phase) {
        if (running) return;
        calls.forEach((call, work) -> {
            if (call.phase().equals(phase) && work.state == State.QUEUED)
                transition(call, work, State.PARENT_RETURNED, null);
        });
    }

    private void run(Call call, Work work, NativeDispatch.LocalFunction invoke) {
        if (work.state != State.PARENT_RETURNED) {
            if (work.state == State.QUEUED) {
                transition(call, work, State.REJECTED, null);
                failed(owner.rejectDeferred("Deferred dispatch encountered an active parent"));
            }
            return;
        }
        Runnable close;
        try {
            close = owner.beginDeferredCallback(call.phase());
        } catch (CancellationException cancelled) {
            transition(call, work, State.CANCELLED, null);
            failed(cancelled);
            return;
        } catch (CompletionException expired) {
            if (!(expired.getCause() instanceof TimeoutException)) throw expired;
            transition(call, work, State.REJECTED, null);
            failed(owner.rejectDeferred("Deferred local call expired before dispatch"));
            return;
        } catch (RuntimeException rejected) {
            transition(call, work, State.REJECTED, null);
            failed(rejected);
            return;
        }

        running = true;
        try {
            transition(call, work, State.EXECUTING, null);
            var result = invoke.invoke(call.name(), call.arguments());
            owner.checkDeferredResult();
            transition(call, work, State.COMPLETED, result);
        } catch (ParserException | RuntimeException error) {
            boolean uncertain = owner.scopedScripts().expired();
            transition(call, work, uncertain ? State.UNCERTAIN : State.FAILED, null);
            failed(owner.rejectDeferred("Deferred local function failed", uncertain ? new Uncertain(error) : error));
        } catch (Error fatal) {
            transition(call, work, State.UNCERTAIN, null);
            failed(owner.rejectDeferred("Deferred local function outcome uncertain", new Uncertain(fatal)));
            throw fatal;
        } finally {
            close.run();
            running = false;
            finishIfReady();
        }
    }

    private void failed(Throwable reason) {
        if (failure == null) failure = reason;
        fenceQueued();
        finishIfReady();
    }

    void nativeFinished(Throwable reason) {
        nativeDone = true;
        if (reason != null) failed(reason);
        else finishIfReady();
    }

    private void fenceQueued() {
        calls.forEach((call, work) -> {
            if (work.state == State.QUEUED || work.state == State.PARENT_RETURNED)
                transition(call, work, State.CANCELLED, null);
        });
    }

    private void finishIfReady() {
        if (finished || !nativeDone || running || calls.values().stream()
                .anyMatch(work -> work.state == State.QUEUED || work.state == State.PARENT_RETURNED)) return;
        if (failure == null && (calls.size() != required.size()
                || calls.values().stream().anyMatch(work -> work.state != State.COMPLETED)))
            failure = owner.rejectDeferred("Required deferred local call did not complete");
        finished = true;
        owner.complete(failure);
    }

    static final class Uncertain extends RuntimeException {
        Uncertain(Throwable cause) {
            super(cause);
        }
    }

    private void transition(Call call, Work work, State state, Object result) {
        work.state = state;
        emit(call.phase(), call.name(), state, result);
    }

    private void emit(String phase, String name, State state, Object result) {
        if (observe != null) observe.accept(new Event(Instant.now(), phase, name, state, result));
    }
}
