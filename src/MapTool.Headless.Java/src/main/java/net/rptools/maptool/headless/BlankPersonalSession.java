// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.util.concurrent.Uninterruptibles;
import com.google.protobuf.InvalidProtocolBufferException;
import java.awt.EventQueue;
import java.awt.Window;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.campaign.CampaignManager;
import net.rptools.maptool.model.player.PersonalServerPlayerDatabase;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.player.PlayerZoneListener;
import net.rptools.maptool.server.MapToolServer;
import net.rptools.maptool.server.proto.Message;

/** Observes native admission and player-map settlement for the automatic startup. */
final class BlankPersonalSession {
    private final CompletableFuture<Void> roster = new CompletableFuture<>();
    private final CompletableFuture<Void> loading = new CompletableFuture<>();
    private final CompletableFuture<Void> loaded = new CompletableFuture<>();
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private final CompletableFuture<Void> disconnected = new CompletableFuture<>();
    private DirectConnection.Pair direct;
    private MapToolClient sessionClient;
    private MessageHandler statusObserver;
    private PlayerZoneListener zoneListener;
    private CompletableFuture<Void> replacement;

    void start(Campaign campaign, Zone zone) throws StartupFailure {
        try {
            MapTool.startHeadlessPersonalServer(campaign, this::observeConnection);
            var client = MapTool.getClient();
            sessionClient = client;
            var server = MapTool.getServer();
            var player = client.getPlayer();
            if (server.getState() != MapToolServer.State.Started || !server.isPersonalServer()
                    || server.getPort() != -1 || !server.getCampaign().getId().equals(campaign.getId())
                    || server.getCampaign().getZone(zone.getId()) == null
                    || client.getState() != MapToolClient.State.Connected || !client.getConnection().isAlive()
                    || client.getCampaign() != campaign || !player.isGM() || player.getEffectiveRole() != Player.Role.GM
                    || !AppPreferences.defaultUserName.get().equals(player.getName())
                    || !(server.getPlayerDatabase() instanceof PersonalServerPlayerDatabase database)
                    || database.getPlayer() != player || !server.isPlayerConnected(player.getName())
                    || MapTool.serverCommand() == null) {
                throw new IllegalStateException("Native server did not adopt the local GM");
            }

            // Register after the server's native handler. Its direct receive turn must apply
            // loading before the EDT can publish loaded for the shared LocalPlayer.
            statusObserver = (id, bytes) -> {
                try {
                    var message = Message.parseFrom(bytes);
                    if (!message.hasUpdatePlayerStatusMsg()) return;
                    var status = message.getUpdatePlayerStatusMsg();
                    var settled = status.getLoaded() ? loaded : loading;
                    if (zone.getId().toString().equals(status.getZoneGuid())
                            && player.getName().equals(status.getPlayer())
                            && zone.getId().equals(player.getZoneId()) && player.getLoaded() == status.getLoaded()) {
                        settled.complete(null);
                    } else {
                        settled.completeExceptionally(new IllegalStateException("Native player map update did not settle"));
                    }
                } catch (InvalidProtocolBufferException failure) {
                    loading.completeExceptionally(failure);
                    loaded.completeExceptionally(failure);
                }
            };
            direct.serverSide().addMessageHandler(statusObserver);
            zoneListener = new PlayerZoneListener();
        } catch (Exception | LinkageError failure) {
            throw new StartupFailure("personal_session_start_failed", failure);
        }
    }

    private void observeConnection(DirectConnection.Pair pair) {
        direct = pair;
        pair.clientSide().addDisconnectHandler(connection -> disconnected.completeExceptionally(
                new IllegalStateException("Native personal connection closed during startup")));
        pair.clientSide().addMessageHandler((id, bytes) -> {
            if (roster.isDone()) return;
            try {
                if (Message.parseFrom(bytes).hasPlayerConnectedMsg()) {
                    // ClientMessageHandler has already queued application of this frame on the EDT.
                    EventQueue.invokeLater(() -> {
                        if (roster.isDone() || stopped.isDone()) return;
                        if (StageOne.failure.get() == null && hasLocalRoster())
                            roster.complete(null);
                        else
                            roster.completeExceptionally(new IllegalStateException("Native local GM roster did not settle"));
                    });
                }
            } catch (InvalidProtocolBufferException failure) {
                roster.completeExceptionally(failure);
            }
        });
    }

    private boolean hasLocalRoster() {
        var client = MapTool.getClient();
        if (client == null || !client.getConnection().isAlive()) return false;
        var players = client.getPlayerList();
        return players.size() == 1 && players.getFirst().equals(client.getPlayer()) && players.getFirst().isGM()
                && MapTool.getServer().getPlayerDatabase().isPlayerConnected(client.getPlayer().getName());
    }

    void awaitRoster() throws StartupFailure {
        await(roster, "personal_roster_failed");
    }

    void awaitZone(boolean complete) throws StartupFailure {
        await(complete ? loaded : loading, "personal_player_zone_failed");
    }

    private void await(CompletableFuture<Void> transition, String reason) throws StartupFailure {
        try {
            Uninterruptibles.getUninterruptibly(
                    CompletableFuture.anyOf(transition, stopped, disconnected));
        } catch (ExecutionException failure) {
            throw new StartupFailure(reason, failure.getCause());
        }
    }

    void verifyLoaded(Zone zone) throws StartupFailure {
        requireLoaded(zone);
        direct.serverSide().removeMessageHandler(statusObserver);
        statusObserver = null;
    }

    private void requireLoaded(Zone zone) throws StartupFailure {
        var player = MapTool.getPlayer();
        if (Window.getWindows().length != 0 || disconnected.isCompletedExceptionally()
                || !hasLocalRoster() || !onLoadedMap(player, zone)
                || !onLoadedMap(MapTool.getPlayerList().getFirst(), zone)) {
            throw new StartupFailure("personal_player_zone_failed", new IllegalStateException(
                    "Local player and roster must both be on the loaded startup map"));
        }
    }

    /**
     * Replace the campaign of this personal GM session through the native publication boundary.
     * The caller provisions the archive assets and holds native operation admission until
     * the returned completion settles. This is not an IPC operation.
     */
    CompletableFuture<Void> replaceCampaign(CampaignLibraryIpc libraries, GUID expectedCampaignId,
                                            Campaign next, GUID savedZoneId) {
        return replaceCampaign(libraries, expectedCampaignId, next, savedZoneId, false);
    }

    CompletableFuture<Void> replaceCampaign(CampaignLibraryIpc libraries, GUID expectedCampaignId,
                                            Campaign next, GUID savedZoneId, boolean nativeArchiveLoaded) {
        var client = MapTool.getClient();
        var server = MapTool.getServer();
        if (!EventQueue.isDispatchThread() || StageOne.failure.get() != null
                || direct == null || replacement != null || zoneListener == null
                || client == null || client != sessionClient
                || !client.getConnection().isAlive() || server == null || !server.isPersonalServer()
                || !hasLocalRoster() || !MapTool.getPlayer().getLoaded()
                || !client.getCampaign().getId().equals(expectedCampaignId)
                || libraries.registrationBusy()) {
            throw new IllegalStateException("Campaign replacement requires the settled personal GM session on the EDT");
        }
        if (next == client.getCampaign() || !nativeArchiveLoaded && (!next.getRemoteRepositoryList().isEmpty()
                || next.getZones().stream().flatMap(zone -> zone.getAllTokens().stream())
                        .anyMatch(token -> token.getName().regionMatches(true, 0, "Lib:", 0, 4)))) {
            throw new IllegalArgumentException("Expected a new callback-free local campaign object");
        }
        var zone = MapTool.resolveInitialZone(next, savedZoneId, true);
        if (zone == null)
            throw new IllegalArgumentException("Replacement campaign requires a map");
        if (!nativeArchiveLoaded && next.getAllAssetIds().stream().anyMatch(id -> {
            var asset = id != null && AssetManager.hasAssetInMemory(id) ? AssetManager.getAsset(id) : null;
            return asset == null || asset.getData() == null || asset.getData().length == 0;
        })) {
            throw new IllegalArgumentException("Reviewed replacement requires all referenced assets locally");
        }

        var received = new CompletableFuture<Void>();
        var result = new CompletableFuture<Void>();
        var previousServerCampaign = server.getCampaign();
        String playerName = client.getPlayer().getName();
        MessageHandler observer = (id, bytes) -> {
            try {
                var message = Message.parseFrom(bytes);
                if (!message.hasUpdatePlayerStatusMsg()) return;
                var status = message.getUpdatePlayerStatusMsg();
                if (status.getLoaded() && playerName.equals(status.getPlayer())
                        && zone.getId().toString().equals(status.getZoneGuid())) {
                    // The native handler has applied the loaded status on this receive turn.
                    // The preceding SetCampaign had already queued server adoption on the EDT.
                    EventQueue.invokeLater(() -> received.complete(null));
                }
            } catch (InvalidProtocolBufferException failure) {
                EventQueue.invokeLater(() -> received.completeExceptionally(failure));
            }
        };
        replacement = result;
        direct.serverSide().addMessageHandler(observer);
        result.whenComplete((ignored, failure) -> {
            direct.serverSide().removeMessageHandler(observer);
            replacement = null;
        });
        try {
            if (!nativeArchiveLoaded) {
                libraries.invalidate();
                new CampaignManager().clearCampaignData();
            }
            MapTool.serverCommand().setCampaign(next);
            MapTool.installHeadlessPersonalCampaign(next);
            var images = NativeAdapter.selection.activateReplacement(client, zone);
            if (nativeArchiveLoaded)
                net.rptools.maptool.client.functions.UserDefinedMacroFunctions.getInstance()
                        .handleCampaignLoadMacroEvent();
            CompletableFuture.anyOf(images.thenCompose(ignored -> received), disconnected)
                    .whenCompleteAsync((ignored, failure) -> {
                        if (result.isDone()) return;
                        if (failure != null) {
                            result.completeExceptionally(failure);
                            return;
                        }
                        try {
                            requireLoaded(zone);
                            if (MapTool.getServer() != server || client.getCampaign() != next
                                    || server.getCampaign() == previousServerCampaign
                                    || !server.getCampaign().getId().equals(next.getId())
                                    || server.getCampaign().getZone(zone.getId()) == null
                                    || NativeContext.currentZone() != zone) {
                                throw new IllegalStateException("Personal campaign replacement did not settle");
                            }
                            NativeAdapter.event("campaign_changed", NativeAdapter.campaign(client));
                            result.complete(null);
                        } catch (Exception failureToSettle) {
                            result.completeExceptionally(failureToSettle);
                        }
                    }, EventQueue::invokeLater);
        } catch (RuntimeException | LinkageError failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }

    private static boolean onLoadedMap(Player player, Zone zone) {
        return zone.getId().equals(player.getZoneId()) && player.getLoaded();
    }

    boolean awaitStartupReplacement(CompletableFuture<Void> transition) throws ExecutionException {
        Uninterruptibles.getUninterruptibly(CompletableFuture.anyOf(transition, stopped));
        return !stopped.isDone();
    }

    void stopWaiting() {
        stopped.complete(null);
    }

    void close() {
        if (replacement != null) replacement.completeExceptionally(new IllegalStateException("Personal session closed"));
        if (zoneListener != null) {
            new MapToolEventBus().getMainEventBus().unregister(zoneListener);
            zoneListener = null;
        }
        if (statusObserver != null) {
            direct.serverSide().removeMessageHandler(statusObserver);
            statusObserver = null;
        }
        if (sessionClient != null) MapTool.closeHeadlessPersonalServer();
        sessionClient = null;
    }

    static final class StartupFailure extends Exception {
        final String code;

        StartupFailure(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }
    }
}
