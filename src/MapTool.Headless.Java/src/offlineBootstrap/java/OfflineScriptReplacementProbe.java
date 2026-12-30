// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Exercises native same-target MTScript repeats and JavaScript macro rebinding with reviewed inert scripts. */
public final class OfflineScriptReplacementProbe {
    private static final String NS = "org.headless.replace";
    private static final String FOREIGN = "org.headless.unrelated";
    private static final String MTS = NS + ".mtsvalue";
    private static final String JS = "js." + NS + ".jsvalue";
    private static final String FOREIGN_MTS = FOREIGN + ".mtsvalue";
    private static final String FOREIGN_JS = "js." + FOREIGN + ".jsvalue";
    private static final String TARGET = "init@lib:" + NS;
    private static final String INIT = "onInit MTScript";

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

    private static ScopedInitializationScripts.Effects effects(String scenario) {
        return new ScopedInitializationScripts.Effects(Set.of(), Set.of("public/first.js", "public/init.js"),
                Set.of(NS, FOREIGN), Map.of(MTS, TARGET, FOREIGN_MTS, TARGET), Set.of(JS, FOREIGN_JS),
                new ScopedInitializationScripts.Replacements(
                        Set.of("missing-context", "same-context").contains(scenario) ? Map.of()
                                : Map.of(NS, INIT, FOREIGN, INIT),
                        scenario.equals("missing-mt") ? Map.of() : Map.of(MTS, INIT, FOREIGN_MTS, INIT),
                        scenario.equals("missing-js") ? Map.of() : Map.of(
                                JS, new ScopedInitializationScripts.JavaScriptReplacement(INIT, NS, "public/init.js"),
                                FOREIGN_JS, new ScopedInitializationScripts.JavaScriptReplacement(
                                        INIT, NS, "public/init.js"))));
    }

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        phase("bootstrap");
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var map = campaign.getZones().getFirst();
            var id = campaign.getId().toString();
            var before = campaign.toDto();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Native archive identity");
            var parser = MapToolLineParser.expressionParser.getParser();
            var functions = UserDefinedMacroFunctions.getInstance();
            var unrelated = new AtomicReference<JSContext>();
            var initialAliases = new AtomicReference<Set<String>>();
            var ownedContexts = new AtomicReference<List<JSContext>>(List.of());
            var budget = scenario.equals("expired") ? Duration.ofNanos(1) : Duration.ofSeconds(20);
            var plan = effects(scenario);
            var activation = new OfflineLibraryActivation(campaign, map, preparation, identity, plan, budget);
            var otherPreparation = scenario.equals("wrong-session") ? new OfflineLibraryPreparation(campaign, data) : null;
            boolean positive = Set.of("replace", "same-context").contains(scenario);
            boolean preAdmission = Set.of("wrong-library", "wrong-session", "expired").contains(scenario);

            try {
                EventQueue.invokeAndWait(() -> {
                    checked(() -> {
                        unrelated.set(JSScriptEngine.registerContext(FOREIGN, true, true));
                        JSScriptEngine.getJSScriptEngine().evalScript(unrelated.get(),
                                "MTScript.registerMacro('org.headless.unrelated.jsvalue', () => 99);", true);
                    });
                    functions.defineFunction(parser, FOREIGN_MTS, "unused@lib:" + FOREIGN, false, true);
                    initialAliases.set(Set.copyOf(Arrays.asList(functions.getAliases())));
                    require(parser.getFunction(MTS) == null && parser.getFunction(JS) == null
                            && !JSScriptEngine.hasContext(NS), "Fixture registrations preexist");
                    phase("before: unrelated native aliases and context present; fixture entries absent");
                    switch (scenario) {
                        case "wrong-library" -> rejected(IllegalArgumentException.class, () -> activation.activate(id,
                                new OfflineLibraryPreparation.Identity(sha, FOREIGN, "1.0.0")));
                        case "wrong-session" -> {
                            var other = new OfflineLibraryActivation(campaign, map, otherPreparation, identity, plan, budget);
                            rejected(IllegalArgumentException.class, () -> other.activate(id, identity));
                            otherPreparation.close();
                        }
                        case "expired" -> rejected(CompletionException.class, () -> activation.activate(id, identity));
                        default -> activation.activate(id, identity);
                    }
                    if (preAdmission) require(!new LibraryManager().addOnLibraryExists(NS) && activation.completedResult() == null,
                            "Rejected activation registered a library");
                });
                if (!preAdmission) {
                    var result = activation.await(Duration.ofSeconds(23));
                    phase("native result " + result);
                    require(result.registered() && result.outcome() == (positive
                            ? OfflineLibraryActivation.Outcome.INITIALIZED : OfflineLibraryActivation.Outcome.FAILED),
                            "Unexpected activation outcome");
                    if (!positive) {
                        String expectedPhase = scenario.equals("wrong-phase") ? "onFirstInit MTScript" : INIT;
                        require(expectedPhase.equals(result.phase()) && result.failureType().equals("ParserException"),
                                "Wrong rejection phase or type");
                    }
                }

                EventQueue.invokeAndWait(() -> {
                    require(JSScriptEngine.getContexts().contains(unrelated.get())
                            && parser.getFunction(FOREIGN_MTS) == functions && parser.getFunction(FOREIGN_JS) != null,
                            "Unrelated registrations changed");
                    var expectedAliases = new HashSet<>(initialAliases.get());
                    if (!preAdmission) {
                        expectedAliases.add(MTS);
                        require(parser.getFunction(MTS) == functions && parser.getFunction(JS) != null,
                                "Native fixture aliases absent");
                        var current = JSScriptEngine.getContexts().stream().filter(c -> c.name().equals(NS))
                                .findFirst().orElseThrow();
                        var retired = activation.scopedScripts().retiredContexts();
                        boolean replaced = Set.of("replace", "missing-js", "wrong-source", "wrong-context",
                                "unrelated-js", "replay").contains(scenario);
                        require(retired.size() == (replaced ? 1 : 0), "Unexpected retired contexts");
                        if (replaced) {
                            var old = retired.getFirst();
                            require(old != current && old.context() != current.context()
                                    && !JSScriptEngine.getContexts().contains(old)
                                    && old.context().getBindings("js").getMember("fixtureGeneration").asInt() == 1,
                                    "Previous context still registered, or unexpectedly disposed");
                        }
                        var contexts = new java.util.ArrayList<>(retired);
                        contexts.add(current);
                        ownedContexts.set(List.copyOf(contexts));
                        if (positive || scenario.equals("replay")) {
                            require(current.context().getBindings("js").getMember("fixtureGeneration").asInt() == 2,
                                    "New JavaScript implementation did not run in the owned context");
                            phase("native assertions verified MTScript 7 in both phases and JavaScript 11 then 22");
                        }
                        phase("after: fixture aliases present; retired contexts=" + retired.size());
                        rejected(IllegalStateException.class, () -> activation.activate(id, identity));
                    }
                    require(Set.copyOf(Arrays.asList(functions.getAliases())).equals(expectedAliases),
                            "Unexpected MTScript aliases or native redefinition history");
                });
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(parser.getFunction(MTS) == null && parser.getFunction(JS) == null
                        && !JSScriptEngine.hasContext(NS) && !JSScriptEngine.hasAddOnContext("addon:" + NS)
                        && !new LibraryManager().addOnLibraryExists(NS), "Owned registrations survived disposal");
                for (var context : ownedContexts.get())
                    rejected(IllegalStateException.class, () -> context.context().getBindings("js"));
                require(JSScriptEngine.getContexts().contains(unrelated.get())
                        && Set.copyOf(Arrays.asList(functions.getAliases())).equals(initialAliases.get()),
                        "Unrelated ownership changed during disposal");
                checked(() -> {
                    var unrelatedFunction = parser.getFunction(FOREIGN_JS);
                    Object answer = unrelatedFunction.evaluate(parser, new MapToolVariableResolver(null), FOREIGN_JS, List.of());
                    require(answer instanceof BigDecimal number && number.intValueExact() == 99,
                            "Unrelated JavaScript implementation was not preserved");
                    JSScriptEngine.removeContext(FOREIGN, true);
                    unrelated.get().context().close();
                });
                rejected(IllegalStateException.class, () -> activation.activate(id, identity));
                require(campaign.toDto().equals(before) && Window.getWindows().length == 0, "Native model changed");
            });
            require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                    "Owned datastore namespace survived");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            phase("after disposal: owned aliases unavailable; owned contexts closed; unrelated result=99");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static void phase(String text) {
        System.err.printf("PHASE %s %s%n", Instant.now(), text);
    }

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static void checked(Check action) {
        try {
            action.run();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static void rejected(Class<? extends RuntimeException> kind, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (kind.isInstance(failure)) return;
            throw new AssertionError("Wrong rejection", failure);
        }
        throw new AssertionError("Expected rejection: " + kind.getSimpleName());
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
