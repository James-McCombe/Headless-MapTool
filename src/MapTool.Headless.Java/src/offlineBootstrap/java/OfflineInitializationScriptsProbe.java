// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.MapToolLineParser;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;
import org.graalvm.polyglot.Context;

/** Guarded qualification for the project-owned resource and script fixture. */
public final class OfflineInitializationScriptsProbe {
    private static final String NS = "org.headless.scoped";
    private static final String UNRELATED = "org.headless.unrelated";
    private static final String MTS = NS + ".value";
    private static final String VERIFIED = NS + ".verified";
    private static final String JS = "js." + NS + ".value";
    private static final Duration BUDGET = Duration.ofSeconds(20);
    private static final ScopedInitializationScripts.Effects EFFECTS = new ScopedInitializationScripts.Effects(
            Set.of("public/init.js"), Set.of("public/init.js"), Set.of(NS),
            Map.of(MTS, "init@lib:" + NS, VERIFIED, "init@lib:" + NS), Set.of(JS));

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

    private static void run(String scenario, Path archive, String sha, String assetKey) throws Exception {
        phase("offline bootstrap begin");
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var map = campaign.getZones().getFirst();
            var id = campaign.getId().toString();
            var before = campaign.toDto();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Native fixture asset identity");
            var unrelated = new AtomicReference<JSContext>();
            var named = new AtomicReference<JSContext>();
            var addOn = new AtomicReference<Context>();
            var functions = UserDefinedMacroFunctions.getInstance();
            var otherPreparation = scenario.equals("positive") ? new OfflineLibraryPreparation(campaign, data) : null;
            phase("fixture prepared; unrelated registrations and authorization controls begin");

            EventQueue.invokeAndWait(() -> {
                try {
                    unrelated.set(JSScriptEngine.registerContext(UNRELATED, true, true));
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
                functions.defineFunction(MapToolLineParser.expressionParser.getParser(), UNRELATED + ".value",
                        "unused@lib:" + UNRELATED, false, true);
                require(!functions.isFunctionDefined(MTS) && !JSMacro.isFunctionDefined(JS)
                        && !JSScriptEngine.hasContext(NS) && !new LibraryManager().addOnLibraryExists(NS),
                        "Initial fixture state must be absent");
                if (scenario.equals("positive")) {
                    var wrongSession = new OfflineLibraryActivation(campaign, map,
                            otherPreparation, identity, EFFECTS, BUDGET);
                    rejected(IllegalArgumentException.class, () -> wrongSession.activate(id, identity));
                    var expired = new OfflineLibraryActivation(campaign, map, preparation, identity,
                            EFFECTS, Duration.ofNanos(1));
                    rejected(CompletionException.class, () -> expired.activate(id, identity));
                    phase("wrong session and expired grant rejected before registration");
                }
            });

            var activation = scenario.equals("no-grant")
                    ? new OfflineLibraryActivation(campaign, map, preparation, identity, null)
                    : new OfflineLibraryActivation(campaign, map, preparation, identity, EFFECTS, BUDGET);
            try {
                EventQueue.invokeAndWait(() -> {
                    if (scenario.equals("positive")) {
                        rejected(IllegalArgumentException.class, () -> activation.activate("wrong-campaign", identity));
                        var wrong = new OfflineLibraryPreparation.Identity(sha, UNRELATED, "1.0.0");
                        rejected(IllegalArgumentException.class, () -> activation.activate(id, wrong));
                        require(!new LibraryManager().addOnLibraryExists(NS), "Rejected grant registered a library");
                    }
                    phase("native initialization dispatch");
                    activation.activate(id, identity);
                });
                var result = activation.await(Duration.ofSeconds(23));
                phase("native result " + result.outcome() + " at " + result.phase());
                require(result.registered(), "Fixture did not reach native registration");

                if (scenario.equals("positive")) {
                    require(result.outcome() == OfflineLibraryActivation.Outcome.INITIALIZED, "Fixture did not initialize");
                    EventQueue.invokeAndWait(() -> {
                        require(new LibraryManager().getLibrary(NS).orElse(null) == prepared.library(),
                                "Native registry does not own the prepared library");
                        require(functions.isFunctionDefined(MTS) && functions.isFunctionDefined(VERIFIED)
                                && JSMacro.isFunctionDefined(JS), "Expected native registrations absent");
                        named.set(JSScriptEngine.getContexts().stream().filter(c -> c.name().equals(NS))
                                .findFirst().orElseThrow());
                        addOn.set(activation.ownedScriptContext());
                        require(addOn.get() != null && addOn.get() != named.get().context()
                                && JSScriptEngine.ownsAddOnContext("addon:" + NS, addOn.get()),
                                "Native contexts not both owned");
                        rejected(IllegalStateException.class, () -> activation.activate(id, identity));
                    });
                    var flag = activation.datastore().getProperty("addon:", NS, "internal:needsInit")
                            .get(3, TimeUnit.SECONDS);
                    require(!flag.isUndefined() && !flag.asBoolean(), "First-init flag should be false");
                    phase("native callback assertions reached terminal alias: static=21 * 2; URI=42 MTScript=7 JS=11");
                } else {
                    String expectedPhase = scenario.equals("no-grant") ? "onFirstInit JavaScript" : "onFirstInit MTScript";
                    boolean hasGrant = !scenario.equals("no-grant");
                    String expectedFailure = hasGrant ? "ParserException" : "PolyglotException";
                    require(result.outcome() == OfflineLibraryActivation.Outcome.FAILED
                            && expectedPhase.equals(result.phase()) && expectedFailure.equals(result.failureType()),
                            "Wrong pre-effect rejection: " + result);
                    EventQueue.invokeAndWait(() -> {
                        require(JSMacro.isFunctionDefined(JS) == hasGrant && JSScriptEngine.hasContext(NS) == hasGrant,
                                "Unexpected effects before rejection");
                        require(!functions.isFunctionDefined(MTS) && !functions.isFunctionDefined(VERIFIED)
                                && !functions.isFunctionDefined(NS + ".denied"), "Rejected registration escaped");
                    });
                }
            } finally {
                var disposal = activation.dispose(Duration.ofSeconds(5));
                phase("native disposal " + disposal.state());
                require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native disposal incomplete");
            }

            EventQueue.invokeAndWait(() -> {
                require(!new LibraryManager().addOnLibraryExists(NS) && !JSScriptEngine.hasAddOnContext("addon:" + NS)
                        && !JSScriptEngine.hasContext(NS) && !functions.isFunctionDefined(MTS)
                        && !functions.isFunctionDefined(VERIFIED) && !JSMacro.isFunctionDefined(JS),
                        "Owned registrations survived disposal");
                var parser = MapToolLineParser.expressionParser.getParser();
                require(parser.getFunction(MTS) == null && parser.getFunction(JS) == null,
                        "Native parser still resolves a disposed function");
                require(JSScriptEngine.getContexts().contains(unrelated.get())
                        && parser.getFunction(UNRELATED + ".value") == functions, "Unrelated registrations changed");
                if (named.get() != null) {
                    rejected(IllegalStateException.class, () -> named.get().context().getBindings("js"));
                    rejected(IllegalStateException.class, () -> addOn.get().getBindings("js"));
                }
                rejected(IllegalStateException.class, () -> ScopedInitializationScripts.readStatic(NS, "public/init.js"));
                require(campaign.toDto().equals(before) && Window.getWindows().length == 0, "Native model changed");
            });
            require(!activation.datastore().hasPropertyNamespace("addon:", NS).get(3, TimeUnit.SECONDS),
                    "Owned datastore namespace survived");
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Unexpected guarded I/O");
            phase("owned registrations disposed; unrelated registrations and campaign preserved");
            System.out.printf("PASS %s campaign=%s assetKey=%s%n", scenario, id, assetKey);
        }
    }

    private static void phase(String text) {
        System.err.printf("PHASE %s %s%n", Instant.now(), text);
    }

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static void rejected(Class<? extends RuntimeException> kind, Check operation) {
        try {
            operation.run();
        } catch (Exception failure) {
            if (kind.isInstance(failure)) return;
            throw new AssertionError("Wrong rejection", failure);
        }
        throw new AssertionError("Expected rejection: " + kind.getSimpleName());
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
