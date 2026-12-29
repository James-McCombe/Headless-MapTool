// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.gamedata.MemoryDataStore;
import net.rptools.maptool.model.gamedata.OfflineProbeDataStore;
import net.rptools.maptool.server.proto.CampaignDto;

/** Test-only owner of one native campaign, prepared archive and local datastore. */
public final class OfflineLibraryPrerequisitesProbe {
    private static final String TYPE = "addon:";
    private static final String NAMESPACE = "org.headless.preparation";
    private static final String CONTROL_NAMESPACE = "org.headless.prerequisite-control";
    private static final String SHARED_KEY = "session-marker";
    private static final String MACRO = "[r: \"headless-preparation-marker\"]\n";
    private static final String ARCHIVE_KEY = "7e082385d9de6358d65128705e39244b";

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 2 && Set.of("alpha", "beta").contains(args[1]), "Unknown test session");
            try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                require("start".equals(input.readLine()), "Expected start");
                runSession(Path.of(args[0]), args[1], input);
            }
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            int network = IsolatedNetworkGuard.offlineNetworkChecks();
            int writes = IsolatedNetworkGuard.offlineProtectedWrites();
            System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n", network, writes);
            require(network == 0 && writes == 0, "Unexpected guarded I/O");
            System.out.println("STOPPED " + args[1]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(exit);
    }

    private static void runSession(Path archive, String marker, BufferedReader input) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var campaign = OfflineBootstrap.createCampaign(data);
            var initialCampaign = edt(campaign::toDto);
            var map = edt(() -> campaign.getZones().getFirst());
            var campaignId = campaign.getId().toString();
            var identity = new OfflineLibraryPreparation.Identity(
                    "7DAF9302401D02C50DB07EA5954570E043DDB7CECE0595F103C93DFF3981747A",
                    NAMESPACE, "1.0.0");
            var preparation = new OfflineLibraryPreparation(campaign, data);
            var store = OfflineProbeDataStore.create();
            var peer = marker.equals("alpha") ? "beta" : "alpha";
            OfflineLibraryPreparation.Prepared prepared;
            try {
                prepared = preparation.prepare(archive, identity, campaignId);
                require(prepared.campaignId().equals(campaignId) && prepared.identity().equals(identity)
                        && prepared.state().equals("prepared"), "Wrong prepared campaign or identity");
                require(!await(store.hasPropertyNamespace(TYPE, NAMESPACE)), "Local namespace already exists");
                require(await(store.getProperty(TYPE, NAMESPACE, SHARED_KEY)).isUndefined(), "Local store not empty");
                await(store.createNamespace(TYPE, NAMESPACE));
                await(store.createNamespace(TYPE, CONTROL_NAMESPACE));
                await(store.setStringProperty(TYPE, NAMESPACE, SHARED_KEY, marker + "-initial"));
                await(store.setStringProperty(TYPE, NAMESPACE, SHARED_KEY, marker));
                await(store.setBooleanProperty(TYPE, NAMESPACE, marker + "-only", true));
                await(store.setStringProperty(TYPE, CONTROL_NAMESPACE, SHARED_KEY, "control"));

                checkStore(store, marker, peer);
                checkAssets(prepared);
                System.out.printf("READY %s %s %s %s %s%n",
                        marker, campaignId, map.getId(), prepared.nativeAssetKey(), prepared.identity().namespace());
                String command;
                while ("check".equals(command = input.readLine())) {
                    checkStore(store, marker, peer);
                    checkAssets(prepared);
                    require(edt(preparation::current) == prepared, "Prepared state changed");
                    require(campaignUnchanged(campaign, map, initialCampaign), "Campaign or map state changed");
                    System.out.println("CHECKED " + marker);
                }
                require("stop".equals(command), "Expected clean supervisor shutdown");
            } finally {
                EventQueue.invokeAndWait(preparation::close);
            }
            require(edt(preparation::current) == null, "Prepared state survived close");
            require(await(prepared.library().getMTScriptMacroInfo("probe")
                    .handle((macro, error) -> error != null || macro.isEmpty())), "Scoped macro asset survived close");
            require(campaignUnchanged(campaign, map, initialCampaign), "Campaign or map changed at shutdown");
            try (var files = Files.list(data)) {
                require(files.noneMatch(file -> file.getFileName().toString().startsWith("offline-library-")),
                        "Staged archive was retained");
            }
            require(Window.getWindows().length == 0, "Unexpected window");
        }
    }

    private static boolean campaignUnchanged(Campaign campaign, Zone map, CampaignDto before) throws Exception {
        return edt(() -> campaign.toDto().equals(before) && campaign.getZones().size() == 1
                && campaign.getZones().getFirst() == map && map.getAllTokens().isEmpty());
    }

    private static void checkStore(MemoryDataStore store, String marker, String peer) throws Exception {
        require(await(store.getPropertyNamespaces(TYPE)).equals(Set.of(NAMESPACE, CONTROL_NAMESPACE)),
                "Unexpected local namespaces");
        require(await(store.getProperty(TYPE, NAMESPACE, SHARED_KEY)).asString().equals(marker)
                && await(store.getProperty(TYPE, NAMESPACE, marker + "-only")).asBoolean()
                && await(store.getProperty(TYPE, NAMESPACE, peer + "-only")).isUndefined()
                && await(store.getProperty(TYPE, CONTROL_NAMESPACE, SHARED_KEY)).asString().equals("control"),
                "Local native values or namespace isolation changed");
    }

    private static void checkAssets(OfflineLibraryPreparation.Prepared prepared) throws Exception {
        var library = prepared.library();
        var macro = await(library.getMTScriptMacroInfo("probe")).orElseThrow();
        require(prepared.nativeAssetKey().equals(ARCHIVE_KEY) && library.getAssetKey().toString().equals(ARCHIVE_KEY)
                && prepared.storedMacros().equals(List.of("probe"))
                && macro.macro().equals(MACRO) && !macro.autoExecute(), "Wrong native archive or stored macro");
        require(!AssetManager.hasAssetInMemory(library.getAssetKey())
                && !AssetManager.hasAssetInMemory(new MD5Key(MACRO.getBytes(StandardCharsets.UTF_8))),
                "Prepared assets escaped scoped lookup");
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
