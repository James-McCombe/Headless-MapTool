// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import net.rptools.CaseInsensitiveHashMap;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.walker.ZoneWalker;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Private owned-session qualification for one reviewed, settled native route. */
final class NativePersonalMovement {
    private final MapToolClient client;
    private final Campaign campaign;
    private final GUID mapId, tokenId;
    private final Path<CellPoint> path;
    private final ReviewedVeto veto;
    private final FogRoute fog;
    private final boolean waypointOnly, autoReveal;

    record WaypointAction(int x, int y, boolean add) {
        WaypointAction {
            require(Math.abs((long) x) <= 2048 && Math.abs((long) y) <= 2048, "Waypoint outside route bounds");
        }

        CellPoint cell() { return new CellPoint(x, y); }
    }

    /** The trusted qualification host supplies the existing windowless native walker. */
    record FogRoute(List<WaypointAction> actions, boolean cancelAfterWaypoints,
                    BiFunction<Zone, Token, ZoneWalker> walker) {
        FogRoute {
            actions = List.copyOf(actions);
            require(actions.size() <= 16 && (!cancelAfterWaypoints || !actions.isEmpty()) && walker != null,
                    "Expected bounded native waypoint actions");
        }
    }

    /** Only a dispatched private fog route can construct this native effect capability. */
    final class FogApproval {
        private final Zone zone;
        private final Token token;

        private FogApproval(Zone zone, Token token) {
            this.zone = zone;
            this.token = token;
        }

        boolean permits(Zone zone, Token token) { return this.zone == zone && this.token == token; }
        boolean permitsExposure(GUID mapId, Set<GUID> targets) {
            return zone.getId().equals(mapId) && targets.equals(Set.of(token.getId()))
                    && zone.getToken(token.getId()) == token;
        }
        boolean permitsMetadata(GUID mapId, GUID exposure) {
            return zone.getId().equals(mapId) && token.getExposedAreaGUID().equals(exposure)
                    && zone.getToken(token.getId()) == token;
        }

        void recheckCallback() {
            require(healthy(), "Owned session lost before native callback evaluation");
            requireReviewedHandler();
        }
    }

    /** The fixture may select only this fixed native handler shape and its exact property. */
    record ReviewedVeto(String namespace, String property, String value) {
        ReviewedVeto {
            if (!namespace.matches("[a-z0-9-]+") || !property.matches("[A-Za-z0-9_]+")
                    || !value.matches("[A-Za-z0-9_ -]+"))
                throw new IllegalArgumentException("Expected a reviewed literal veto property");
        }

        String body() {
            return "[h: setProperty('" + property + "','" + value + "')][h: tokens.denyMove=1]";
        }
    }

    NativePersonalMovement(MapToolClient client, GUID mapId, GUID tokenId, Path<CellPoint> route, ReviewedVeto veto) {
        this(client, mapId, tokenId, route, veto, null);
    }

    NativePersonalMovement(MapToolClient client, GUID mapId, GUID tokenId, Path<CellPoint> route,
                           ReviewedVeto veto, FogRoute fog) {
        this.client = client;
        campaign = client.getCampaign();
        this.mapId = mapId;
        this.tokenId = tokenId;
        path = route.copy();
        this.veto = veto;
        this.fog = fog;
        var zone = campaign.getZone(mapId);
        waypointOnly = fog != null && zone != null && zone.getWaypointExposureToggle();
        autoReveal = fog != null && AppPreferences.autoRevealVisionOnGMMovement.get();
        require(healthy() && (fog == null || !fog.cancelAfterWaypoints() || veto == null),
                "Expected an owned GM session with the approved movement context");
    }

    GUID mapId() { return mapId; }
    MapToolClient client() { return client; }

    boolean healthy() {
        var zone = campaign.getZone(mapId);
        return EventQueue.isDispatchThread() && NativeContext.headless()
                && client == MapTool.getClient() && MapTool.isPersonalServer()
                && client.getCampaign() == campaign && client.getPlayer().isGM()
                && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                && zone != null && zone.hasFog() == (fog != null) && NativeContext.currentZone() == zone
                && (fog == null || (waypointOnly == zone.getWaypointExposureToggle()
                        && autoReveal == AppPreferences.autoRevealVisionOnGMMovement.get()))
                && client.getPlayerList().stream().allMatch(player ->
                        player.isGM() && player.getName().equals(client.getPlayer().getName()));
    }

    Map<String, Object> review() {
        var callback = veto == null ? Map.<String, Object>of("callback", "none")
                : Map.of("callback", veto.namespace(), "property", veto.property(), "value", veto.value(),
                        "handler", veto.body());
        if (fog == null) return Map.copyOf(callback);
        var review = new java.util.LinkedHashMap<String, Object>(callback);
        review.put("waypoints", fog.actions().stream()
                .map(action -> Map.of("x", action.x(), "y", action.y(), "add", action.add())).toList());
        review.put("finish", fog.cancelAfterWaypoints() ? "cancel" : "commit");
        review.put("autoReveal", autoReveal);
        review.put("waypointOnly", waypointOnly);
        review.put("visionMode", campaign.getZone(mapId).getVisionType().name());
        review.put("exposureGuid", actor().getExposedAreaGUID().toString());
        return review;
    }

    NativeMutation.Operation operation(GUID requested, int x, int y) {
        var goal = path.getCellPath().getLast();
        require(tokenId.equals(requested) && goal.x == x && goal.y == y, "Move differs from reviewed route");
        var execution = new Execution();
        return new NativeMutation.Operation("move_token", tokenId.toString(), execution::observe,
                execution::plan, execution::dispatch, scope -> healthy(), execution::terminal);
    }

    private Token actor() {
        require(healthy(), "Owned movement session unavailable");
        var token = campaign.getZone(mapId).getToken(tokenId);
        require(token != null && NativeContext.requireTokenZone(campaign, token) == campaign.getZone(mapId),
                "Reviewed token unavailable");
        return token;
    }

    private TokenDto observed(ZoneDto zone) {
        require(mapId.toString().equals(zone.getId()) && zone.getHasFog() == (fog != null), "Movement map changed");
        var tokens = zone.getTokensList().stream().filter(token -> tokenId.toString().equals(token.getId())).toList();
        require(tokens.size() == 1 && tokens.getFirst().equals(actor().toDto()), "Authoritative token differs");
        return tokens.getFirst();
    }

    private void requireReviewedHandler() {
        var manager = new LibraryManager();
        var handlers = manager.getLegacyEventTargets("onTokenMove").join();
        if (veto == null) {
            require(handlers.isEmpty(), "Unreviewed movement handler");
            return;
        }
        require(handlers.size() == 1 && handlers.getFirst().getNamespace().join().equals(veto.namespace()),
                "Movement handler identity changed");
        var selected = handlers.getFirst();
        var resolved = manager.getLibrary(veto.namespace()).orElseThrow();
        var macroName = resolved.getLegacyEventHandlerName("onTokenMove").join().orElseThrow();
        require(selected.getLegacyEventHandlerName("onTokenMove").join().orElseThrow().equals(macroName),
                "Movement handler is shadowed");
        var macro = resolved.getMTScriptMacroInfo(macroName).join().orElseThrow();
        require(macro.trusted() && macro.macro().equals(veto.body()), "Movement handler body or trust changed");
    }

    private final class Execution {
        private ZoneDto initialZone;
        private ZoneDto terminalFog;
        private TokenDto before, attempted, terminal;
        private boolean vetoed;

        ByteString observe(ZoneDto raw) {
            return observed(raw).toByteString();
        }

        CompletableFuture<ByteString> plan(ZoneDto raw) {
            if (initialZone == null) initialZone = raw;
            else require(raw.equals(initialZone), "Authoritative map changed during approval");
            requireReviewedHandler();
            var live = actor();
            var zone = campaign.getZone(mapId);
            require(live.isVisible() && live.getFootprint(zone.getGrid()).getOccupiedCells(new CellPoint(0, 0))
                    .equals(Set.of(new CellPoint(0, 0))), "Expected a visible single-cell token");
            var cells = path.getCellPath();
            require(cells.size() >= 2 && cells.size() <= 256
                    && cells.stream().noneMatch(CellPoint::isAStarCanceled)
                    && path.getWayPointList().getFirst().equals(cells.getFirst())
                    && path.getWayPointList().getLast().equals(cells.getLast()), "Invalid settled route");
            before = observed(raw);
            attempted = NativeMoveToken.moved(before, zone.getGrid(),
                    cells.stream().map(cell -> new PathPreview.Cell(cell.x, cell.y)).toList())
                    .toBuilder().setLastPath(path.toDto()).build();
            if (fog != null) {
                require(live.getExposedAreaGUID() != null && zone.getAllTokens().stream()
                        .filter(token -> live.getExposedAreaGUID().equals(token.getExposedAreaGUID())).count() == 1,
                        "Expected unique token exposure identity");
                validateWaypoints(zone, live);
            }
            return CompletableFuture.completedFuture(attempted.toByteString());
        }

        void dispatch(NativeMutation.Proposal proposal) {
            var token = actor();
            var zone = campaign.getZone(mapId);
            requireReviewedHandler();
            require(before.toByteString().equals(proposal.expected()) && before.equals(token.toDto())
                    && attempted.toByteString().equals(proposal.proposed()), "Reviewed movement changed");

            var expected = attempted.toBuilder();
            if (veto != null) {
                var properties = new CaseInsensitiveHashMap<String>();
                before.getPropertiesMap().forEach(properties::put);
                properties.put(veto.property(), veto.value());
                expected.clearProperties();
                properties.forEach(expected::putProperties);
                expected.setX(before.getX()).setY(before.getY())
                        .setLastX(before.getX()).setLastY(before.getY()).clearLastPath();
            }
            var fogApproval = fog == null ? null : new FogApproval(zone, token);
            if (fogApproval != null) {
                dispatchFog(zone, token, fogApproval);
                if (fog.cancelAfterWaypoints()) {
                    terminalFog = zone.toDto();
                    terminal = before;
                    return;
                }
            }
            var approval = new NativeTokenDeltas.MovementPropertyApproval(
                    veto == null ? null : veto.property(), veto == null ? null : veto.value(),
                    fogApproval);
            vetoed = NativeMovementCommit.commit(zone, token, Set.of(tokenId), path, true,
                    ignored -> {}, () -> {}, approval);
            require(vetoed == (veto != null) && expected.build().equals(token.toDto()),
                    "Native commit did not reach an approved terminal state");
            if (fogApproval != null) {
                require(healthy(), "Owned session lost before final exposure");
                NativeContext.exposeApprovedMovement(fogApproval, zone, tokenId, null);
                terminalFog = zone.toDto();
            }
            terminal = expected.build();
        }

        NativeMutation.Reason terminal(NativeMutationRefresh.Snapshot snapshot) {
            if (!snapshot.orderedAfterWrites() || terminal == null || !terminal.equals(observed(snapshot.zone())))
                return NativeMutation.Reason.VERIFICATION_MISMATCH;
            if (fog != null && !verifiedFog(initialZone, terminalFog, snapshot.zone(), actor().getExposedAreaGUID()))
                return NativeMutation.Reason.VERIFICATION_MISMATCH;
            if (fog != null && fog.cancelAfterWaypoints()) return NativeMutation.Reason.WAYPOINTS_CANCELLED;
            return vetoed ? NativeMutation.Reason.VETO_HELD : NativeMutation.Reason.VERIFIED;
        }
    }

    private void validateWaypoints(Zone zone, Token token) {
        var cells = new ArrayList<CellPoint>();
        cells.add(path.getCellPath().getFirst());
        var goal = path.getCellPath().getLast();
        for (var action : fog.actions()) {
            var cell = action.cell();
            require(!cell.equals(cells.getFirst()) && !cell.equals(goal), "Cannot toggle route endpoints");
            if (action.add()) {
                require(!cells.contains(cell), "Waypoint already belongs to the approved route");
                cells.add(cell);
            } else {
                require(!cell.equals(cells.getLast()) && cells.remove(cell), "Expected a removable interior waypoint");
            }
        }
        cells.add(goal);
        require(cells.equals(path.getWayPointList()), "Waypoint actions differ from approved history");
        try (var walker = newWalker(zone, token)) {
            for (var action : fog.actions()) toggle(walker, action);
            requireSettledPath(walker);
        }
    }

    private ZoneWalker newWalker(Zone zone, Token token) {
        var walker = fog.walker().apply(zone, token);
        try {
            var start = path.getCellPath().getFirst();
            walker.setWaypoints(new CellPoint(start.x, start.y), new CellPoint(start.x, start.y));
            return walker;
        } catch (RuntimeException | LinkageError failure) {
            walker.close();
            throw failure;
        }
    }

    private static void toggle(ZoneWalker walker, WaypointAction action) {
        var cell = action.cell();
        require(walker.isWaypoint(cell) != action.add(), "Live waypoint does not match approval");
        walker.toggleWaypoint(cell);
        require(walker.isWaypoint(cell) == action.add(), "Native waypoint operation differs from approval");
    }

    private void requireSettledPath(ZoneWalker walker) {
        // The seed includes the native degenerate first segment. The endpoint is the last preview leg.
        var goal = path.getCellPath().getLast();
        walker.addWaypoints(new CellPoint(goal.x, goal.y));
        require(walker.getPath().toDto().equals(path.toDto()), "Native walker settled a different route");
    }

    private void dispatchFog(Zone zone, Token token, FogApproval approval) {
        var grid = zone.getGrid();
        var source = grid.convert(path.getCellPath().getFirst());
        var drag = token.getDragAnchor(zone);
        try (var walker = newWalker(zone, token)) {
            MapTool.serverCommand().startTokenMove(client.getPlayer().getName(), mapId, tokenId, Set.of(tokenId));
            for (var action : fog.actions()) {
                require(healthy(), "Owned session lost during waypoint execution");
                var anchor = grid.convert(action.cell());
                anchor.x += drag.x - source.x;
                anchor.y += drag.y - source.y;
                NativeContext.exposeApprovedMovement(approval, zone, tokenId, anchor);
                toggle(walker, action);
                MapTool.serverCommand().toggleTokenMoveWaypoint(mapId, tokenId, anchor);
            }
            if (!fog.cancelAfterWaypoints()) requireSettledPath(walker);
        }
        require(healthy(), "Owned session lost before drag completion");
        MapTool.serverCommand().stopTokenMove(mapId, tokenId);
    }

    private static boolean verifiedFog(ZoneDto initial, ZoneDto expected, ZoneDto server, GUID exposure) {
        if (expected == null || !expected.getExposedArea().equals(server.getExposedArea())
                || !expected.getExposedAreaMetaMap().equals(server.getExposedAreaMetaMap())) return false;
        var metadata = server.getExposedAreaMetaMap();
        var key = exposure.toString();
        return initial.getExposedAreaMetaMap().entrySet().stream()
                .allMatch(entry -> entry.getKey().equals(key) || entry.getValue().equals(metadata.get(entry.getKey())))
                && metadata.keySet().stream()
                .allMatch(id -> id.equals(key) || initial.getExposedAreaMetaMap().containsKey(id));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
