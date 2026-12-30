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
    sealed interface Request permits Call, Link {
        String phase();
        String name();
    }

    record Call(String phase, String name, List<Object> arguments) implements Request {
        Call {
            arguments = List.copyOf(arguments);
            if (arguments.stream().anyMatch(argument -> !(argument instanceof String
                    || argument instanceof BigDecimal || argument instanceof Boolean)))
                throw new IllegalArgumentException("Deferred function grants require immutable scalar arguments");
        }
    }

    record Link(String phase, String name, String arguments, String recipient,
                boolean deferred) implements Request {}

    record Delivery(String nativeLink, String arguments, String recipient, boolean remoteUnavailable) {}

    @FunctionalInterface
    private interface Invoke {
        Object run() throws ParserException;
    }

    enum State { QUEUED, PARENT_RETURNED, EXECUTING, COMPLETED, REJECTED, CANCELLED, FAILED, UNCERTAIN }
    record Event(Instant time, String phase, String name, State state, Object result) {}

    private static final class Work {
        private State state = State.QUEUED;
    }

    private final OfflineLibraryActivation owner;
    private final Set<? extends Request> required;
    private final Consumer<Event> observe;
    private final Map<Request, Work> calls = new LinkedHashMap<>();
    private final java.util.ArrayList<Event> events = new java.util.ArrayList<>();
    private boolean running;
    private boolean linkRunning;
    private boolean nativeDone;
    private boolean finished;
    private Throwable failure;

    OfflineDeferredExecution(OfflineLibraryActivation owner, Set<? extends Request> required, Consumer<Event> observe) {
        this.owner = owner;
        this.required = Set.copyOf(required);
        this.observe = observe;
    }

    void enqueue(String name, List<Object> arguments, boolean defer, Collection<String> targets,
                 NativeDispatch.LocalFunction invoke) {
        var phase = owner.snapshot().phase();
        var approved = required.stream().filter(Call.class::isInstance).map(Call.class::cast)
                .filter(call -> call.phase().equals(phase) && call.name().equals(name)
                && call.arguments().equals(arguments)).findFirst().orElse(null);
        if (running || linkRunning || !defer || targets.size() != 1 || !targets.iterator().next().equalsIgnoreCase("self")
                || approved == null || calls.containsKey(approved) || !owner.scopedScripts().ownsFunction(name)) {
            emit(phase, name, State.REJECTED, null);
            throw owner.rejectDeferred("Unapproved, duplicate or nested deferred local call");
        }
        enqueue(approved, () -> invoke.invoke(approved.name(), approved.arguments()));
    }

    void dispatchLink(String linkText, String name, String arguments, boolean defer, Collection<String> targets,
                      NativeDispatch.LocalLink invoke) throws ParserException {
        var phase = owner.snapshot().phase();
        var recipient = targets.size() == 1 ? targets.iterator().next().toLowerCase(java.util.Locale.ROOT) : "";
        var link = new Link(phase, name, arguments, recipient, defer);
        if (linkRunning || (defer && running) || (!recipient.equals("self") && !recipient.equals("all"))
                || !required.contains(link) || calls.containsKey(link) || !owner.ownsLinkMacro(name)) {
            emit(phase, name, State.REJECTED, null);
            throw owner.rejectDeferred("Unapproved, duplicate or nested offline macro link");
        }
        Invoke local = () -> {
            linkRunning = true;
            try {
                invoke.run();
                return new Delivery(linkText, arguments, recipient, recipient.equals("all"));
            } finally {
                linkRunning = false;
            }
        };
        if (defer) {
            enqueue(link, local);
            return;
        }

        var work = new Work();
        calls.put(link, work);
        transition(link, work, State.EXECUTING, null);
        try {
            var result = local.run();
            owner.checkDeferredResult();
            transition(link, work, State.COMPLETED, result);
        } catch (ParserException | RuntimeException error) {
            failExecution(link, work, error);
            throw error;
        } catch (Error fatal) {
            fatalExecution(link, work, fatal);
            throw fatal;
        }
    }

    private void enqueue(Request request, Invoke invoke) {
        owner.callbackLibrary();
        var work = new Work();
        calls.put(request, work);
        transition(request, work, State.QUEUED, null);
        try {
            EventQueue.invokeLater(() -> run(request, work, invoke));
        } catch (RuntimeException error) {
            transition(request, work, State.REJECTED, null);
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

    private void run(Request call, Work work, Invoke invoke) {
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
            var result = invoke.run();
            owner.checkDeferredResult();
            transition(call, work, State.COMPLETED, result);
        } catch (ParserException | RuntimeException error) {
            failExecution(call, work, error);
        } catch (Error fatal) {
            fatalExecution(call, work, fatal);
            throw fatal;
        } finally {
            close.run();
            running = false;
            finishIfReady();
        }
    }

    private void failExecution(Request request, Work work, Exception error) {
        boolean uncertain = owner.scopedScripts().expired();
        transition(request, work, uncertain ? State.UNCERTAIN : State.FAILED, null);
        failed(owner.rejectDeferred("Owned local execution failed", uncertain ? new Uncertain(error) : error));
    }

    private void fatalExecution(Request request, Work work, Error error) {
        transition(request, work, State.UNCERTAIN, null);
        failed(owner.rejectDeferred("Owned local execution outcome uncertain", new Uncertain(error)));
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

    private void transition(Request call, Work work, State state, Object result) {
        work.state = state;
        emit(call.phase(), call.name(), state, result);
    }

    List<Event> events() { return List.copyOf(events); }

    private void emit(String phase, String name, State state, Object result) {
        var event = new Event(Instant.now(), phase, name, state, result);
        if (events.size() < 8 * required.size() + 1) events.add(event);
        if (observe != null) observe.accept(event);
    }
}
