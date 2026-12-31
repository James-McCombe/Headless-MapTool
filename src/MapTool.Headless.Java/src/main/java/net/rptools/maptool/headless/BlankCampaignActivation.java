// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.events.ZoneActivated;
import net.rptools.maptool.client.events.ZoneLoaded;
import net.rptools.maptool.client.events.ZoneLoading;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.events.ZoneLoadedListener;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.util.ImageManager;

/** Windowless installation and activation of the virgin native campaign. */
final class BlankCampaignActivation {
    private final Campaign campaign;
    private final Zone zone;
    private Set<MD5Key> assetIds;

    private BlankCampaignActivation(Campaign campaign, Zone zone) {
        this.campaign = campaign;
        this.zone = zone;
    }

    static BlankCampaignActivation install(Campaign campaign) {
        requireBlank(campaign);
        var zone = MapTool.installDetachedStartupCampaign(campaign);
        if (zone == null) throw new IllegalStateException("No initial map in the blank campaign");
        return new BlankCampaignActivation(campaign, zone);
    }

    void activate() {
        var bus = new MapToolEventBus().getMainEventBus();
        bus.post(new ZoneLoading(zone));
        ImageManager.flush(zone.getAllAssetIds());
        NativeContext.installDetachedCampaign(campaign, zone);
        bus.post(new ZoneActivated(zone));

        // Desktop refreshes repositories before looking up legacy onCampaignLoad handlers.
        // The startup model has no repositories or tokens, so that lookup has no eligible targets.
        requireBlank(campaign);
        AssetManager.updateRepositoryList();
        assetIds = zoneAssets(zone);
    }

    Zone zone() { return zone; }

    void awaitImages(BooleanSupplier stopping) throws LoadFailure {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Map loading must not block the EDT");
        for (var id : assetIds) {
            if (stopping.getAsBoolean()) return;
            // The startup factory has already provisioned every required asset locally.
            if (!AssetManager.hasAssetInMemory(id))
                throw new LoadFailure("A startup map asset is unavailable in the native cache");
            var image = ImageManager.getImageAndWait(id);
            if (image == null || image == ImageManager.TRANSFERING_IMAGE || image == ImageManager.BROKEN_IMAGE)
                throw new LoadFailure("A startup map image did not decode");
        }
    }

    void finish() throws Exception {
        if (!EventQueue.isDispatchThread() || MapTool.getCampaign() != campaign
                || NativeContext.currentZone() != zone || campaign.getZone(zone.getId()) != zone
                || !assetIds.equals(zoneAssets(zone))) {
            throw new LoadFailure("Startup map changed during image loading");
        }
        requireBlank(campaign);
        new MapToolEventBus().getMainEventBus().post(new ZoneLoaded(zone));

        // Reuse the lookup performed by the renderer-bound listener. A virgin campaign
        // cannot dispatch handlers, even if a native listener changed the registry during startup.
        var targets = new LibraryManager().getLegacyEventTargets(ZoneLoadedListener.ON_CHANGE_MAP_CALLBACK).get();
        if (!targets.isEmpty()) throw new LoadFailure("Unexpected map callback in the blank campaign");
    }

    private static void requireBlank(Campaign campaign) {
        var zones = campaign.getZones();
        if (zones.size() != 1 || !zones.getFirst().getAllTokens().isEmpty()
                || !campaign.getRemoteRepositoryList().isEmpty()) {
            throw new IllegalStateException("Expected the virgin startup campaign without callback tokens or repositories");
        }
    }

    private static Set<MD5Key> zoneAssets(Zone zone) {
        return zone.getAllAssetIds().stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }

    static final class LoadFailure extends Exception {
        private LoadFailure(String message) {
            super(message);
        }
    }
}
