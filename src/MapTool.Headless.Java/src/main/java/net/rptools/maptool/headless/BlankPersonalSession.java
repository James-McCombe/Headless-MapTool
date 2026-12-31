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
import net.rptools.maptool.model.Zone;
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
    private MessageHandler statusObserver;
    private PlayerZoneListener zoneListener;

    void start(Campaign campaign, Zone zone) throws StartupFailure {
        try {
            MapTool.startHeadlessPersonalServer(campaign, this::observeConnection);
            var client = MapTool.getClient();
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
        var player = MapTool.getPlayer();
        if (Window.getWindows().length != 0 || disconnected.isCompletedExceptionally()
                || !hasLocalRoster() || !onLoadedMap(player, zone)
                || !onLoadedMap(MapTool.getPlayerList().getFirst(), zone)) {
            throw new StartupFailure("personal_player_zone_failed", new IllegalStateException(
                    "Local player and roster must both be on the loaded startup map"));
        }
        direct.serverSide().removeMessageHandler(statusObserver);
        statusObserver = null;
    }

    private static boolean onLoadedMap(Player player, Zone zone) {
        return zone.getId().equals(player.getZoneId()) && player.getLoaded();
    }

    void stopWaiting() {
        stopped.complete(null);
    }

    void close() {
        if (zoneListener != null) {
            new MapToolEventBus().getMainEventBus().unregister(zoneListener);
            zoneListener = null;
        }
        if (statusObserver != null) {
            direct.serverSide().removeMessageHandler(statusObserver);
            statusObserver = null;
        }
        MapTool.closeHeadlessPersonalServer();
    }

    static final class StartupFailure extends Exception {
        final String code;

        StartupFailure(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }
    }
}
