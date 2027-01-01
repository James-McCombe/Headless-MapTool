// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.client.ui.zone.FogUtil;
import net.rptools.maptool.client.walker.ZoneWalker;
import net.rptools.maptool.client.walker.astar.WaypointFixtureWalker;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.zones.TokensChanged;
import com.google.common.eventbus.Subscribe;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.Message;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeMovementCommitTests {
    private final AtomicReference<DirectConnection.Pair> connection = new AtomicReference<>();
    private final LinkedBlockingQueue<Message> packets = new LinkedBlockingQueue<>();
    private Zone zone;
    private Token actor;
    private boolean disconnectOnRestore;
    private boolean disconnectedBeforeRestore;
    private boolean changeHandlerOnAttempt;
    private boolean changedHandlerOnAttempt;
    private final List<Integer> appliedPositions = new ArrayList<>();

    @Subscribe
    public void tokenChanged(TokensChanged event) {
        if (changeHandlerOnAttempt && event.zone() == MapTool.getCampaign().getZone(zone.getId())
                && event.tokens().stream().anyMatch(token -> token.getId().equals(actor.getId())
                        && token.getX() == 400 && token.getLastPath() != null)) {
            changeHandlerOnAttempt = false;
            var library = event.zone().resolveToken("Lib:movement-commit-fixture");
            var button = library.getMacro("onTokenMove", false);
            button.setCommand("[h: setProperty('MovementCommitWitness','unapproved')][h: tokens.denyMove=1]");
            library.saveMacro(button);
            changedHandlerOnAttempt = true;
        }
        if (disconnectOnRestore && event.zone() == MapTool.getCampaign().getZone(zone.getId())
                && event.tokens().stream().anyMatch(token -> token.getId().equals(actor.getId())
                        && token.getX() == 0 && token.getLastPath() == null)) {
            disconnectOnRestore = false;
            disconnectedBeforeRestore = true;
            connection.get().clientSide().close();
        }
        if (event.zone() == MapTool.getServer().getCampaign().getZone(zone.getId())) {
            for (var token : event.tokens()) {
                if (token.getId().equals(actor.getId())) appliedPositions.add(token.getX());
            }
        }
    }

    public static void main(String[] args) {
        var fixture = new NativeMovementCommitTests();
        int exit = 1;
        try {
            try {
                if (args.length == 0) fixture.run();
                else if ("waypoints".equals(args[0])) fixture.waypoints();
                else if (args[0].startsWith("final-")) fixture.finalExposure("final-waypoints".equals(args[0]));
                else fixture.controlled(args[0]);
            } finally {
                EventQueue.invokeAndWait(MapTool::closeHeadlessPersonalServer);
            }
            require(MapTool.getClient() == null && MapTool.getServer() == null
                    && !fixture.connection.get().clientSide().isAlive(), "owned session shut down");
            System.out.println("PASS native movement commit and veto in personal GM session");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private void setup() throws Exception {
        setup(false);
    }

    private void setup(boolean waypointFog) throws Exception {
        setup(waypointFog, false);
    }

    private void setup(boolean waypointFog, boolean waypointOnly) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        EventQueue.invokeAndWait(() -> {
            MapTool.initializeHeadlessApplication();
            var campaign = new Campaign();
            zone = new Zone();
            zone.setGrid(new SquareGrid());
            zone.getGrid().setSize(50);
            zone.setName("Movement commit fixture");
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            zone.setVisible(true);
            zone.setHasFog(waypointFog);
            if (waypointFog) zone.setWaypointExposureToggle(waypointOnly);
            zone.setUnitsPerCell(5);
            if (waypointFog) {
                zone.setVisionType(Zone.VisionType.DAY);
                var properties = campaign.getCampaignProperties();
                var sights = new Sights();
                sights.add(new SightType("Waypoint circle", 10, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
                properties.setSightTypes(sights);
                campaign.replaceCampaignProperties(properties);
            }
            campaign.putZone(zone);
            MapTool.installDetachedStartupCampaign(campaign);
            try {
                MapTool.startHeadlessPersonalServer(campaign, connection::set);
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot start the personal GM fixture", failure);
            }
            NativeAdapter.selection.reconcile(MapTool.getClient());
            NativeContext.switchMap(zone);
            connection.get().serverSide().addMessageHandler((id, bytes) -> {
                try {
                    packets.add(Message.parseFrom(bytes));
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
            actor = NativeSpatialTests.token(zone, "Medium", 0, 0);
            actor.setVisible(true);
            if (waypointFog) {
                actor.setHasSight(true);
                actor.setSightType("Waypoint circle");
                actor.setOwnedByAll(false);
                actor.addOwner(MapTool.getPlayer().getName());
            }
            MapTool.serverCommand().putToken(zone.getId(), actor);
        });
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
    }

    private void waypoints() throws Exception {
        setup(true);
        var marker = new Area(new Rectangle(1800, 0, 10, 10));
        var otherHistory = new Area(new Rectangle(1900, 0, 10, 10));
        var otherId = new AtomicReference<GUID>();
        var first = new CellPoint(5, 0);
        var second = new CellPoint(10, 0);
        var last = new CellPoint(15, 0);
        var refreshed = new AtomicReference<CompletableFuture<NativeMutationRefresh.Snapshot>>();
        EventQueue.invokeAndWait(() -> {
            var blind = NativeSpatialTests.token(zone, "Medium", 0, 0);
            blind.setOwnedByAll(false);
            blind.setHasSight(false);
            blind.setType(Token.Type.NPC);
            MapTool.serverCommand().putToken(zone.getId(), blind);
            otherId.set(blind.getExposedAreaGUID());
            zone.getExposedArea().add(new Area(marker));
            MapTool.serverCommand().setFoW(zone.getId(), marker, Set.of());
            seedHistory(actor.getExposedAreaGUID(), marker);
            seedHistory(otherId.get(), otherHistory);
            var selected = Set.of(actor.getId(), blind.getId());
            verifyWaypointSelection(actor, blind, selected);
            AppPreferences.autoRevealVisionOnGMMovement.set(false);
            exposeWaypoint(selected, first);
            require(!history(zone, actor.getExposedAreaGUID()).contains(275, 25),
                    "personal preference disabled, even with native auto-reveal enabled");
            AppPreferences.autoRevealVisionOnGMMovement.set(true);
            try (var path = WaypointFixtureWalker.create(zone, actor)) {
                path.setWaypoints(new CellPoint(0, 0), new CellPoint(0, 0));
                toggleWaypoint(path, selected, first, true);
                toggleWaypoint(path, selected, second, true);
                toggleWaypoint(path, selected, first, false);
                require(zone.getExposedArea().equals(marker), "daytime personal reveal is individual");
            }
            require(actor.getX() == 0 && actor.getY() == 0 && actor.getLastPath() == null,
                    "cancelling the preview has no token publication or path history");
            MapTool.getClient().setServerPolicy(MapTool.getServer().getPolicy());

            var library = new Token();
            library.setName("Lib:waypoint-veto-fixture");
            library.setOwnedByAll(false);
            library.addOwner(MapTool.getPlayer().getName());
            var button = new MacroButtonProperties(1);
            button.setLabel("onTokenMove");
            button.setCommand("[h: tokens.denyMove=1]");
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
            MapTool.serverCommand().putToken(zone.getId(), library);
            LibraryManager.reconcilePassiveTokens();
            require(new LibraryManager().getLegacyEventTargets("onTokenMove").join().size() == 1,
                    "native waypoint fixture veto is registered");

            try (var vetoPath = WaypointFixtureWalker.create(zone, actor)) {
                vetoPath.setWaypoints(new CellPoint(0, 0), new CellPoint(0, 0));
                zone.setVisionType(Zone.VisionType.OFF);
                MapTool.serverCommand().setVisionType(zone.getId(), Zone.VisionType.OFF);
                toggleWaypoint(vetoPath, selected, last, true);
                vetoPath.addWaypoints(new CellPoint(16, 1));
                require(zone.getExposedArea().contains(775, 25), "vision-off reveal also extends global history");
                // Keep the existing fog-disabled callback contract while checking that
                // native movement restoration leaves already published exploration intact.
                zone.setHasFog(false);
                MapTool.serverCommand().setZoneHasFoW(zone.getId(), false);
                NativeMovementCommit.commit(zone, actor, Set.of(actor.getId()), vetoPath.getPath(), true,
                        token -> {}, () -> {});
            }
            require(actor.getX() == 0 && actor.getY() == 0 && actor.getLastPath() == null,
                    "native veto restored position and cleared the path");
            prepareFixtureRefresh();
        });
        EventQueue.invokeAndWait(() -> {
            var client = MapTool.getClient();
            refreshed.set(NativeMutationRefresh.requestOwnedPersonal(client, zone.getId(), 8000,
                    () -> client == MapTool.getClient() && client.getConnection().isAlive()));
        });
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.SET_FOW_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        for (CellPoint point : List.of(first, second, first)) expectWaypoint(point);
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.SET_VISION_TYPE_MSG);
        expectWaypoint(last);
        await(Message.MessageTypeCase.SET_ZONE_HAS_FOW_MSG);
        var attempt = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(attempt.getX() == 800 && attempt.getY() == 50 && attempt.hasLastPath(), "native attempt precedes veto");
        var restored = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(restored.getX() == 0 && restored.getY() == 0 && !restored.hasLastPath(), "native restoration sent");
        await(Message.MessageTypeCase.GET_ZONE_MSG);
        var snapshot = refreshed.get().get(10, TimeUnit.SECONDS);
        require(snapshot.orderedAfterWrites() && packets.isEmpty(), "ordered final read without duplicate exposure");
        EventQueue.invokeAndWait(() -> {
            var server = MapTool.getServer().getCampaign().getZone(zone.getId());
            var installed = MapTool.getClient().getCampaign().getZone(zone.getId());
            var authoritative = snapshot.zone();
            require(server.toDto().getExposedAreaMetaMap().equals(authoritative.getExposedAreaMetaMap())
                    && installed.toDto().getExposedAreaMetaMap().equals(authoritative.getExposedAreaMetaMap())
                    && Mapper.map(authoritative.getExposedArea()).equals(installed.getExposedArea())
                    && server.getExposedArea().equals(installed.getExposedArea()), "ordered server and client fog agreement");
            var history = history(installed, actor.getExposedAreaGUID());
            require(history.contains(275, 25) && history.contains(525, 25) && history.contains(775, 25)
                    && history.contains(1805, 5), "earlier exploration and all reveals survive removal, cancellation and veto");
            require(history(installed, otherId.get()).equals(otherHistory)
                    && !installed.getExposedAreaMetaData().containsKey(actor.getId())
                    && installed.getExposedArea().contains(775, 25)
                    && !installed.getExposedArea().contains(275, 25), "global and unrelated histories remain distinct");
        });
        System.out.println("PASS native waypoint policy, pre-toggle publication, removal, cancellation, veto and ordered fog settlement");
    }

    private void verifyWaypointSelection(Token owned, Token unowned, Set<GUID> selected) {
        var policy = MapTool.getServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setAutoRevealOnMovement(false);
        policy.setGmRevealsVisionForUnownedTokens(false);
        MapTool.getClient().setServerPolicy(policy);
        require(FogUtil.movementExposureTokens(zone, selected, false).isEmpty(), "connected policy off");
        policy.setGmRevealsVisionForUnownedTokens(true);
        MapTool.getClient().setServerPolicy(policy);
        require(FogUtil.movementExposureTokens(zone, selected, false).equals(Set.of(unowned.getId())),
                "GM unowned reveal is independent of automatic reveal");
        policy.setAutoRevealOnMovement(true);
        MapTool.getClient().setServerPolicy(policy);
        require(FogUtil.movementExposureTokens(zone, selected, false).equals(selected), "GM reveals both classifications");
        var player = MapTool.getPlayer();
        player.setRole(Player.Role.PLAYER);
        try {
            require(FogUtil.movementExposureTokens(zone, selected, false).equals(Set.of(owned.getId())),
                    "strict player eligibility excludes unowned token even with automatic reveal");
        } finally {
            player.setRole(Player.Role.GM);
        }
    }

    private void seedHistory(GUID id, Area seed) {
        var metadata = new ExposedAreaMetaData();
        metadata.addToExposedAreaHistory(seed);
        zone.getExposedAreaMetaData().put(id, metadata);
        MapTool.serverCommand().updateExposedAreaMeta(zone.getId(), id, metadata);
    }

    private void finalExposure(boolean waypointOnly) throws Exception {
        setup(true, waypointOnly);
        var baseline = new Area(new Rectangle(1800, 0, 10, 10));
        var blindSeed = new Area(new Rectangle(1900, 0, 10, 10));
        var finalPath = finalRoute(0, 0, 12);
        var vetoPath = finalRoute(12, 12, 6);
        var blindRef = new AtomicReference<Token>();
        var refresh = new AtomicReference<CompletableFuture<NativeMutationRefresh.Snapshot>>();
        var selected = Set.of(actor.getId());
        EventQueue.invokeAndWait(() -> {
            zone.getExposedArea().add(new Area(baseline));
            MapTool.serverCommand().setFoW(zone.getId(), baseline, Set.of());
            seedHistory(actor.getExposedAreaGUID(), baseline);
            var blind = NativeSpatialTests.token(zone, "Medium", 0, 0);
            blind.setOwnedByAll(false);
            blind.setHasSight(false);
            blind.setLastPath(finalPath);
            MapTool.serverCommand().putToken(zone.getId(), blind);
            seedHistory(blind.getExposedAreaGUID(), blindSeed);
            blindRef.set(blind);
            verifyWaypointSelection(actor, blind, Set.of(actor.getId(), blind.getId()));
            MapTool.getClient().setServerPolicy(MapTool.getServer().getPolicy());

            AppPreferences.autoRevealVisionOnGMMovement.set(true);
            exposeWaypoint(selected, new CellPoint(5, 20));
            assertHistoryPoint(actor, 275, 1025);
            if (!waypointOnly) {
                zone.setVisionType(Zone.VisionType.OFF);
                MapTool.serverCommand().setVisionType(zone.getId(), Zone.VisionType.OFF);
            }
            setFixtureFog(false);
            commitFinalFixture(finalPath);
            require(actor.getX() == 600 && actor.getY() == 600 && actor.getLastPath() != null,
                    "allowed native commit provides destination and recorded waypoints");
            setFixtureFog(true);

            AppPreferences.autoRevealVisionOnGMMovement.set(false);
            finishExposure(selected);
            require(!history(zone, actor.getExposedAreaGUID()).contains(625, 625), "automatic reveal off");
            AppPreferences.autoRevealVisionOnGMMovement.set(true);
            var allowedToken = actor.toDto();
            finishExposure(selected);
            require(actor.toDto().equals(allowedToken), "native path copies preserve the live terminal token");
            var accumulated = history(zone, actor.getExposedAreaGUID());
            require(accumulated.contains(625, 625) && accumulated.contains(25, 625)
                    && (accumulated.contains(25, 325) != waypointOnly), "destination, turn and corridor match native mode");
            finishExposure(Set.of(blind.getId()));
            require(history(zone, blind.getExposedAreaGUID()).equals(blindSeed), "blind token does not gain fog area");

            var library = new Token();
            library.setName("Lib:final-exposure-veto");
            library.setOwnedByAll(false);
            library.addOwner(MapTool.getPlayer().getName());
            var button = new MacroButtonProperties(1);
            button.setLabel("onTokenMove");
            button.setCommand("[h: tokens.denyMove=1]");
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
            MapTool.serverCommand().putToken(zone.getId(), library);
            LibraryManager.reconcilePassiveTokens();
            require(new LibraryManager().getLegacyEventTargets("onTokenMove").join().size() == 1,
                    "native final-exposure fixture veto is registered");

            // The private movement grant remains fog-disabled. Feed the isolated exposure
            // operation the actual terminal state produced within the supported callback scope.
            setFixtureFog(false);
            commitFinalFixture(vetoPath);
            require(actor.getX() == 600 && actor.getY() == 600 && actor.getLastPath() == null,
                    "native veto restored the previous position and cleared the path");
            setFixtureFog(true);
            finishExposure(selected);
            assertHistoryPoint(actor, 275, 1025);
            prepareFixtureRefresh();
        });
        EventQueue.invokeAndWait(() -> {
            var client = MapTool.getClient();
            refresh.set(NativeMutationRefresh.requestOwnedPersonal(client, zone.getId(), 8000,
                    () -> client == MapTool.getClient() && client.getConnection().isAlive()));
        });

        await(Message.MessageTypeCase.SET_FOW_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        require(awaitExposure(actor).contains(275, 1025), "earlier waypoint sent before commit");
        if (!waypointOnly) await(Message.MessageTypeCase.SET_VISION_TYPE_MSG);
        await(Message.MessageTypeCase.SET_ZONE_HAS_FOW_MSG);
        var allowed = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(allowed.hasLastPath() && allowed.getX() == 600 && allowed.getY() == 600, "destination published first");
        await(Message.MessageTypeCase.SET_ZONE_HAS_FOW_MSG);
        if (waypointOnly) {
            for (var point : List.of(new CellPoint(0, 0), new CellPoint(0, 12), new CellPoint(12, 12)))
                require(awaitExposure(actor).contains(point.x * 50 + 25, point.y * 50 + 25), "recorded waypoint order");
        } else {
            var union = awaitExposure(actor);
            require(union.contains(25, 325) && union.contains(625, 625), "full-path union includes corridor and destination");
            expectMetadata(actor);
            var current = awaitExposure(actor);
            require(current.contains(625, 625) && !current.contains(25, 325), "current sight follows full-path metadata");
            require(awaitExposure(blindRef.get()).isEmpty(), "native full-path pass publishes empty sight for blind history");
            expectMetadata(blindRef.get());
        }
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.SET_ZONE_HAS_FOW_MSG);
        var attempt = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(attempt.getX() == 900 && attempt.getY() == 900 && attempt.hasLastPath(), "attempt before veto");
        var restored = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(restored.getX() == 600 && restored.getY() == 600 && !restored.hasLastPath(), "restore before final exposure");
        await(Message.MessageTypeCase.SET_ZONE_HAS_FOW_MSG);
        if (!waypointOnly) {
            var current = awaitExposure(actor);
            require(current.contains(625, 625) && !current.contains(925, 925), "only restored current sight after veto");
        }
        await(Message.MessageTypeCase.GET_ZONE_MSG);
        var snapshot = refresh.get().get(10, TimeUnit.SECONDS);
        require(snapshot.orderedAfterWrites() && packets.isEmpty(), "authoritative read after the final send");
        EventQueue.invokeAndWait(() -> {
            var client = MapTool.getCampaign().getZone(zone.getId());
            var server = MapTool.getServer().getCampaign().getZone(zone.getId());
            var orderedZone = Zone.fromDto(snapshot.zone());
            require(server.toDto().getExposedAreaMetaMap().equals(snapshot.zone().getExposedAreaMetaMap()),
                    "ordered reply carries the server's exact native exposure metadata");
            var history = history(client, actor.getExposedAreaGUID());
            require(history.equals(history(orderedZone, actor.getExposedAreaGUID())), "client applies ordered individual history");
            require(history.contains(1805, 5) && history.contains(275, 1025), "previously explored history survives");
            require(history.contains(625, 625) && !history.contains(925, 925), "individual history excludes attempted veto position");
            require(server.toDto().getExposedArea().equals(snapshot.zone().getExposedArea())
                    && client.getExposedArea().equals(orderedZone.getExposedArea()), "ordered global history agrees");
            require((client.getExposedArea().contains(625, 625) != waypointOnly)
                    && client.getExposedArea().contains(1805, 5), "global history follows native vision mode");
            require(history(client, blindRef.get().getExposedAreaGUID()).equals(blindSeed)
                    && history(server, blindRef.get().getExposedAreaGUID()).equals(blindSeed)
                    && !client.getExposedAreaMetaData().containsKey(actor.getId()), "unrelated history and exposure keys preserved");
            for (var model : List.of(client, server, orderedZone)) {
                var token = model.getToken(actor.getId());
                require(token.getX() == restored.getX() && token.getY() == restored.getY()
                        && token.getLastX() == restored.getLastX() && token.getLastY() == restored.getLastY()
                        && token.getLastPath() == null && token.getExposedAreaGUID().equals(actor.getExposedAreaGUID()),
                        "restored position, cleared history and native exposure identity agree");
            }
        });
        System.out.println("PASS final " + (waypointOnly ? "waypoint" : "full-path")
                + " exposure, allowed/veto terminal states and ordered fog settlement");
    }

    private static Path<CellPoint> finalRoute(int x, int y, int leg) {
        var path = new Path<CellPoint>();
        path.appendWaypoint(new CellPoint(x, y));
        path.appendPartialPath(java.util.stream.IntStream.rangeClosed(1, leg)
                .mapToObj(step -> new CellPoint(x, y + step)).toList());
        path.appendPartialPath(java.util.stream.IntStream.rangeClosed(1, leg)
                .mapToObj(step -> new CellPoint(x + step, y + leg)).toList());
        return path;
    }

    private void setFixtureFog(boolean enabled) {
        zone.setHasFog(enabled);
        MapTool.serverCommand().setZoneHasFoW(zone.getId(), enabled);
    }

    private void commitFinalFixture(Path<CellPoint> path) {
        require(!zone.hasFog(), "native callback exercise stays within the existing fog-disabled scope");
        NativeMovementCommit.commit(zone, actor, Set.of(actor.getId()), path, true, token -> {}, () -> {});
    }

    private void finishExposure(Set<GUID> selected) {
        try {
            NativeContext.exposeAfterMovement(zone, selected);
        } catch (net.rptools.parser.ParserException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void assertHistoryPoint(Token token, int x, int y) {
        require(history(zone, token.getExposedAreaGUID()).contains(x, y), "prior waypoint remains explored");
    }

    private void prepareFixtureRefresh() {
        var client = MapTool.getClient();
        StageOne.campaignReceived();
        NativeEvents.recordMutationHandshakePolicy(true);
        NativeEvents.enqueue(client, Message.newBuilder().setUpdateCampaignMsg(
                net.rptools.maptool.server.proto.UpdateCampaignMsg.newBuilder()
                        .setProperties(client.getCampaign().toDto().getProperties())).build());
    }

    private Area awaitExposure(Token token) throws InterruptedException {
        var message = await(Message.MessageTypeCase.EXPOSE_FOW_MSG).getExposeFowMsg();
        require(message.getZoneGuid().equals(zone.getId().toString())
                && message.getTokenGuidList().equals(List.of(token.getId().toString())), "native exposure target");
        return Mapper.map(message.getArea());
    }

    private void expectMetadata(Token token) throws InterruptedException {
        var message = await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG).getUpdateExposedAreaMetaMsg();
        require(message.getZoneGuid().equals(zone.getId().toString())
                && message.getTokenGuid().getValue().equals(token.getExposedAreaGUID().toString()),
                "metadata update is addressed by native exposure GUID");
    }

    private static Area history(Zone zone, GUID id) {
        return zone.getExposedAreaMetaData().get(id).getExposedAreaHistory();
    }

    private void exposeWaypoint(Set<GUID> selected, CellPoint point) {
        try {
            NativeContext.exposeMovementWaypoint(zone, selected, zone.getGrid().convert(point));
        } catch (net.rptools.parser.ParserException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void toggleWaypoint(ZoneWalker walker, Set<GUID> selected, CellPoint point, boolean added) {
        exposeWaypoint(selected, point);
        require(history(zone, actor.getExposedAreaGUID()).contains(point.x * 50 + 25, 25)
                && walker.isWaypoint(point) != added, "local sight applies before waypoint edit");
        walker.toggleWaypoint(point);
        require(walker.isWaypoint(point) == added, "pinned walker toggles waypoint");
        MapTool.serverCommand().toggleTokenMoveWaypoint(zone.getId(), actor.getId(), zone.getGrid().convert(point));
    }

    private void expectWaypoint(CellPoint cell) throws InterruptedException {
        var expose = await(Message.MessageTypeCase.EXPOSE_FOW_MSG).getExposeFowMsg();
        require(expose.getZoneGuid().equals(zone.getId().toString())
                && expose.getTokenGuidList().equals(List.of(actor.getId().toString()))
                && Mapper.map(expose.getArea()).contains(cell.x * 50 + 25, 25), "native exposure target and anchor");
        var toggle = await(Message.MessageTypeCase.TOGGLE_TOKEN_MOVE_WAYPOINT_MSG).getToggleTokenMoveWaypointMsg();
        require(toggle.getPoint().equals(zone.getGrid().convert(cell).toDto()), "native reveal precedes exact waypoint toggle");
    }

    private void run() throws Exception {
        setup();
        var path = route(0);
        EventQueue.invokeAndWait(() -> {
            new MapToolEventBus().getMainEventBus().register(this);
            commit(path, false);
        });
        var committed = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(committed.getX() == 100 && committed.getY() == 50 && committed.hasLastPath()
                && committed.getLastPath().equals(path.toDto()), "published destination and ordered waypoint history");
        EventQueue.invokeAndWait(() -> {
            requireSettled();
            try {
                var location = MacroLocationFactory.getInstance().createChatLocation();
                var result = MapTool.getParser().parseLine(actor, "[r: getLastPath(1)]",
                        new MapToolMacroContext("movement history fixture", location, true));
                require(com.google.gson.JsonParser.parseString(result).getAsJsonArray().size() == 4,
                        "native MTScript reads all recorded cells");
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot read committed native route", failure);
            }
            var otherMap = new Zone();
            otherMap.setGrid(new SquareGrid());
            MapTool.getCampaign().putZone(otherMap);
            var other = NativeSpatialTests.token(otherMap, "Medium", 0, 0);
            var before = other.toDto();
            NativeTokenDeltas.duringMovementVeto(zone, actor, () -> {
                rejectPropertyWrite(other);
                rejectPropertyWrite(new Token(actor, true));
                return null;
            });
            require(other.toDto().equals(before) && packets.isEmpty(),
                    "wrong-map or detached writes never mutate or publish");
            var library = new Token();
            library.setName("Lib:movement-commit-fixture");
            library.setOwnedByAll(false);
            library.addOwner(MapTool.getPlayer().getName());
            zone.putToken(library);
            var button = new MacroButtonProperties(1);
            button.setLabel("onTokenMove");
            button.setCommand("[h: assert(tokens.denyMove == 0,'invalid initial veto',0)][h: setProperty('MovementCommitWitness','veto')][h: tokens.denyMove=1]");
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
            LibraryManager.reconcilePassiveTokens();
            require(new LibraryManager().getLegacyEventTargets("onTokenMove").join().size() == 1,
                    "native veto handler discovered in the personal campaign");
            var presentation = new ArrayList<NativePresentation.Observation>();
            try (var scope = new NativePresentation.Scope(null, presentation, "movement fixture")) {
                commit(route(2), true);
            } catch (AssertionError failure) {
                throw new AssertionError("Native veto failed. Presentation: " + presentation, failure);
            }
        });
        var attempted = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(attempted.getX() == 200 && attempted.hasLastPath(), "move published before veto");
        var callbackWrite = await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG).getUpdateTokenPropertyMsg();
        require(callbackWrite.getZoneGuid().equals(zone.getId().toString())
                && callbackWrite.getTokenGuid().equals(actor.getId().toString())
                && callbackWrite.getProperty().name().equals("setProperty"),
                "native callback publishes the property against the exact owning map and token");
        var restored = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
        require(restored.getX() == 100 && restored.getY() == 50
                && restored.getLastX() == 100 && restored.getLastY() == 50 && !restored.hasLastPath(),
                "veto published restoration and cleared history");
        EventQueue.invokeAndWait(() -> {
            requireSettled();
            var firstMove = appliedPositions.indexOf(100);
            var attemptedMove = appliedPositions.indexOf(200);
            require(firstMove >= 0 && attemptedMove > firstMove
                    && appliedPositions.subList(attemptedMove + 1, appliedPositions.size()).contains(100),
                    "native server token events include move, attempted destination and restoration in order");
            new MapToolEventBus().getMainEventBus().unregister(this);
            requireProperty("MovementCommitWitness", "veto");
            consoleExpression("setProperty('ConsoleWriteWitness','console','" + actor.getId() + "')");
        });
        await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG);
        EventQueue.invokeAndWait(() -> {
            requireProperty("ConsoleWriteWitness", "console");
            consoleExpression("moveToken(8,6,0,'" + actor.getId() + "')");
        });
        await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG);
        EventQueue.invokeAndWait(() -> {
            requireSettled();
            require(actor.getX() == 400 && actor.getY() == 300 && actor.getLastPath() == null,
                    "direct MTScript move updates coordinates without a routed path or movement veto");
        });
    }

    private void controlled(String scenario) throws Exception {
        var fog = scenario.startsWith("fog-") ? new RoutedFogFixture(scenario) : null;
        if (fog == null) setup();
        else setup(true, fog.waypointOnly());
        boolean veto = fog == null ? !"allow".equals(scenario) : fog.veto();
        boolean denied = "denied".equals(scenario) || "fog-denied".equals(scenario);
        boolean disconnect = "disconnect".equals(scenario) || "fog-disconnect".equals(scenario);
        var qualification = new AtomicReference<NativeMutationIpc>();
        var prepared = new CompletableFuture<JsonObject>();
        var request = new JsonObject();
        var requestKey = UUID.randomUUID().toString();
        var mapId = zone.getId();
        var tokenId = actor.getId();
        var approvedVeto = veto ? new NativePersonalMovement.ReviewedVeto(
                "movement-commit-fixture", "MovementCommitWitness", "veto") : null;
        EventQueue.invokeAndWait(() -> {
            if (fog != null) fog.seed();
            if (veto) {
                var library = new Token();
                library.setName("Lib:" + approvedVeto.namespace());
                library.setOwnedByAll(false);
                library.addOwner(MapTool.getPlayer().getName());
                zone.putToken(library);
                var button = new MacroButtonProperties(1);
                button.setLabel("onTokenMove");
                button.setCommand(denied
                        ? "[h: setProperty('MovementCommitWitness','unapproved')][h: tokens.denyMove=1]"
                        : approvedVeto.body());
                button.setAllowPlayerEdits(false);
                button.setTokenId(library);
                library.saveMacro(button);
                MapTool.serverCommand().putToken(mapId, library);
            }
            new MapToolEventBus().getMainEventBus().register(this);
            var client = MapTool.getClient();
            StageOne.campaignReceived();
            NativeEvents.recordMutationHandshakePolicy(true);
            // Supply the real personal session campaign flags at the existing inbound boundary.
            var campaign = client.getCampaign().toDto();
            NativeEvents.enqueue(client, Message.newBuilder().setUpdateCampaignMsg(
                    net.rptools.maptool.server.proto.UpdateCampaignMsg.newBuilder()
                            .setProperties(campaign.getProperties())).build());
        });
        if (fog != null) fog.awaitSeed();
        if (veto) await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        if ("stale".equals(scenario) || "intermediate".equals(scenario)) {
            rejectUnsettledReadback(scenario, mapId, tokenId, approvedVeto);
            return;
        }
        EventQueue.invokeAndWait(() -> {
            LibraryManager.reconcilePassiveTokens();
            var reviewed = fog == null
                    ? new NativePersonalMovement(MapTool.getClient(), mapId, tokenId, route(0), approvedVeto)
                    : new NativePersonalMovement(MapTool.getClient(), mapId, tokenId, fog.path(), approvedVeto, fog.approval());
            var ipc = NativeMutationIpc.qualifyPersonalMovement(reviewed);
            qualification.set(ipc);
            request.addProperty("operation", "move_token");
            request.addProperty("requestKey", requestKey);
            request.addProperty("mapId", mapId.toString());
            request.addProperty("tokenId", tokenId.toString());
            var to = new JsonObject();
            to.addProperty("x", fog == null ? 2 : 8);
            to.addProperty("y", fog == null ? 1 : 8);
            request.add("to", to);
            var wrong = request.deepCopy();
            wrong.addProperty("tokenId", new GUID().toString());
            requireRejected(() -> ipc.respond("prepare_mutation", wrong, ignored -> {}));
            wrong.addProperty("tokenId", tokenId.toString());
            wrong.addProperty("mapId", new GUID().toString());
            requireRejected(() -> ipc.respond("prepare_mutation", wrong, ignored -> {}));
            ipc.respond("prepare_mutation", request, result -> prepared.complete(json(result)));
        });
        try {
            var preview = prepared.get(8, TimeUnit.SECONDS);
            await(Message.MessageTypeCase.GET_ZONE_MSG);
            if (denied) {
                require("UNSENT".equals(preview.get("outcome").getAsString()) && packets.isEmpty(),
                        "unreviewed callback rejected before publication");
                return;
            }
            require(preview.has("personalMovement") && preview.has("proposed"), "bounded proposal ready: " + preview);
            if (fog != null) fog.checkReview(preview.getAsJsonObject("personalMovement"));
            var approval = new JsonObject();
            approval.addProperty("requestKey", requestKey);
            approval.add("id", preview.get("id"));
            approval.add("sessionId", preview.get("sessionId"));
            var result = new CompletableFuture<JsonObject>();
            EventQueue.invokeAndWait(() -> {
                zone = MapTool.getCampaign().getZone(mapId);
                actor = zone.getToken(tokenId);
                disconnectOnRestore = disconnect;
                changeHandlerOnAttempt = "fog-changed-handler".equals(scenario);
                // The host fixture supplies the one approved grant on the private control channel.
                qualification.get().respond("approve_mutation", approval, reply -> result.complete(json(reply)));
                requireRejected(() -> qualification.get().respond("approve_mutation", approval, ignored -> {}));
                if ("fog-stale".equals(scenario)) zone.setWaypointExposureToggle(!zone.getWaypointExposureToggle());
            });
            var terminal = result.get(12, TimeUnit.SECONDS);
            await(Message.MessageTypeCase.GET_ZONE_MSG);
            if ("fog-stale".equals(scenario)) {
                require("UNSENT".equals(terminal.get("outcome").getAsString()) && packets.isEmpty(),
                        "changed local reveal mode rejected before publication");
                return;
            }
            if (fog != null) {
                fog.checkPublications(terminal);
                if (!disconnect && !changedHandlerOnAttempt) EventQueue.invokeAndWait(fog::checkSettled);
                return;
            }
            var attempt = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
            require(attempt.getX() == 100 && attempt.getLastPath().equals(route(0).toDto()),
                    "approved route and waypoint history published first");
            if (veto) {
                var effect = await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG).getUpdateTokenPropertyMsg();
                require(effect.getZoneGuid().equals(mapId.toString()) && effect.getTokenGuid().equals(tokenId.toString()),
                        "native property publication targets approved participant");
            }
            if (disconnect) {
                require(disconnectedBeforeRestore && terminal.get("outcome").getAsString().equals("UNCERTAIN"),
                        "disconnect between property and restoration cannot verify the operation: " + terminal);
                return;
            }
            if (veto) {
                var restored = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
                require(restored.getX() == 0 && restored.getY() == 0 && !restored.hasLastPath(),
                        "restoration follows callback and clears history");
            }
            await(Message.MessageTypeCase.GET_ZONE_MSG);
            require("VERIFIED".equals(terminal.get("outcome").getAsString())
                    && (veto ? "VETO_HELD" : "VERIFIED").equals(terminal.get("reason").getAsString()),
                    "terminal outcome follows ordered native readback: " + terminal);
            EventQueue.invokeAndWait(() -> {
                zone = MapTool.getCampaign().getZone(mapId);
                actor = zone.getToken(tokenId);
                requireSettled();
                if (veto) requireProperty("MovementCommitWitness", "veto");
                requireRejected(() -> qualification.get().respond("prepare_mutation", request, ignored -> {}));
            });
        } finally {
            EventQueue.invokeAndWait(() -> {
                qualification.get().close();
                new MapToolEventBus().getMainEventBus().unregister(this);
            });
        }
        System.out.println("PASS controlled native personal movement " + scenario);
    }

    private final class RoutedFogFixture {
        private final String scenario;
        private final GUID unrelated = new GUID();
        private final Area prior = new Area(new Rectangle(1800, 0, 10, 10));
        private final Area other = new Area(new Rectangle(1900, 0, 10, 10));
        private final List<NativePersonalMovement.WaypointAction> actions = List.of(
                new NativePersonalMovement.WaypointAction(6, -4, true),
                new NativePersonalMovement.WaypointAction(0, 8, true),
                new NativePersonalMovement.WaypointAction(6, -4, false));

        RoutedFogFixture(String scenario) { this.scenario = scenario; }
        boolean waypointOnly() { return scenario.startsWith("fog-waypoint-"); }
        boolean veto() { return scenario.endsWith("veto") || scenario.equals("fog-denied")
                || scenario.equals("fog-disconnect") || scenario.equals("fog-changed-handler"); }
        boolean blind() { return scenario.equals("fog-blind"); }
        boolean cancelled() { return scenario.equals("fog-cancel"); }
        boolean autoReveal() { return !scenario.equals("fog-off"); }
        boolean global() { return scenario.equals("fog-full"); }
        Path<CellPoint> path() { return finalRoute(0, 0, 8); }

        NativePersonalMovement.FogRoute approval() {
            return new NativePersonalMovement.FogRoute(actions, cancelled(), WaypointFixtureWalker::create);
        }

        void seed() {
            zone.setWaypointExposureToggle(waypointOnly());
            AppPreferences.autoRevealVisionOnGMMovement.set(autoReveal());
            if (global()) {
                zone.setVisionType(Zone.VisionType.OFF);
                MapTool.serverCommand().setVisionType(zone.getId(), Zone.VisionType.OFF);
            }
            if (blind()) {
                actor.setHasSight(false);
                MapTool.serverCommand().putToken(zone.getId(), actor);
            }
            var otherToken = NativeSpatialTests.token(zone, "Medium", 2000, 0);
            otherToken.setExposedAreaGUID(unrelated);
            MapTool.serverCommand().putToken(zone.getId(), otherToken);
            zone.getExposedArea().add(new Area(prior));
            MapTool.serverCommand().setFoW(zone.getId(), prior, Set.of());
            seedHistory(actor.getExposedAreaGUID(), prior);
            seedHistory(unrelated, other);
        }

        void awaitSeed() throws InterruptedException {
            if (global()) await(Message.MessageTypeCase.SET_VISION_TYPE_MSG);
            if (blind()) await(Message.MessageTypeCase.PUT_TOKEN_MSG);
            await(Message.MessageTypeCase.PUT_TOKEN_MSG);
            await(Message.MessageTypeCase.SET_FOW_MSG);
            await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
            await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        }

        void checkReview(JsonObject review) {
            require(review.get("autoReveal").getAsBoolean() == autoReveal()
                    && review.get("waypointOnly").getAsBoolean() == waypointOnly()
                    && review.get("exposureGuid").getAsString().equals(actor.getExposedAreaGUID().toString())
                    && review.getAsJsonArray("waypoints").size() == actions.size()
                    && !review.getAsJsonArray("waypoints").get(2).getAsJsonObject().get("add").getAsBoolean(),
                    "approved reveal settings, exposure identity and ordered waypoint removal");
        }

        void checkPublications(JsonObject terminal) throws InterruptedException {
            await(Message.MessageTypeCase.START_TOKEN_MOVE_MSG);
            for (var action : actions) {
                int x = action.x() * 50 + 25;
                int y = action.y() * 50 + 25;
                if (autoReveal() && !blind()) require(awaitExposure(actor).contains(x, y), "reveal at approved gesture anchor");
                var toggle = await(Message.MessageTypeCase.TOGGLE_TOKEN_MOVE_WAYPOINT_MSG).getToggleTokenMoveWaypointMsg();
                require(toggle.getPoint().equals(new ZonePoint(x, y).toDto()), "pre-toggle reveal and native anchor order");
            }
            await(Message.MessageTypeCase.STOP_TOKEN_MOVE_MSG);
            if (!cancelled()) checkCommit(terminal);
            if (scenario.equals("fog-disconnect") || scenario.equals("fog-changed-handler")) return;
            await(Message.MessageTypeCase.GET_ZONE_MSG);
            require("VERIFIED".equals(terminal.get("outcome").getAsString())
                    && (cancelled() ? "WAYPOINTS_CANCELLED" : veto() ? "VETO_HELD" : "VERIFIED")
                    .equals(terminal.get("reason").getAsString()), "ordered route and fog verification: " + terminal);
            require(packets.isEmpty(), "no duplicate or unrelated publication");
            System.out.println("PASS bounded native route and final fog " + scenario);
        }

        private void checkCommit(JsonObject terminal) throws InterruptedException {
            var attempt = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
            require(attempt.getX() == 400 && attempt.getY() == 400 && attempt.getLastPath().equals(path().toDto()),
                    "native approved route publication precedes callback and final reveal");
            if (scenario.equals("fog-changed-handler")) {
                require(changedHandlerOnAttempt && "UNCERTAIN".equals(terminal.get("outcome").getAsString())
                        && "DISPATCH_FAILED".equals(terminal.get("reason").getAsString()) && packets.isEmpty(),
                        "changed handler stopped before callback mutation, restoration or final reveal");
                return;
            }
            if (veto()) {
                var effect = await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG).getUpdateTokenPropertyMsg();
                require(effect.getTokenGuid().equals(actor.getId().toString()) && effect.getZoneGuid().equals(zone.getId().toString()),
                        "approved callback effect on exact moving token and map");
                if (scenario.equals("fog-disconnect")) {
                    require(disconnectedBeforeRestore && "UNCERTAIN".equals(terminal.get("outcome").getAsString()),
                            "disconnect after fog and property publications remains uncertain");
                    return;
                }
                var restored = await(Message.MessageTypeCase.PUT_TOKEN_MSG).getPutTokenMsg().getToken();
                require(restored.getX() == 0 && restored.getY() == 0 && restored.getLastX() == 0
                        && restored.getLastY() == 0 && !restored.hasLastPath(), "native restoration and cleared history");
            }
            if (!autoReveal() || (waypointOnly() && veto())) return;
            if (waypointOnly()) {
                for (var point : path().getWayPointList())
                    require(awaitExposure(actor).contains(point.x * 50 + 25, point.y * 50 + 25),
                            "waypoint-only final publication in native history order");
                return;
            }
            if (!veto()) {
                var area = awaitExposure(actor);
                require(blind() ? area.isEmpty() : area.contains(25, 225) && area.contains(425, 425),
                        "native full-path union or empty blind geometry");
                expectMetadata(actor);
            }
            if (!blind()) {
                var current = awaitExposure(actor);
                require(veto() ? current.contains(25, 25) && !current.contains(425, 425)
                        : current.contains(425, 425) && !current.contains(25, 225), "final current sight reflects native terminal position");
            }
        }

        void checkSettled() {
            zone = MapTool.getCampaign().getZone(zone.getId());
            actor = zone.getToken(actor.getId());
            requireSettled();
            require(zone.hasFog() && zone.getWaypointExposureToggle() == waypointOnly(), "fog and local reveal mode preserved across ordered reads");
            var server = MapTool.getServer().getCampaign().getZone(zone.getId());
            var history = history(zone, actor.getExposedAreaGUID());
            require(history.contains(1805, 5) && history(zone, unrelated).equals(other)
                    && history(server, unrelated).equals(other), "earlier exploration and unrelated history preserved");
            require(history.contains(325, -175) == (autoReveal() && !blind())
                    && history.contains(425, 425) == (autoReveal() && !blind() && !veto() && !cancelled()),
                    "removed waypoint and resulting destination fog follow the approved outcome");
            require(zone.getExposedArea().contains(425, 425) == global(), "global fog follows native vision mode");
            if (veto()) requireProperty("MovementCommitWitness", "veto");
        }
    }


    private void rejectUnsettledReadback(String scenario, GUID mapId, GUID tokenId,
                                         NativePersonalMovement.ReviewedVeto veto) throws Exception {
        var approved = new AtomicReference<NativeMutation.Proposal>();
        var proposal = new CompletableFuture<NativeMutation.Proposal>();
        var result = new CompletableFuture<NativeMutation.Result>();
        var owner = new AtomicReference<NativeMutation>();
        EventQueue.invokeAndWait(() -> {
            LibraryManager.reconcilePassiveTokens();
            var reviewed = new NativePersonalMovement(MapTool.getClient(), mapId, tokenId, route(0), veto);
            var client = reviewed.client();
            var coordinator = new NativeMutation(new NativeMutation.Source() {
                private int reads;

                public NativeMutationRefresh.Scope scope(GUID map) {
                    return NativeMutationRefresh.scope(client, map, reviewed::healthy);
                }

                public CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID map, int timeout) {
                    int read = ++reads;
                    return NativeMutationRefresh.requestOwnedPersonal(client, map, timeout, reviewed::healthy)
                            .thenApply(snapshot -> {
                                if (read != 3) return snapshot;
                                if ("stale".equals(scenario))
                                    return new NativeMutationRefresh.Snapshot(snapshot.zone(), false);
                                try {
                                    var attempted = net.rptools.maptool.server.proto.TokenDto.parseFrom(approved.get().proposed());
                                    var raw = snapshot.zone().toBuilder();
                                    for (int i = 0; i < raw.getTokensCount(); i++) {
                                        if (raw.getTokens(i).getId().equals(attempted.getId())) raw.setTokens(i, attempted);
                                    }
                                    return new NativeMutationRefresh.Snapshot(raw.build(), false, true);
                                } catch (java.io.IOException failure) {
                                    throw new IllegalStateException(failure);
                                }
                            });
                }

                public void cancel(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
                    NativeMutationRefresh.cancel(request);
                }
            }, java.time.Duration.ofMinutes(2), java.time.Duration.ofSeconds(5),
                    java.time.Duration.ofSeconds(10), java.time.Duration.ofMillis(200));
            owner.set(coordinator);
            var preparation = coordinator.prepareWithOutcome(mapId, reviewed.operation(tokenId, 2, 1));
            preparation.proposal().whenComplete((value, failure) -> {
                if (failure == null) proposal.complete(value);
                else proposal.completeExceptionally(failure);
            });
        });
        try {
            approved.set(proposal.get(8, TimeUnit.SECONDS));
            EventQueue.invokeAndWait(() -> owner.get().approve(new NativeMutation.Approval(approved.get(), true))
                    .thenAccept(result::complete));
            var outcome = result.get(12, TimeUnit.SECONDS);
            require(outcome.outcome() == NativeMutation.Outcome.UNCERTAIN,
                    "unsettled readback cannot verify the operation: " + outcome);
            EventQueue.invokeAndWait(() -> require(owner.get().frozen(), "uncertain operation freezes dispatch"));
        } finally {
            EventQueue.invokeAndWait(() -> {
                owner.get().close();
                new MapToolEventBus().getMainEventBus().unregister(this);
            });
        }
        System.out.println("PASS controlled movement rejected " + scenario + " terminal evidence");
    }

    private static JsonObject json(Object result) {
        return new Gson().toJsonTree(result).getAsJsonObject();
    }

    private static void requireRejected(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Unexpected controlled movement authorization");
        } catch (IllegalStateException | IllegalArgumentException denied) {
            // The actual request boundary rejects before dispatch.
        }
    }

    private static void rejectPropertyWrite(Token target) {
        try {
            MapTool.serverCommand().updateTokenProperty(target, Token.Update.setProperty, "Forbidden", "value");
            throw new AssertionError("Unexpected callback property write");
        } catch (IllegalStateException denied) {
            require(denied.getCause() instanceof net.rptools.parser.ParserException,
                    "denied at the native sender before local mutation");
        }
    }

    private void requireProperty(String name, String value) {
        var serverToken = MapTool.getServer().getCampaign().getZone(zone.getId()).getToken(actor.getId());
        require(value.equals(actor.getProperty(name)) && value.equals(serverToken.getProperty(name)),
                "personal server and client agree on " + name);
    }

    private static void consoleExpression(String expression) {
        try {
            var request = NativeCampaignActivationProbe.adapter("parseOffline", String.class)
                    .invoke(null, new Gson().toJson(Map.of("id", "movement-fixture", "operation", "execute_native_line",
                            "parameters", Map.of("mode", "expression", "text", expression))));
            NativeCampaignActivationProbe.adapter("executeNativeLine", request.getClass()).invoke(null, request);
        } catch (Exception failure) {
            throw new IllegalStateException("Native console expression failed", failure);
        }
    }

    private void commit(Path<CellPoint> path, boolean veto) {
        require(MapTool.getPlayer().isGM() && !zone.hasFog()
                && NativeContext.currentZone() == zone && zone.getToken(actor.getId()) == actor,
                "personal GM on the exact fogless map and token");
        var flushPositions = new ArrayList<Integer>();
        NativeMovementCommit.commit(zone, actor, Set.of(actor.getId()), path, true,
                token -> flushPositions.add(token.getX()), () -> {});
        require(flushPositions.equals(veto ? List.of(200, 100) : List.of(100)), "move and restoration flush order: " + flushPositions);
    }

    private static Path<CellPoint> route(int x) {
        var path = new Path<CellPoint>();
        int y = x == 0 ? 0 : 1;
        path.appendWaypoint(new CellPoint(x, y));
        path.appendWaypoint(new CellPoint(x + 1, y));
        path.appendPartialPath(List.of(new CellPoint(x + 1, y + 1), new CellPoint(x + 2, y + 1)));
        return path;
    }

    private Message await(Message.MessageTypeCase type) throws InterruptedException {
        var packet = packets.poll(5, TimeUnit.SECONDS);
        require(packet != null && packet.getMessageTypeCase() == type,
                "expected " + type + " received " + (packet == null ? "timeout" : packet.getMessageTypeCase()));
        return packet;
    }

    private void requireSettled() {
        var authoritative = MapTool.getServer().getCampaign().getZone(zone.getId()).getToken(actor.getId());
        require(authoritative != null, "token exists on the personal server");
        var remote = authoritative.toDto();
        var local = actor.toDto();
        require(remote.getX() == local.getX() && remote.getY() == local.getY()
                        && remote.getLastX() == local.getLastX() && remote.getLastY() == local.getLastY()
                        && remote.hasLastPath() == local.hasLastPath()
                        && remote.getLastPath().equals(local.getLastPath()),
                "personal server and initiating client agree on native position and history");
    }
}
