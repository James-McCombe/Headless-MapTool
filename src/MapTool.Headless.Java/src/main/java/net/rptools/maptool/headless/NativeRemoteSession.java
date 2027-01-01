// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.rptools.lib.MD5Key;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibraryImporter;
import net.rptools.maptool.model.player.PlayerZoneListener;
import net.rptools.maptool.server.proto.Message;

/** Completion observer for one native application-owned remote GM connection. */
final class NativeRemoteSession {
    private final MapToolClient client;
    private final Connection connection;
    private final CompletableFuture<Void> settled = new CompletableFuture<>();
    private PlayerZoneListener zoneListener;
    private Campaign receivedCampaign;
    private Zone selectedZone;
    private boolean imagesLoaded;
    private List<NativeAddOns.Reference> advertised;
    private final Map<String, NativeAddOns.Reference> registered = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private volatile CompletableFuture<Void> libraryWork;
    private volatile boolean failed;

    NativeRemoteSession(MapToolClient client, Connection connection) {
        this.client = client;
        this.connection = connection;
        connection.addDisconnectHandler(ignored -> sessionFailed());
    }

    CompletableFuture<Void> settlement() { return settled; }

    void authenticationFailed() {
        settled.completeExceptionally(new IllegalStateException("Native authentication failed"));
    }

    void sessionFailed() {
        failed = true;
        settled.completeExceptionally(new IllegalStateException("Native remote session unavailable"));
    }

    boolean librarySettlementPendingOrFailed() {
        var work = libraryWork;
        return work != null && (!work.isDone() || work.isCompletedExceptionally());
    }

    void librariesAdvertised(List<NativeAddOns.Reference> references) {
        if (failed || MapTool.getClient() != client) return;
        advertised = references;
        if (libraryWork != null || (settled.isDone() && !settled.isCompletedExceptionally()))
            scheduleLibraries(references);
        else verify();
    }

    private void requireSession() {
        if (failed || StageOne.failure.get() != null || MapTool.getClient() != client || !connection.isAlive())
            throw new IllegalStateException("Native remote library session unavailable");
    }

    private void scheduleLibraries(List<NativeAddOns.Reference> references) {
        var previous = libraryWork == null ? CompletableFuture.<Void>completedFuture(null) : libraryWork;
        var work = previous.thenComposeAsync(ignored -> reconcileLibraries(references), EventQueue::invokeLater)
                .orTimeout(60, TimeUnit.SECONDS);
        libraryWork = work;
        work.whenCompleteAsync((ignored, failure) -> {
            if (failed || work != libraryWork) return;
            if (failure != null) {
                if (!settled.completeExceptionally(failure))
                    StageOne.fail("Native remote add-on acquisition or initialization failed");
                failed = true;
            } else verify();
        }, EventQueue::invokeLater);
    }

    private CompletableFuture<Void> reconcileLibraries(List<NativeAddOns.Reference> references) {
        requireSession();
        var dataState = NativeGameData.status();
        if (!references.isEmpty() && ("malformed".equals(dataState) || "failed".equals(dataState)))
            throw new IllegalStateException("Native add-on initialization requires valid campaign data");
        var manager = new LibraryManager();
        for (var namespace : List.copyOf(registered.keySet())) {
            if (references.stream().noneMatch(ref -> ref.namespace().equalsIgnoreCase(namespace))) {
                manager.deregisterAddOnLibrary(namespace);
                registered.remove(namespace);
            }
        }
        var completion = CompletableFuture.<Void>completedFuture(null);
        for (var reference : references) {
            if (!reference.equals(registered.get(reference.namespace())))
                completion = completion.thenComposeAsync(ignored -> loadLibrary(manager, reference), EventQueue::invokeLater);
        }
        return completion;
    }

    private CompletableFuture<Void> loadLibrary(LibraryManager manager, NativeAddOns.Reference reference) {
        requireSession();
        var key = new MD5Key(reference.assetKey());
        var available = new CompletableFuture<MD5Key>();
        AssetManager.getAssetAsynchronously(key, available::complete);
        return available.thenApplyAsync(id -> {
            requireSession();
            try {
                var asset = AssetManager.getAsset(id);
                var bytes = asset == null ? null : asset.getData();
                if (bytes == null || bytes.length == 0 || !key.equals(new MD5Key(bytes)))
                    throw new IOException("Advertised native add-on asset unavailable or invalid");
                var library = new AddOnLibraryImporter().importFromAsset(asset);
                if (!reference.namespace().equalsIgnoreCase(library.getNamespace().join())
                        || !reference.version().equals(library.getVersion().join()))
                    throw new IOException("Native add-on identity differs from the server advertisement");
                return library;
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }).thenComposeAsync(library -> manager.registerAwaitedAddOnLibrary(library, this::requireSession)
                .thenRun(() -> registered.put(reference.namespace(), reference)), EventQueue::invokeLater);
    }

    void observe(Message message) {
        if (!EventQueue.isDispatchThread() || settled.isDone() || MapTool.getClient() != client) return;
        switch (message.getMessageTypeCase()) {
            case SET_CAMPAIGN_MSG -> receivedCampaign = client.getCampaign();
            default -> { }
        }
        if (receivedCampaign != null && selectedZone == null && hasGmRoster()) {
            selectedZone = MapTool.resolveInitialZone(receivedCampaign, null, true);
            if (selectedZone == null) {
                settled.completeExceptionally(new IllegalStateException("Remote campaign has no selectable map"));
                return;
            }
            zoneListener = new PlayerZoneListener();
            NativeAdapter.selection.activateReplacement(client, selectedZone)
                    .whenComplete((ignored, failure) -> EventQueue.invokeLater(() -> {
                        if (failure != null) settled.completeExceptionally(failure);
                        else {
                            imagesLoaded = true;
                            verify();
                        }
                    }));
        }
        verify();
    }

    private boolean hasGmRoster() {
        return client.getPlayerList().stream().anyMatch(player ->
                player.getName().equals(client.getPlayer().getName()) && player.isGM());
    }

    private void verify() {
        // Desktop sends player status without a reply. Native ZoneLoaded and the
        // local roster state are its completion boundary; the server applies the
        // queued status frame asynchronously.
        if (!imagesLoaded || settled.isDone()) return;
        var player = client.getPlayer();
        var roster = client.getPlayerList().stream().filter(entry -> entry.getName().equals(player.getName()))
                .findFirst().orElse(null);
        if (StageOne.failure.get() != null || StageOne.stopping.getCount() == 0
                || MapTool.getClient() != client || MapTool.getServer() != null
                || client.getState() != MapToolClient.State.Connected || !connection.isAlive()
                || !player.isGM() || roster == null || !roster.isGM()
                || !player.getLoaded() || !roster.getLoaded()
                || !selectedZone.getId().equals(player.getZoneId())
                || !selectedZone.getId().equals(roster.getZoneId())
                || client.getCampaign() != receivedCampaign
                || receivedCampaign.getZone(selectedZone.getId()) != selectedZone
                || NativeAdapter.selection.currentZone() != selectedZone
                || Window.getWindows().length != 0 || MapTool.getFrame() != null) {
            settled.completeExceptionally(new IllegalStateException("Native remote GM state did not settle"));
        } else if (advertised != null) {
            if (libraryWork == null && !advertised.isEmpty()) scheduleLibraries(advertised);
            else if (!librarySettlementPendingOrFailed()) settled.complete(null);
        }
    }

    void close() {
        failed = true;
        if (zoneListener != null) {
            new MapToolEventBus().getMainEventBus().unregister(zoneListener);
            zoneListener = null;
        }
        settled.completeExceptionally(new IllegalStateException("Native remote session closed"));
    }
}
