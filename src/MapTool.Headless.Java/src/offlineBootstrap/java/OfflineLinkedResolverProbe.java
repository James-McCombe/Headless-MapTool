// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.ScopedInitializationScripts.StepKind.*;

import com.google.gson.Gson;
import java.awt.EventQueue;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Exercises direct native registered calls and nested, digest-bound JS resources. */
public final class OfflineLinkedResolverProbe {
    private static final String NS = "org.headless.linked";
    private static final String ENTRY = "js." + NS + ".entry";
    private static final String TIMES = NS + ".times";
    private static final String POISON = NS + ".poison";
    private static final String FOREIGN = "org.headless.unrelated";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String LATER = "onInit MTScript";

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

    private static String linkedLoad(String scenario) {
        String uri = switch (scenario) {
            case "external" -> "file:///unapproved-linked.js";
            case "missing-resource" -> "lib://" + NS + "/other.js";
            default -> "lib://" + NS + "/init.js";
        };
        return "[h: js.evalURI(\"" + NS + "\", \"" + uri + "\", \"helper\")]";
    }

    private static ScopedInitializationScripts.Step step(String phase, ScopedInitializationScripts.StepKind kind,
                                                         String target) {
        return new ScopedInitializationScripts.Step(phase, kind, target);
    }

    private static ScopedInitializationScripts.Effects effects(Path archive, String scenario) throws Exception {
        var resources = new HashMap<String, ScopedInitializationScripts.ResourceIdentity>();
        try (var zip = new ZipFile(archive.toFile())) {
            for (String path : List.of("public/first.js", "public/init.js")) {
                try (var input = zip.getInputStream(zip.getEntry("library/" + path))) {
                    byte[] bytes = input.readAllBytes();
                    String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    resources.put(path, new ScopedInitializationScripts.ResourceIdentity(bytes.length,
                            scenario.equals("digest") && path.endsWith("first.js") ? "0".repeat(64) : digest));
                }
            }
        }
        var steps = new HashSet<>(List.of(step(FIRST, CONTEXT, NS), step(FIRST, RESOURCE, NS + ":public/first.js"),
                step(scenario.equals("wrong-phase") ? LATER : FIRST, JS_REGISTER, ENTRY),
                step(FIRST, MT_REGISTER, TIMES), step(FIRST, JS_CALL, ENTRY),
                step(FIRST, EVAL, "[r: " + TIMES + "(3)]"), step(FIRST, MT_CALL, TIMES),
                step(LATER, MT_REGISTER, POISON), step(LATER, MT_CALL, POISON), step(LATER, LIST, ""),
                step(LATER, JS_CALL, ENTRY), step(LATER, EVAL, linkedLoad(scenario)),
                step(LATER, RESOURCE, NS + ":public/init.js"), step(LATER, EVAL, "[r: " + TIMES + "(7)]"),
                step(LATER, MT_CALL, TIMES)));
        var repeated = step(FIRST, EVAL, "[r: 6 * 7]");
        var counts = scenario.startsWith("counted-") ? Map.of(repeated, 2) : Map.<ScopedInitializationScripts.Step, Integer>of();
        steps.addAll(counts.keySet());
        boolean replace = scenario.equals("replace");
        if (replace) {
            steps.add(step(LATER, CONTEXT, NS));
            steps.add(step(LATER, RESOURCE, NS + ":public/first.js"));
            steps.add(step(LATER, JS_REGISTER, ENTRY));
        }
        var replacements = new ScopedInitializationScripts.Replacements(replace ? Map.of(NS, LATER) : Map.of(),
                Map.of(), replace ? Map.of(ENTRY, new ScopedInitializationScripts.JavaScriptReplacement(
                        LATER, NS, "public/first.js")) : Map.of());
        return new ScopedInitializationScripts.Effects(Set.of(), resources.keySet(), Set.of(NS),
                Map.of(TIMES, "init@lib:" + NS, POISON, "init@lib:" + NS), Set.of(ENTRY), replacements,
                new ScopedInitializationScripts.LinkedPlan(steps, resources, scenario.equals("budget") ? 16 : 4096, counts));
    }

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var zone = campaign.getZones().getFirst();
            var baseline = campaign.toDto();
            String id = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Fixture identity differs");
            var scripts = effects(archive, scenario);
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var cleanup = Duration.ofSeconds(5);
            var contract = new OfflineLibraryActivation.Scenario(prepared, zone.getId(), budget, cleanup, scripts,
                    null, null, List.of(), Set.of(), Set.of());
            var owner = new AtomicReference<OfflineLibraryActivation>();
            var trace = new AtomicReference<List<ScopedInitializationScripts.Step>>(List.of());
            var contexts = new ArrayList<JSContext>();
            var foreign = new AtomicReference<JSContext>();
            var originalResolver = new AtomicReference<MapToolVariableResolver>();
            var failure = new AtomicReference<String>("");
            var activation = scenario.equals("missing")
                    ? new OfflineLibraryActivation(campaign, zone, preparation, identity, null)
                    : scenario.equals("missing-envelope")
                        ? new OfflineLibraryActivation(campaign, zone, preparation, identity, scripts, budget)
                        : new OfflineLibraryActivation(campaign, zone, preparation, contract, result -> {
                        var session = owner.get();
                        require(session.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.CANCELLING,
                                "Failure did not revoke linked authority");
                        failure.set(result.phase());
                        trace.set(session.scopedScripts().linkedTrace());
                        JSScriptEngine.getContexts().stream().filter(c -> c.name().equals(NS)).forEach(contexts::add);
                    });
            owner.set(activation);
            var unrelated = scenario.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, data) : null;
            boolean preflight = Set.of("wrong-campaign", "wrong-session", "wrong-library", "expired", "missing-envelope").contains(scenario);
            boolean positive = Set.of("reuse", "replace", "counted-eval").contains(scenario);
            boolean automatic = !preflight && !positive && !scenario.equals("missing");

            try {
                EventQueue.invokeAndWait(() -> {
                    originalResolver.set(MacroJavaScriptBridge.getInstance().getVariableResolver());
                    checked(() -> {
                        foreign.set(JSScriptEngine.registerContext(FOREIGN, true, true));
                        JSScriptEngine.getJSScriptEngine().evalScript(foreign.get(),
                                "MTScript.registerMacro('org.headless.unrelated.value', () => 99);", true);
                    });
                    phase("native activation request " + scenario);
                    switch (scenario) {
                        case "wrong-campaign" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate("different-campaign", identity));
                        case "wrong-library" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate(id, new OfflineLibraryPreparation.Identity(sha, FOREIGN, "1.0.0")));
                        case "wrong-session" -> {
                            var other = new OfflineLibraryActivation(campaign, zone, unrelated, contract, null);
                            rejected(IllegalArgumentException.class, () -> other.activate(id, identity));
                            unrelated.close();
                        }
                        case "missing-envelope" -> rejected(IllegalArgumentException.class,
                                () -> activation.activate(id, identity));
                        case "expired" -> rejected(CompletionException.class, () -> activation.activate(id, identity));
                        default -> activation.activate(id, identity);
                    }
                });
                if (!preflight) {
                    var result = activation.await(Duration.ofSeconds(23));
                    phase("native initialization " + result);
                    require(result.initialized() == positive && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Unexpected native initialization outcome");
                }
                if (positive) EventQueue.invokeAndWait(() -> {
                    var scope = activation.scopedScripts();
                    trace.set(scope.linkedTrace());
                    contexts.addAll(scope.retiredContexts());
                    var live = JSScriptEngine.getContexts().stream().filter(c -> c.name().equals(NS)).findFirst().orElseThrow();
                    contexts.add(live);
                    require(contexts.size() == (scenario.equals("replace") ? 2 : 1)
                            && contexts.getFirst().context().getBindings("js").getMember("proof1").asInt() == 37,
                            "First-phase native result or context ownership differs");
                    var bindings = live.context().getBindings("js");
                    require(bindings.getMember("proof2").asInt() == 77
                            && bindings.getMember("nestedResource").asString().equals("second-linked-resource"),
                            "Nested resource or later native result differs");
                    var after = trace.get();
                    require(after.contains(step(LATER, LIST, ""))
                            && after.indexOf(step(LATER, JS_CALL, ENTRY)) < after.indexOf(step(LATER, RESOURCE, NS + ":public/init.js"))
                            && after.indexOf(step(LATER, RESOURCE, NS + ":public/init.js")) < after.indexOf(step(LATER, MT_CALL, TIMES)),
                            "Direct, linked and nested native call order differs");
                    require(contexts.size() == 1 || !JSScriptEngine.getContexts().contains(contexts.getFirst()),
                            "Retired context is still registered");
                });
            } finally {
                var result = automatic ? activation.awaitScenarioCleanup(cleanup) : activation.dispose(cleanup);
                phase("native disposal " + result.state());
                require(result.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                var parser = MapToolLineParser.expressionParser.getParser();
                require(parser.getFunction(ENTRY) == null && parser.getFunction(TIMES) == null
                        && parser.getFunction(POISON) == null && !JSScriptEngine.hasContext(NS)
                        && !JSScriptEngine.hasAddOnContext("addon:" + NS) && !new LibraryManager().addOnLibraryExists(NS)
                        && JSScriptEngine.getContexts().contains(foreign.get()) && baseline.equals(campaign.toDto()),
                        "Owned linked state survived, or unrelated native state changed");
                for (var context : contexts)
                    rejected(IllegalStateException.class, () -> context.context().getBindings("js"));
                checked(() -> {
                    var answer = parser.getFunction("js." + FOREIGN + ".value").evaluate(
                            parser, new MapToolVariableResolver(null), "js." + FOREIGN + ".value", List.of());
                    require(answer instanceof java.math.BigDecimal decimal && decimal.intValueExact() == 99,
                            "Unrelated registration did not remain usable");
                });
                if (!scenario.equals("missing"))
                    require(MacroJavaScriptBridge.getInstance().getVariableResolver() == originalResolver.get(),
                            "Scenario callback left its native bridge resolver behind");
                checked(() -> JSScriptEngine.removeContext(FOREIGN, true));
                foreign.get().context().close();
                rejected(IllegalStateException.class, () -> activation.activate(id, identity));
                rejected(IllegalStateException.class, () -> ScopedInitializationScripts.checkInvocation(ENTRY, true));
            });
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            if (automatic) {
                if (scenario.equals("counted-incomplete")) {
                    require(trace.get().contains(step(LATER, MT_CALL, TIMES)), "Native later callback did not finish");
                } else {
                    String expected = Set.of("missing-resource", "external", "nested").contains(scenario) ? LATER : FIRST;
                    require(failure.get().equals(expected), "Denial occurred in an unexpected native phase");
                    var last = trace.get().isEmpty() ? null : trace.get().getLast();
                    var expectedLast = switch (scenario) {
                        case "context" -> null;
                        case "digest", "registration", "wrong-phase", "budget" -> step(FIRST, RESOURCE, NS + ":public/first.js");
                        case "replay" -> step(FIRST, MT_CALL, TIMES);
                        case "counted-overrun" -> step(FIRST, EVAL, "[r: 6 * 7]");
                        case "external", "missing-resource" -> step(LATER, EVAL, linkedLoad(scenario));
                        case "nested" -> step(LATER, RESOURCE, NS + ":public/init.js");
                        default -> throw new IllegalArgumentException(scenario);
                    };
                    require(java.util.Objects.equals(last, expectedLast), "Denial did not stop at the reviewed boundary");
                }
            }
            System.out.println("LINKED " + new Gson().toJson(Map.of("case", scenario, "steps", trace.get(),
                    "resourceIdentities", scripts.linked().resources(), "nativeDisposal", true,
                    "results", positive ? List.of(37, 77) : List.of(), "knownContextCount", contexts.size())));
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static void phase(String text) { System.err.printf("PHASE %s %s%n", Instant.now(), text); }

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static void checked(Check action) {
        try { action.run(); } catch (Exception error) { throw new IllegalStateException(error); }
    }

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
