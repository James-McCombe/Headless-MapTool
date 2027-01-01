// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.List;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ui.zone.FogUtil;
import net.rptools.maptool.client.ui.zone.PlayerView;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.client.ui.zone.ZoneView;
import net.rptools.maptool.client.ui.zone.ZoneViewModel;
import net.rptools.maptool.language.I18N;
import net.rptools.maptool.client.ui.zone.renderer.ZoneRenderer;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.parser.ParserException;

/** Native model access shared by adapted interpreter call sites and desktop renderers. */
public final class NativeContext {
    private static final ThreadLocal<NativePersonalMovement.FogApproval> movementFog = new ThreadLocal<>();

    private NativeContext() {}

    public static boolean headless() { return Boolean.getBoolean("maptool.stageOne"); }

    public static boolean usesOfflineMacroPreferences() {
        return OfflineLibraryActivation.inCallback() || OfflineReviewedMacro.inNativeDispatch();
    }

    public static boolean usesOfflineTooltipPreferences() {
        return usesOfflineMacroPreferences() || DetachedLibraryRegistration.inLinkedCallback()
                || (OfflineLibraryActivation.initializedOnEdt() && MapTool.getClient() == null);
    }

    public static Campaign scopedOfflineCampaign() {
        return OfflineInventoryFixture.currentCampaign();
    }

    public static void installDetachedCampaign(Campaign campaign, Zone initialZone) {
        NativeAdapter.selection.installDetached(campaign, initialZone);
    }

    public static Zone currentZone() {
        var offline = OfflineInventoryFixture.currentMap();
        if (offline != null) return offline;
        if (headless()) return NativeAdapter.selection.currentZone();
        var renderer = MapTool.getFrame().getCurrentZoneRenderer();
        return renderer == null ? null : renderer.getZone();
    }

    public static List<Zone> zones() {
        var campaign = OfflineLibraryActivation.callbackCampaign();
        if (campaign != null) return campaign.getZones();
        if (headless()) return MapTool.getCampaign().getZones();
        return MapTool.getFrame().getZoneRenderers().stream().map(ZoneRenderer::getZone).toList();
    }

    public static Zone zoneByName(String name) {
        if (headless()) return zones().stream().filter(z -> name.equals(z.getName())).findFirst().orElse(null);
        var renderer = MapTool.getFrame().getZoneRenderer(name);
        return renderer == null ? null : renderer.getZone();
    }

    public static Zone zoneById(GUID id) {
        var campaign = OfflineLibraryActivation.callbackCampaign();
        if (campaign != null) return campaign.getZone(id);
        if (headless()) return MapTool.getCampaign().getZone(id);
        var renderer = MapTool.getFrame().getZoneRenderer(id);
        return renderer == null ? null : renderer.getZone();
    }

    public static void switchMap(Zone zone) {
        if (headless()) NativeAdapter.selection.switchTo(zone);
        else MapTool.getFrame().setCurrentZoneRenderer(MapTool.getFrame().getZoneRenderer(zone));
    }

    public static void checkZoneRegistration(Zone zone, boolean activate) {
        var client = MapTool.getClient();
        if (!EventQueue.isDispatchThread() || usesOfflineMacroPreferences() || client == null
                || client.getState() != MapToolClient.State.Connected || client.getConnection() == null
                || !client.getConnection().isAlive() || NativeEvents.synchronizing()) {
            throw new IllegalStateException(new ParserException("Native zone registration requires an active session"));
        }
        if (client.getCampaign().getZone(zone.getId()) != null) {
            throw new IllegalStateException(new ParserException("Native zone identity is already registered"));
        }
        if (activate) {
            for (var id : zone.getAllAssetIds()) {
                var asset = AssetManager.getAsset(id);
                if (asset == null || asset.getData() == null || asset.getData().length == 0) {
                    throw new IllegalStateException(new ParserException("Active map asset is unavailable locally"));
                }
            }
        }
    }

    public static void reconcileRegisteredZones() {
        LibraryManager.reconcilePassiveTokens();
        NativeAdapter.selection.reconcile(MapTool.getClient());
    }

    public static void activateRegisteredZone(Zone zone) {
        NativeAdapter.selection.activateRegisteredZone(MapTool.getClient(), zone);
    }

    public static SelectionModel selection(Zone zone) {
        if (headless()) return NativeAdapter.selection.selectionFor(zone);
        return MapTool.getFrame().getZoneRenderer(zone).getSelectionModel();
    }

    public static boolean canViewZone(Zone zone) {
        var client = MapTool.getClient();
        return client != null && client.getCampaign() != null
                && client.getCampaign().getZone(zone.getId()) == zone
                && (client.getPlayer().isGM() || zone.isVisible());
    }

    public static PlayerView playerView(Zone zone) {
        if (!headless()) return MapTool.getFrame().getZoneRenderer(zone).getPlayerView();
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Native model thread required");
        if (!canViewZone(zone)) throw new IllegalArgumentException("Unknown map");
        return ZoneViewModel.makePlayerView(zone, MapTool.getPlayer().getEffectiveRole(),
                NativeAdapter.selection.existingSelection(zone));
    }

    /** Obtain a calculation-scoped view on the EDT, or the renderer's own desktop view. */
    public static ZoneView calculationView(Zone zone, String functionName) throws ParserException {
        if (!headless()) return MapTool.getFrame().getZoneRenderer(zone).getZoneView();
        requireCalculationZone(zone, functionName);
        return ZoneView.forCalculation(zone);
    }

    public static void requireCalculationZone(Zone zone, String functionName) throws ParserException {
        if (!headless()) return;
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Native model thread required");
        if (!canViewZone(zone))
            throw new ParserException(I18N.getText("macro.function.general.noPerm", functionName));
    }

    public static void requireFogWriteZone(Zone zone, String functionName) throws ParserException {
        requireCalculationZone(zone, functionName);
        var client = MapTool.getClient();
        if (usesOfflineMacroPreferences() || client == null
                || client.getState() != MapToolClient.State.Connected || client.getConnection() == null
                || !client.getConnection().isAlive() || NativeEvents.synchronizing()) {
            throw new ParserException("Native fog update requires an active session");
        }
    }

    public static void requireCalculationToken(Zone zone, Token token, String functionName)
            throws ParserException {
        if (headless() && zone.getToken(token.getId()) != token) {
            throw new ParserException(I18N.getText("macro.function.general.unknownToken", functionName, token.getId()));
        }
    }

    /** Initiating-client reveal before a native waypoint toggle in an owned personal session. */
    static void exposeMovementWaypoint(Zone zone, Set<GUID> selected, ZonePoint anchor)
            throws ParserException {
        var eligible = movementExposureTargets(zone, selected, "waypoint exposure");
        if (eligible.isEmpty()) return;
        var view = calculationView(zone, "waypoint exposure");
        FogUtil.exposeVisibleAreaAtWaypoint(zone, eligible, anchor, view::flush,
                token -> view.getVisibleArea(token, playerView(zone)));
    }

    /** Evaluate final reveal from the settled native token state on the initiating model thread. */
    static void exposeAfterMovement(Zone zone, Set<GUID> selected) throws ParserException {
        var eligible = movementExposureTargets(zone, selected, "final movement exposure");
        if (eligible.isEmpty()) return;
        var view = calculationView(zone, "final movement exposure");
        FogUtil.exposeAfterMovement(zone, eligible, view, () -> playerView(zone), view::flush);
    }

    private static Set<GUID> movementExposureTargets(Zone zone, Set<GUID> selected, String operation)
            throws ParserException {
        if (!headless() || !MapTool.isPersonalServer() || !MapTool.getPlayer().isGM())
            throw new IllegalStateException("Native movement exposure requires a Headless personal GM session");
        requireFogWriteZone(zone, operation);
        return FogUtil.movementExposureTokens(zone, selected, true);
    }

    static void exposeApprovedMovement(NativePersonalMovement.FogApproval approval, Zone zone,
                                       GUID tokenId, ZonePoint waypoint) {
        if (!EventQueue.isDispatchThread() || movementFog.get() != null)
            throw new IllegalStateException("Invalid movement exposure scope");
        movementFog.set(approval);
        try {
            if (waypoint == null) exposeAfterMovement(zone, Set.of(tokenId));
            else exposeMovementWaypoint(zone, Set.of(tokenId), waypoint);
        } catch (ParserException failure) {
            throw new IllegalStateException("Native movement exposure did not complete", failure);
        } finally {
            movementFog.remove();
        }
    }

    public static boolean orderedMovementExposure(GUID zone, Set<GUID> tokens) {
        var approval = movementFog.get();
        if (approval == null) return false;
        if (!approval.permitsExposure(zone, tokens)) throw new IllegalStateException("Unapproved movement exposure target");
        return true;
    }

    public static boolean orderedMovementExposureMetadata(GUID zone, GUID exposure) {
        var approval = movementFog.get();
        if (approval == null) return false;
        if (!approval.permitsMetadata(zone, exposure)) throw new IllegalStateException("Unapproved movement exposure history");
        return true;
    }

    public static Token headlessImpersonatedToken(Zone zone) {
        var token = MapTool.getHeadlessImpersonatedToken();
        return zone != null && token != null && zone.getToken(token.getId()) == token ? token : null;
    }

    public static List<Token> selected(Zone zone) {
        if (zone == null) return List.of();
        if (!headless()) return MapTool.getFrame().getZoneRenderer(zone).getSelectedTokensList();
        return selection(zone).getSelectedTokenIds().stream().map(zone::getToken)
                .filter(java.util.Objects::nonNull).toList();
    }

    public static Token tokenById(GUID id) {
        if (id == null) return null;
        var current = currentZone();
        var token = current == null ? null : current.getToken(id);
        if (token != null) return token;
        for (var zone : zones()) {
            token = zone.getToken(id);
            if (token != null) return token;
        }
        return null;
    }

    /** Read the selected map's live initiative list, including its pre-commit state during callbacks. */
    public static InitiativeList currentInitiativeList() {
        var zone = currentZone();
        if (zone == null || zoneById(zone.getId()) != zone)
            throw new IllegalStateException("No current campaign map for initiative");
        return zone.getInitiativeList();
    }

    /** Obtain the model zone for a native function that needs no graphical state. */
    public static Zone tokenZone(Token token) throws ParserException {
        if (!headless()) return token.getZoneRenderer().getZone();
        try {
            return requireTokenZone(MapTool.getCampaign(), token);
        } catch (IllegalStateException failure) {
            throw new ParserException(failure.getMessage());
        }
    }

    /** Resolve the exact token object on one campaign map. A detached token has no owner. */
    static Zone requireTokenZone(Campaign campaign, Token token) {
        if (campaign == null || token == null || token.getId() == null)
            throw new IllegalStateException("Token has no owning campaign map");
        Zone owner = null;
        for (var zone : campaign.getZones()) {
            var candidate = zone.getToken(token.getId());
            if (candidate == null) continue;
            if (candidate != token || owner != null)
                throw new IllegalStateException("Ambiguous or stale token identity");
            owner = zone;
        }
        if (owner == null || campaign.getZone(owner.getId()) != owner)
            throw new IllegalStateException("Token has no owning campaign map");
        return owner;
    }

    /** Resolve the exact token object on one campaign map and preserve all initiative occurrences. */
    public static List<InitiativeList.TokenInitiative> tokenInitiatives(Token token) {
        Zone owner = null;
        for (var zone : zones()) {
            var candidate = zone.getToken(token.getId());
            if (candidate == null) continue;
            if (candidate != token || owner != null)
                throw new IllegalStateException("Ambiguous or stale initiative token");
            owner = zone;
        }
        if (owner == null) throw new IllegalStateException("Initiative token has no campaign map");
        var list = owner.getInitiativeList();
        return list.indexOf(token).stream().map(list::getTokenInitiative).toList();
    }
}
