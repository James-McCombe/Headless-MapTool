// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.sheet.stats.StatSheetManager;
import org.graalvm.polyglot.HostAccess;

/** Runs only the deterministic callback fixture supplied by the guarded test driver. */
public final class OfflineLibraryActivationProbe {
    private static final String TYPE = "addon:";
    private static final String NAMESPACE = "org.headless.activation";
    private static final String UNRELATED = "org.headless.unrelated";
    private static final String FLAG = "internal:needsInit";
    private static final String ORDER = "order";

    public static final class MarkerApi {
        private OfflineLibraryActivation owner;
        private final boolean fail;
        private final String session;
        private final java.util.function.Consumer<OfflineLibraryActivation> afterFirstMarker;

        MarkerApi(String session) {
            this(session, ignored -> {});
        }

        MarkerApi(String session, java.util.function.Consumer<OfflineLibraryActivation> afterFirstMarker) {
            this.session = session;
            this.afterFirstMarker = afterFirstMarker;
            fail = session.equals("failure");
        }

        void attach(OfflineLibraryActivation activation) {
            owner = activation;
        }

        @HostAccess.Export
        public void append(String marker, boolean first) throws Exception {
            owner.requireMarkerAccess(owner.callbackLibrary(), ORDER);
            if (!Set.of("first-js", "init-js").contains(marker))
                throw new IllegalArgumentException("Unexpected JavaScript marker");
            var store = owner.datastore();
            require(await(store.getProperty(TYPE, NAMESPACE, FLAG)).asBoolean() == first,
                    "Unexpected first-initialization flag inside JavaScript");
            var previous = await(store.getProperty(TYPE, NAMESPACE, ORDER));
            await(store.setStringProperty(TYPE, NAMESPACE, ORDER,
                    previous.isUndefined() ? marker : previous.asString() + "|" + marker));
            await(store.setStringProperty(TYPE, NAMESPACE, "session", session));
            if (first) afterFirstMarker.accept(owner);
        }

        @HostAccess.Export
        public boolean fail() {
            owner.callbackLibrary();
            return fail;
        }
    }

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 4 && Set.of("fresh", "existing", "failure").contains(args[0]),
                    "Unknown callback fixture case");
            run(args[0], Path.of(args[1]), new OfflineLibraryPreparation.Identity(args[2], NAMESPACE, "1.0.0"),
                    args[3]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            int network = IsolatedNetworkGuard.offlineNetworkChecks();
            int writes = IsolatedNetworkGuard.offlineProtectedWrites();
            System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n", network, writes);
            if (network != 0 || writes != 0) exit = 1;
        }
        System.exit(exit);
    }

    private static void run(String scenario, Path archive, OfflineLibraryPreparation.Identity reviewed,
                            String assetKey) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var before = edt(campaign::toDto);
            var map = edt(() -> campaign.getZones().getFirst());
            var campaignId = campaign.getId().toString();
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var marker = new MarkerApi(scenario);
            var activation = new OfflineLibraryActivation(campaign, map, preparation, reviewed, marker);
            marker.attach(activation);
            var store = activation.datastore();
            await(store.createNamespace(TYPE, UNRELATED));
            await(store.setStringProperty(TYPE, UNRELATED, ORDER, "preserved"));
            if (scenario.equals("existing")) {
                await(store.createNamespace(TYPE, NAMESPACE));
                await(store.setBooleanProperty(TYPE, NAMESPACE, FLAG, false));
                await(store.setStringProperty(TYPE, NAMESPACE, ORDER, "prior"));
            } else {
                require(!await(store.hasPropertyNamespace(TYPE, NAMESPACE)), "Fixture namespace unexpectedly present");
            }

            try {
                rejectProfile(preparation, archive, reviewed, campaignId);
                var prepared = preparation.prepareActivationFixture(archive, reviewed, campaignId);
                require(prepared.nativeAssetKey().equals(assetKey) && prepared.storedMacros().equals(List.of("first", "init")),
                        "Unexpected reviewed library identity or inventory");
                require(!edt(() -> new LibraryManager().addOnLibraryExists(NAMESPACE)), "Unexpected active library");
                edt(() -> {
                    rejects(IllegalArgumentException.class, () -> activation.activate("wrong-campaign", reviewed));
                    rejects(IllegalArgumentException.class, () -> activation.activate(campaignId,
                            new OfflineLibraryPreparation.Identity(reviewed.sha256(), reviewed.namespace(), "2.0.0")));
                    rejects(IllegalStateException.class,
                            () -> new LibraryManager().registerControlledAddOnLibrary(prepared.library(), phase -> {}));
                    activation.activate(campaignId, reviewed);
                    rejects(IllegalStateException.class, () -> activation.activate(campaignId, reviewed));
                    return null;
                });
                var result = activation.await(Duration.ofSeconds(15));
                boolean expectFailure = scenario.equals("failure");
                require(result.prepared() && result.registered() && result.initialized() == !expectFailure,
                        "Wrong prepared/registered/initialized state " + result);
                if (expectFailure) {
                    require(result.outcome() == OfflineLibraryActivation.Outcome.FAILED
                            && result.phase().equals("onInit JavaScript") && result.failureType().equals("PolyglotException"),
                            "Unexpected callback failure " + result);
                } else {
                    require(result.outcome() == OfflineLibraryActivation.Outcome.INITIALIZED
                            && result.phase().equals("complete"), "Successful initialization not reported " + result);
                }
                edt(() -> {
                    rejects(IllegalStateException.class, () -> activation.activate(campaignId, reviewed));
                    require(new LibraryManager().getLibrary(NAMESPACE).orElse(null) == prepared.library(),
                            "Wrong native registry entry");
                    require(JSScriptEngine.hasAddOnContext(TYPE + NAMESPACE)
                            && !JSScriptEngine.hasContext(TYPE + NAMESPACE), "Wrong native script context");
                    require(new StatSheetManager().getStatSheets("Basic").stream()
                            .noneMatch(sheet -> sheet.namespace().equals(NAMESPACE)), "Unexpected registered fixture sheet");
                    return null;
                });
                var order = await(store.getProperty(TYPE, NAMESPACE, ORDER)).asString();
                String expected = switch (scenario) {
                    case "fresh" -> "first-js|first-mts|init-js|init-mts";
                    case "existing" -> "prior|init-js|init-mts";
                    default -> "first-js|first-mts|init-js";
                };
                require(order.equals(expected) && await(store.getProperty(TYPE, NAMESPACE, "session")).asString().equals(scenario)
                        && await(store.hasPropertyNamespace(TYPE, NAMESPACE))
                        && !await(store.getProperty(TYPE, NAMESPACE, FLAG)).asBoolean()
                        && await(store.getProperty(TYPE, UNRELATED, ORDER)).asString().equals("preserved"),
                        "Callback order or datastore state mismatch: " + order);
                require(edt(campaign::toDto).equals(before)
                        && edt(() -> campaign.getZones().getFirst() == map && map.getAllTokens().isEmpty()),
                        "Campaign, map or tokens changed");
                require(!AssetManager.hasAssetInMemory(prepared.library().getAssetKey())
                        && await(prepared.library().getMTScriptMacroInfo("first")).isPresent(), "Scoped asset unavailable");
                try (var files = Files.list(data)) {
                    require(files.noneMatch(file -> file.getFileName().toString().startsWith("offline-library-")),
                            "Staged archive was retained");
                }
                require(Window.getWindows().length == 0, "Unexpected display window");
                System.out.printf("PASS %s campaign=%s map=%s order=%s flag=false %s%n",
                        scenario, campaignId, map.getId(), order, result);
            } finally {
                EventQueue.invokeAndWait(preparation::close);
            }
        }
    }

    private static void rejectProfile(OfflineLibraryPreparation preparation, Path archive,
                                      OfflineLibraryPreparation.Identity reviewed, String campaignId) throws Exception {
        try {
            preparation.prepare(archive, reviewed, campaignId);
            throw new AssertionError("Ordinary preparation accepted callbacks");
        } catch (java.io.IOException denied) {
            require(denied.getMessage().equals("Unsupported offline archive entry"), "Unexpected profile rejection");
        }
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException denied) {
            if (type.isInstance(denied)) return;
            throw denied;
        }
        throw new AssertionError("Activation request was accepted");
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        EventQueue.invokeLater(task);
        return await(task);
    }

    private static <T> T await(Future<T> task) throws Exception {
        return task.get(5, TimeUnit.SECONDS);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
