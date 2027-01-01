// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import com.google.gson.Gson;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.lib.MD5Key;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.AppState;
import net.rptools.maptool.client.events.*;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.zones.TokensAdded;
import net.rptools.maptool.model.zones.ZoneAdded;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.util.ImageManager;
import net.rptools.maptool.util.PersistenceUtil;

/** Calls the internal activation boundary, then uses the production Java IPC loop for readbacks. */
public final class NativeCampaignActivationProbe {
    private static final String SENTINEL = "archive-replacement-sentinel";
    private static final GUID MAP_222 = GUID.valueOf("22B77CB4EC7A45D09BFF5F847CCBB6B9");
    private static final MD5Key SHARED = new MD5Key("c93660c09e3d3f9aff04df49a6c594b4");

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            run(Path.of(args[0]), args[1]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(exit);
    }

    private static void run(Path archive, String scenario) throws Exception {
        adapter("initializeProtocol").invoke(null);
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        var personal = new BlankPersonalSession();
        try (var logging = NativeApplication.initialize();
             var libraries = new CampaignLibraryIpc(data, OfflineLibraryIpc.authorizeApplication(
                     new String[] {"--mode", "application"}, System.getenv()));
             var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            var status = Map.of("mode", "application", "state", "ApplicationReady", "connected", false,
                    "executionReady", false, "windows", 0, "mapToolVersion", MapTool.getVersion());
            var installed = adapter("startBlankCampaign", Path.class, CampaignLibraryIpc.class, Map.class,
                    BlockingQueue.class, BlankPersonalSession.class).invoke(null, data, libraries,
                    status, new LinkedBlockingQueue<>(64), personal);
            require(installed != null, "native blank startup");
            replace(archive, scenario, data.getParent(), personal, libraries);
            if (scenario.equals("same-guid") || scenario.equals("stale-server")
                    || scenario.equals("disconnect")) {
                verifySameGuid(archive, data.getParent(), personal, libraries, scenario);
            }
            if (scenario.equals("save")) NativeCampaignSaveProbe.verify(archive, data.getParent(), personal);
            if (scenario.equals("partial") || scenario.equals("stale-server")
                    || scenario.equals("disconnect")) {
                NativeAdapter.event("activation_probe_failed", Map.of("phase", "after_installation"));
                return;
            }
            var staleIpc = scenario.equals("stale-server-ipc") ? observeStaleServer(personal) : null;
            adapter("serveApplication", Callable.class, Path.class, CampaignLibraryIpc.class,
                    Map.class, BlankPersonalSession.class).invoke(null,
                    (Callable<String>) input::readLine, data, libraries, installed, personal);
            if (staleIpc != null) require(staleIpc.get(), "IPC stale-server fault was applied");
        } finally {
            edt(() -> {
                personal.close();
                MapTool.setCampaign(null, null);
                return null;
            });
        }
    }

    private static AtomicBoolean observeStaleServer(BlankPersonalSession personal) throws Exception {
        var previousServer = MapTool.getServer().getCampaign();
        var directField = BlankPersonalSession.class.getDeclaredField("direct");
        directField.setAccessible(true);
        var direct = (DirectConnection.Pair) directField.get(personal);
        var reverted = new AtomicBoolean();
        direct.serverSide().addMessageHandler((id, bytes) -> {
            try {
                var message = Message.parseFrom(bytes);
                if (message.hasUpdatePlayerStatusMsg()
                        && message.getUpdatePlayerStatusMsg().getLoaded()
                        && reverted.compareAndSet(false, true)) {
                    MapTool.getServer().setCampaign(previousServer);
                }
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
        return reverted;
    }

    private static void verifySameGuid(Path archive, Path root, BlankPersonalSession personal,
                                       CampaignLibraryIpc libraries, String scenario) throws Exception {
        boolean staleServer = scenario.equals("stale-server");
        boolean disconnect = scenario.equals("disconnect");
        var client = MapTool.getClient();
        var server = MapTool.getServer();
        var previousClient = client.getCampaign();
        var previousServer = server.getCampaign();
        var previousZone = NativeContext.currentZone();
        try {
            edt(() -> personal.replaceCampaign(libraries, previousClient.getId(), previousClient,
                    previousZone.getId()));
            throw new AssertionError("same live object was admitted as a replacement");
        } catch (ExecutionException expected) {
            require(expected.getCause() instanceof IllegalArgumentException
                    && client.getCampaign() == previousClient && server.getCampaign() == previousServer,
                    "same live object rejected before mutation");
        }
        var previousFile = AppState.getCampaignFile();
        try {
            CampaignArchiveStartup.open(archive, personal, libraries, new GUID());
            throw new AssertionError("stale expected campaign GUID was admitted");
        } catch (CampaignArchiveStartup.Failure expected) {
            require(!expected.replacementStarted && expected.code.equals("archive_activation_failed")
                    && client.getCampaign() == previousClient && server.getCampaign() == previousServer
                    && Objects.equals(AppState.getCampaignFile(), previousFile),
                    "pre-installation rejection preserves native file association and live models");
        }
        var registry = new LibraryManager();
        var token = new Token();
        token.setName("Lib:" + SENTINEL);
        edt(() -> {
            previousZone.putToken(token);
            LibraryManager.reconcilePassiveTokens();
            return null;
        });
        require(registry.getLibrary(SENTINEL).isPresent(), "old campaign library available before reopen");
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        store.createNamespace("addon:", SENTINEL).get(5, TimeUnit.SECONDS);
        store.setStringProperty("addon:", SENTINEL, "value", "old").get(5, TimeUnit.SECONDS);
        var decoded = NativeCampaignArchiveProbe.read(archive, false);
        var next = decoded.campaign;
        require(next != previousClient && next.getId().equals(previousClient.getId()),
                "decoded campaign retains GUID but has a new object identity");
        next.getZones().forEach(zone -> zone.optimize());
        var directField = BlankPersonalSession.class.getDeclaredField("direct");
        directField.setAccessible(true);
        var direct = (DirectConnection.Pair) directField.get(personal);
        var reverted = new AtomicBoolean();
        var disconnected = new AtomicBoolean();
        if (staleServer) {
            // Fixture-only fault: native server handler runs first on this direct receive turn.
            direct.serverSide().addMessageHandler((id, bytes) -> {
                try {
                    var message = Message.parseFrom(bytes);
                    if (message.hasUpdatePlayerStatusMsg()
                            && message.getUpdatePlayerStatusMsg().getLoaded()
                            && reverted.compareAndSet(false, true)) {
                        server.setCampaign(previousServer);
                    }
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        }
        if (disconnect) {
            direct.serverSide().addMessageHandler((id, bytes) -> {
                try {
                    if (Message.parseFrom(bytes).hasSetCampaignMsg()
                            && disconnected.compareAndSet(false, true)) {
                        direct.clientSide().close();
                    }
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        }
        if (staleServer || disconnect) {
            try {
                CampaignArchiveStartup.open(archive, personal, libraries, previousClient.getId());
                throw new AssertionError("stale server object falsely settled replacement");
            } catch (CampaignArchiveStartup.Failure expected) {
                require(expected.replacementStarted && expected.code.equals("archive_activation_failed")
                        && expected.getCause() instanceof ExecutionException,
                        "post-publication File Open failure retains uncertainty evidence");
            }
            if (staleServer) {
                require(reverted.get() && client.getCampaign() != previousClient
                        && client.getCampaign().getId().equals(previousClient.getId())
                        && server.getCampaign() == previousServer
                        && archive.toRealPath().toFile().equals(AppState.getCampaignFile()),
                        "same-GUID partial replacement keeps new file association and stale server evidence");
            } else {
                require(disconnected.get() && !client.getConnection().isAlive(),
                        "native disconnect was observed after SetCampaign publication");
            }
        } else {
            var completion = edt(() -> personal.replaceCampaign(libraries, previousClient.getId(), next,
                    decoded.currentZoneId));
            completion.get(15, TimeUnit.SECONDS);
            var map = next.getZone(decoded.currentZoneId);
            require(client.getCampaign() == next && server.getCampaign() != previousServer
                    && server.getCampaign() != next && next.getId().equals(previousClient.getId())
                    && NativeContext.currentZone() == map && map != previousZone
                    && MapTool.getPlayer().getLoaded() && MapTool.getPlayer().getZoneId().equals(map.getId())
                    && MapTool.getPlayerList().getFirst().getLoaded()
                    && MapTool.getPlayerList().getFirst().getZoneId().equals(map.getId()),
                    "new client and server objects and loaded GM settled with original GUID");
            var expected = edt(() -> Campaign.fromDto(next.toDto()).toDto());
            var actual = edt(() -> server.getCampaign().toDto());
            require(HostCopyFields.differences(expected, actual).isEmpty(),
                    "same-GUID server matches native DTO adoption");
        }
        if (!disconnect) {
            require(registry.getLibrary(SENTINEL).isEmpty()
                    && !store.hasPropertyNamespace("addon:", SENTINEL).get(5, TimeUnit.SECONDS)
                    && NativeAdapter.selection.existingSelection(previousZone) == null,
                    "same-GUID replacement retired campaign-scoped resources");
        }
        Files.writeString(root.resolve("same-guid.json"), new Gson().toJson(Map.of(
                "outcome", staleServer ? "stale_server_rejected"
                        : disconnect ? "disconnect_uncertain" : "settled",
                "campaignId", client.getCampaign().getId().toString(),
                "clientObjectReplaced", client.getCampaign() != previousClient,
                "serverObjectReplaced", server.getCampaign() != previousServer,
                "sameCampaignGuid", next.getId().equals(previousClient.getId()),
                "sameSession", MapTool.getClient() == client && MapTool.getServer() == server)));
    }

    private static void replace(Path archive, String scenario, Path root, BlankPersonalSession personal,
                                CampaignLibraryIpc libraries) throws Exception {
        var old = MapTool.getCampaign();
        var oldMap = NativeContext.currentZone();
        var server = MapTool.getServer();
        var client = MapTool.getClient();
        var player = MapTool.getPlayer();
        var registry = new LibraryManager();
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        boolean reopen = scenario.equals("reopen");
        if (!reopen) {
            edt(() -> {
                var token = new Token();
                token.setName("Lib:" + SENTINEL);
                oldMap.putToken(token);
                LibraryManager.reconcilePassiveTokens();
                NativeContext.selection(oldMap);
                return null;
            });
            require(registry.getLibrary(SENTINEL).isPresent(), "old passive library present");
            store.createNamespace("addon:", SENTINEL).get(5, TimeUnit.SECONDS);
            store.setStringProperty("addon:", SENTINEL, "value", "old").get(5, TimeUnit.SECONDS);
        }
        var builtIn = registry.getLibrary("net.rptools.simpleStatSheet").orElseThrow();
        var sharedImage = ImageManager.getImageAndWait(SHARED);

        if (reopen) {
            NativeCampaignReopenProbe.verifyBeforeActivation(archive, root);
        } else {
            require("malformed_container".equals(NativeCampaignArchiveProbe.rejection(root.resolve("malformed.input")))
                    && "unsupported_version".equals(NativeCampaignArchiveProbe.rejection(root.resolve("unsupported.input"))),
                    "invalid archives rejected by the decoder before replacement");
            CampaignPreflight.validateArchive(archive, false);
        }
        var decoded = NativeCampaignArchiveProbe.read(archive, false);
        var next = decoded.campaign;
        require(MapTool.resolveInitialZone(next, new GUID(), true) == next.getZones().getFirst(),
                "unknown saved map without landing map falls back to first Desktop-eligible map");
        if (!reopen) {
            try {
                edt(() -> personal.replaceCampaign(libraries, old.getId(), next, decoded.currentZoneId));
                throw new AssertionError("missing assets were admitted");
            } catch (ExecutionException expected) {
                require(expected.getCause() instanceof IllegalArgumentException, "pre-publication asset rejection");
            }
            require(MapTool.getCampaign() == old && NativeContext.currentZone() == oldMap
                    && registry.getLibrary(SENTINEL).isPresent()
                    && "old".equals(store.getProperty("addon:", SENTINEL, "value").get().asString()),
                    "pre-publication rejections preserve the live campaign and resources");
        }

        // Native desktop preparation, with no registration, datastore import or callback stage.
        try (var packed = new PackedFile(archive.toFile())) {
            var loadAssets = PersistenceUtil.class.getDeclaredMethod("loadAssets", Collection.class, PackedFile.class);
            loadAssets.setAccessible(true);
            loadAssets.invoke(null, decoded.assetMap.keySet(), packed);
        }
        next.getZones().forEach(zone -> zone.optimize());
        require(decoded.assetMap.keySet().stream().allMatch(AssetManager::hasAssetInMemory), "ten local archive assets");
        var expected = next.toDto();
        var events = new ArrayList<String>();
        var frames = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        boolean partial = scenario.equals("partial");
        var map = next.getZone(scenario.equals("fallback") ? MAP_222 : decoded.currentZoneId);
        var wrongMap = next.getZone(MAP_222);
        if (scenario.equals("fallback")) {
            next.setLandingMapId(MAP_222);
            expected = next.toDto();
        }
        var observed = new ActivationEvents(events, partial ? () -> NativeContext.switchMap(wrongMap) : null);
        var bus = new MapToolEventBus().getMainEventBus();
        bus.register(observed);
        var directField = BlankPersonalSession.class.getDeclaredField("direct");
        directField.setAccessible(true);
        var direct = (DirectConnection.Pair) directField.get(personal);
        var serverHandled = new CompletableFuture<Void>();
        var loadingHandled = new CompletableFuture<Void>();
        var sent = new AtomicReference<CampaignDto>();
        direct.serverSide().addMessageHandler((id, bytes) -> {
            try {
                var message = Message.parseFrom(bytes);
                if (message.hasSetCampaignMsg()) {
                    sent.set(message.getSetCampaignMsg().getCampaign());
                    EventQueue.invokeLater(() -> serverHandled.complete(null));
                }
                frames.add(message.hasUpdatePlayerStatusMsg()
                        ? "player-loaded:" + message.getUpdatePlayerStatusMsg().getLoaded()
                        : message.getMessageTypeCase().name());
                if (message.hasUpdatePlayerStatusMsg() && !message.getUpdatePlayerStatusMsg().getLoaded()) {
                    loadingHandled.complete(null);
                }
            } catch (Exception failure) {
                serverHandled.completeExceptionally(failure);
            }
        });
        var completion = edt(() -> personal.replaceCampaign(libraries, old.getId(), next,
                scenario.equals("fallback") ? new GUID() : decoded.currentZoneId));
        try {
            completion.get(15, TimeUnit.SECONDS);
            require(!partial, "changed selected map must fail activation");
        } catch (ExecutionException failure) {
            require(partial && failure.getCause() instanceof IllegalStateException,
                    "unexpected activation failure " + failure.getCause());
        }
        serverHandled.get(5, TimeUnit.SECONDS);
        loadingHandled.get(5, TimeUnit.SECONDS);
        bus.unregister(observed);
        require(MapTool.getClient() == client && MapTool.getServer() == server && MapTool.getPlayer() == player
                && client.getConnection().isAlive() && player.isGM(), "same authenticated personal session");
        require(MapTool.getCampaign() == next && next.getZone(oldMap.getId()) == null
                && server.getCampaign().getZone(oldMap.getId()) == null, "replacement without merge or rollback");
        var currentServer = edt(() -> server.getCampaign().toDto());
        require(HostCopyFields.differences(expected, sent.get()).isEmpty(), "native send retained client model");
        require(HostCopyFields.differences(expected, edt(next::toDto)).isEmpty(), "client activation retained decoded model");
        var nativeRoundTrip = edt(() -> Campaign.fromDto(sent.get()).toDto());
        var differences = HostCopyFields.differences(nativeRoundTrip, currentServer);
        require(differences.isEmpty(), "server differs from native campaign receipt " + differences);
        require(HostCopyFields.tokenIds(currentServer).equals(HostCopyFields.tokenIds(expected))
                && currentServer.getId().equals(expected.getId())
                && currentServer.getProperties().equals(expected.getProperties()), "campaign, maps, tokens and properties");
        for (var clientZone : next.getZones()) {
            var serverZone = server.getCampaign().getZone(clientZone.getId());
            require(clientZone.getExposedArea().equals(serverZone.getExposedArea())
                    && clientZone.getExposedAreaMetaData().keySet().equals(serverZone.getExposedAreaMetaData().keySet()),
                    "global fog geometry and exposure GUIDs");
            for (var entry : clientZone.getExposedAreaMetaData().entrySet()) {
                var before = entry.getValue().getExposedAreaHistory();
                var after = serverZone.getExposedAreaMetaData().get(entry.getKey()).getExposedAreaHistory();
                require(before.isEmpty() == after.isEmpty(), "individual fog history retained");
            }
        }
        require(registry.getLibrary(SENTINEL).isEmpty()
                && registry.getLibrary("net.rptools.simpleStatSheet").orElseThrow() == builtIn
                && !store.hasPropertyNamespace("addon:", SENTINEL).get(5, TimeUnit.SECONDS)
                && NativeAdapter.selection.existingSelection(oldMap) == null
                && ImageManager.getImage(SHARED) == sharedImage, "old resources retire; shared image and built-in remain");
        if (!partial) {
            require(NativeContext.currentZone() == map && player.getZoneId().equals(map.getId())
                    && player.getLoaded() && MapTool.getPlayerList().getFirst().getLoaded()
                    && MapTool.getPlayerList().getFirst().getZoneId().equals(map.getId()),
                    "native map and local player roster settled");
            require(map.getAllAssetIds().stream().map(ImageManager::getImage)
                    .noneMatch(image -> image == ImageManager.BROKEN_IMAGE
                            || image == ImageManager.TRANSFERING_IMAGE), "native image loading settled");
        }
        require(events.equals(partial ? List.of("zone-added", "tokens-added", "zone-added", "tokens-added",
                        "loading", "deactivated", "activated")
                        : List.of("zone-added", "tokens-added", "zone-added", "tokens-added",
                        "loading", "deactivated", "activated", "loaded")), "native EDT event order " + events);
        require(List.copyOf(frames).equals(partial ? List.of("SET_CAMPAIGN_MSG", "player-loaded:false")
                : List.of("SET_CAMPAIGN_MSG", "player-loaded:false", "player-loaded:true")), "native server order " + frames);
        require(IsolatedNetworkGuard.offlineNetworkChecks() == 0
                && IsolatedNetworkGuard.offlineProtectedWrites() == 0, "guard counters");
        if (reopen) NativeCampaignReopenProbe.verifyAfterActivation(archive, root, direct);
        Files.writeString(root.resolve("activation.json"), new Gson().toJson(Map.of(
                "outcome", partial ? "failed_after_installation" : "settled", "events", events, "frames", frames,
                "campaignId", next.getId().toString(), "mapId", NativeContext.currentZone().getId().toString(),
                "expectedMap", map.getId().toString(), "oldCampaignId", old.getId().toString())));
    }

    public record ActivationEvents(List<String> events, Runnable interfere) {
        private void record(String event) {
            require(EventQueue.isDispatchThread(), "campaign event published on EDT");
            events.add(event);
        }
        @Subscribe public void added(ZoneAdded event) { record("zone-added"); }
        @Subscribe public void tokens(TokensAdded event) { record("tokens-added"); }
        @Subscribe public void loading(ZoneLoading event) { record("loading"); }
        @Subscribe public void deactivated(ZoneDeactivated event) { record("deactivated"); }
        @Subscribe public void activated(ZoneActivated event) {
            record("activated");
            if (interfere != null) EventQueue.invokeLater(interfere);
        }
        @Subscribe public void loaded(ZoneLoaded event) { record("loaded"); }
    }

    static Method adapter(String name, Class<?>... types) throws Exception {
        var method = NativeAdapter.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    static <T> T edt(Callable<T> call) throws Exception {
        var task = new FutureTask<>(call);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static void require(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }
}
