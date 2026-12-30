// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.ScopedInitializationScripts.StepKind.*;

import java.awt.EventQueue;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;

/** Exercises approved inert registration, replacement and denial through native MapTool. */
public final class OfflineRegistrationOnlyProbe {
    private static final String NS = "org.headless.regonly";
    private static final String FIRST = "onFirstInit MTScript";
    private static final String LATER = "onInit MTScript";
    private static final String HELPER = "js.mt.inert_helper";
    private static final String CONTROL = "js." + NS + ".verify";
    private static final String INCIDENTAL = "js.org.headless.preserved.value";
    private static final String INSTALL = "public/first.js";
    private static final String TEST = "public/init.js";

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

    private static ScopedInitializationScripts.Step step(String phase, ScopedInitializationScripts.StepKind kind,
                                                         String target) {
        return new ScopedInitializationScripts.Step(phase, kind, target);
    }

    private static ScopedInitializationScripts.Effects effects(Path archive, String test,
            OfflineLibraryPreparation.Prepared prepared) throws Exception {
        var resources = new HashMap<String, ScopedInitializationScripts.ResourceIdentity>();
        try (var zip = new ZipFile(archive.toFile())) {
            for (var path : List.of(INSTALL, TEST)) {
                try (var stream = zip.getInputStream(zip.getEntry("library/" + path))) {
                    byte[] bytes = stream.readAllBytes();
                    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    resources.put(path, new ScopedInitializationScripts.ResourceIdentity(bytes.length,
                            test.equals("digest") && path.equals(INSTALL) ? "0".repeat(64) : digest));
                }
            }
        }
        var steps = new HashSet<>(List.of(step(FIRST, CONTEXT, NS), step(LATER, CONTEXT, NS),
                step(FIRST, RESOURCE, NS + ":" + INSTALL), step(LATER, RESOURCE, NS + ":" + INSTALL),
                step(LATER, RESOURCE, NS + ":" + TEST), step(FIRST, JS_REGISTER, HELPER),
                step(LATER, JS_REGISTER, HELPER), step(LATER, JS_REGISTER, CONTROL)));
        if (!Set.of("direct", "rest").contains(test)) steps.add(step(LATER, JS_CALL, CONTROL));
        if (test.equals("bridge")) steps.add(step(LATER, EVAL, "[h: js.mt.inert_helper()]"));
        var replacements = new ScopedInitializationScripts.Replacements(Map.of(NS, LATER), Map.of(),
                Map.of(HELPER, new ScopedInitializationScripts.JavaScriptReplacement(LATER, NS, INSTALL)));
        var owner = test.equals("foreign-profile") ? OfflineLibraryPreparation.REVIEWED_FRAMEWORK : prepared.identity();
        var rule = new ScopedInitializationScripts.RegistrationOnly(owner, prepared.nativeAssetKey(), HELPER, NS,
                INSTALL, resources.get(INSTALL), "inert_helper");
        return new ScopedInitializationScripts.Effects(Set.of(), resources.keySet(), Set.of(NS), Map.of(),
                Set.of(CONTROL), replacements, new ScopedInitializationScripts.LinkedPlan(steps, resources, 4096), rule);
    }

    private static void run(String test, Path archive, String sha, String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var zone = campaign.getZones().getFirst();
            var baseline = campaign.toDto();
            var id = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(sha, NS, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var prepared = preparation.prepareActivationFixture(archive, identity, id);
            require(assetKey.equals(prepared.nativeAssetKey()), "Wrong fixture asset");
            var cleanup = Duration.ofSeconds(5);
            var contract = new OfflineLibraryActivation.Scenario(prepared, zone.getId(), Duration.ofSeconds(20), cleanup,
                    effects(archive, test, prepared), null, null, List.of(), Set.of(), Set.of());
            var foreign = new AtomicReference<JSContext>();
            var trace = new AtomicReference<List<ScopedInitializationScripts.Step>>();
            var activationRef = new AtomicReference<OfflineLibraryActivation>();
            var activation = new OfflineLibraryActivation(campaign, zone, preparation, contract, failure -> {
                var owner = activationRef.get();
                require(owner.snapshot().lifecycle() == OfflineLibraryActivation.Lifecycle.CANCELLING,
                        "Failed scenario retained authority");
                trace.set(owner.scopedScripts().linkedTrace());
            });
            activationRef.set(activation);
            EventQueue.invokeAndWait(() -> {
                try {
                    foreign.set(JSScriptEngine.registerContext("org.headless.preserved", true, true));
                    JSScriptEngine.getJSScriptEngine().evalScript(foreign.get(),
                            "MTScript.registerMacro('org.headless.preserved.value', () => 13);", true);
                } catch (Exception error) {
                    throw new AssertionError("Unrelated registration setup failed", error);
                }
                activation.activate(id, identity);
            });

            boolean positive = test.equals("positive");
            var result = activation.await(Duration.ofSeconds(22));
            require(result.outcome() == (positive ? OfflineLibraryActivation.Outcome.INITIALIZED
                    : OfflineLibraryActivation.Outcome.FAILED), "Unexpected native outcome " + result);
            if (positive) {
                require(JSMacro.isFunctionDefined(HELPER), "Native registration missing before disposal");
                require(activation.scopedScripts().retiredContexts().size() == 1, "Context was not replaced");
                trace.set(activation.scopedScripts().linkedTrace());
            }
            require(trace.get() != null, "Native trace missing");
            if (positive || Set.of("direct", "bridge", "guest-alias", "rest").contains(test)) {
                require(trace.get().stream().filter(s -> s.kind() == JS_REGISTER && HELPER.equals(s.target())).count() == 2,
                        "Registration or replacement did not occur");
            }
            System.out.println("REGISTRATION " + new com.google.gson.Gson().toJson(trace.get()));
            var disposal = positive ? activation.dispose(cleanup) : activation.awaitScenarioCleanup(cleanup);
            System.err.println("native disposal " + disposal.state());
            require(disposal.state() == OfflineLibraryActivation.Lifecycle.DISPOSED, "Native cleanup failed");
            EventQueue.invokeAndWait(() -> {
                require(!JSMacro.isFunctionDefined(HELPER) && !JSMacro.isFunctionDefined(CONTROL)
                        && !JSScriptEngine.hasContext(NS) && preparation.current() == null
                        && !new LibraryManager().addOnLibraryExists(NS) && baseline.equals(campaign.toDto()),
                        "Native session state survived disposal");
                require(JSMacro.isFunctionDefined(INCIDENTAL) && JSScriptEngine.getContexts().contains(foreign.get()),
                        "Unrelated registration was removed");
            });
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0
                    && IsolatedNetworkGuard.offlineProtectedWrites() == 0, "Unexpected guarded I/O");
            System.out.printf("PASS %s assetKey=%s%n", test, assetKey);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
