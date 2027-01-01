// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.events.ZoneActivated;
import net.rptools.maptool.client.events.ZoneDeactivated;
import net.rptools.maptool.client.events.ZoneLoaded;
import net.rptools.maptool.client.events.ZoneLoading;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.events.ZoneLoadedListener;
import net.rptools.maptool.util.ImageManager;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.model.*;

/** Client-local map context, serialized with native campaign events on the EDT. */
final class NativeSelection {
    private Campaign campaign;
    private boolean reconciling;
    private Zone current;
    private CompletableFuture<Void> registrationLoad;
    private final Map<Zone, SelectionModel> models = new IdentityHashMap<>();

    NativeSelection() {
        new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(this);
    }

    @com.google.common.eventbus.Subscribe
    public void selectionChanged(SelectionModel.SelectionChanged event) {
        if (!reconciling && event.zone() == current) notifyChange();
    }

    private SelectionModel model() {
        if (current == null) throw new IllegalArgumentException("No current map");
        return models.computeIfAbsent(current, SelectionModel::new);
    }

    void installDetached(Campaign next, Zone initialZone) {
        models.clear();
        campaign = next;
        current = initialZone;
    }

    Zone currentZone() { return current; }

    void switchTo(Zone zone) {
        if (zone == null || campaign == null || campaign.getZone(zone.getId()) != zone)
            throw new IllegalArgumentException("Unknown map");
        if (current != zone) {
            current = zone;
            notifyChange();
        }
    }

    void activateRegisteredZone(MapToolClient client, Zone zone) {
        registrationLoad = activateZone(client, zone, false);
    }

    CompletableFuture<Void> activateReplacement(MapToolClient client, Zone zone) {
        models.clear();
        campaign = client.getCampaign();
        return activateZone(client, zone, true);
    }

    private CompletableFuture<Void> activateZone(MapToolClient client, Zone zone, boolean replacement) {
        var expectedCampaign = client.getCampaign();
        var old = current;
        var bus = new MapToolEventBus().getMainEventBus();
        var assets = zone.getAllAssetIds();
        var waiting = new HashSet<>(assets);
        var loaded = new CompletableFuture<Void>();

        bus.post(new ZoneLoading(zone));
        if (!replacement) ImageManager.flush(assets);
        switchTo(zone);
        if (old != null && old != zone) bus.post(new ZoneDeactivated(old));
        bus.post(new ZoneActivated(zone));

        Runnable finish = () -> {
            if (!waiting.isEmpty() || loaded.isDone()) return;
            if (MapTool.getClient() != client || client.getCampaign() != expectedCampaign
                    || expectedCampaign.getZone(zone.getId()) != zone || current != zone
                    || !client.getConnection().isAlive()) {
                loaded.completeExceptionally(new IllegalStateException("Active registered map changed during loading"));
                return;
            }
            try {
                bus.post(new ZoneLoaded(zone));
                if (!replacement) ZoneLoadedListener.dispatch(zone);
                loaded.complete(null);
            } catch (RuntimeException | LinkageError failure) {
                loaded.completeExceptionally(failure);
            }
        };

        for (var asset : assets) {
            var image = ImageManager.getImage(asset, (img, flags, x, y, width, height) -> {
                EventQueue.invokeLater(() -> {
                    if (replacement && img == ImageManager.BROKEN_IMAGE) {
                        loaded.completeExceptionally(new IllegalStateException("Replacement map image did not decode"));
                        return;
                    }
                    waiting.remove(asset);
                    finish.run();
                });
                return false;
            });
            if (replacement && image == ImageManager.BROKEN_IMAGE) {
                loaded.completeExceptionally(new IllegalStateException("Replacement map image did not decode"));
            }
            if (image != ImageManager.TRANSFERING_IMAGE) waiting.remove(asset);
        }
        // Like the desktop loaded event, this runs after the registration turn.
        if (waiting.isEmpty()) EventQueue.invokeLater(finish);
        return loaded;
    }

    CompletableFuture<Void> takeRegistrationLoad() {
        var load = registrationLoad;
        registrationLoad = null;
        return load;
    }

    SelectionModel existingSelection(Zone zone) {
        return models.get(zone);
    }

    SelectionModel selectionFor(Zone zone) {
        if (zone == null || campaign == null || campaign.getZone(zone.getId()) != zone)
            throw new IllegalArgumentException("No current map");
        return models.computeIfAbsent(zone, SelectionModel::new);
    }

    Map<String, Object> state() {
        return Map.of("mapId", current == null ? "" : current.getId().toString(),
                "tokenIds", current == null ? List.of() : model().getSelectedTokenIds().stream()
                        .map(GUID::toString).sorted().toList());
    }

    boolean hasCurrentMap(MapToolClient client) {
        return campaign == client.getCampaign() && current != null
                && campaign.getZone(current.getId()) == current;
    }

    private void notifyChange() {
        NativeAdapter.event("selection_changed", state());
    }

    void reconcile(MapToolClient client) {
        var next = client.getCampaign();
        var before = state();
        if (campaign != next) {
            campaign = next;
            models.clear();
            current = null;
            if (next.getLandingMapId() != null) current = next.getZone(next.getLandingMapId());
            if (current == null) current = next.getZones().stream().findFirst().orElse(null);
        } else {
            var old = current;
            models.entrySet().removeIf(e -> next.getZone(e.getKey().getId()) != e.getKey());
            if (old != null) current = next.getZone(old.getId());
            reconciling = true;
            try {
                for (var entry : models.entrySet()) {
                    var zone = entry.getKey();
                    var model = entry.getValue();
                    var missing = model.getSelectedTokenIds().stream()
                            .filter(id -> zone.getToken(id) == null).toList();
                    if (!missing.isEmpty()) model.removeTokensFromSelection(missing);
                }
            } finally {
                reconciling = false;
            }
        }
        if (!before.equals(state())) notifyChange();
    }

    private Zone resolve(JsonObject parameters) {
        var id = parameters.get("mapId").getAsJsonPrimitive();
        if (!id.isString()) throw new IllegalArgumentException("Invalid map");
        return campaign.getZones().stream().filter(z -> z.getId().toString().equals(id.getAsString()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown map"));
    }

    Object execute(MapToolClient client, String operation, JsonObject parameters) {
        reconcile(client);
        switch (operation) {
            case "get_current_map", "get_selected_tokens" -> { return state(); }
            case "set_current_map" -> {
                switchTo(resolve(parameters));
            }
            case "select_tokens" -> {
                var zone = resolve(parameters);
                if (zone != current) throw new IllegalArgumentException("Map is not current");
                var ids = new ArrayList<GUID>();
                for (var value : parameters.getAsJsonArray("tokenIds")) {
                    if (!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid token");
                    var id = GUID.valueOf(value.getAsString());
                    if (zone.getToken(id) == null) throw new IllegalArgumentException("Unknown token");
                    ids.add(id);
                }
                model().replaceSelection(ids);
            }
            case "clear_selection" -> {
                model().replaceSelection(List.of());
            }
            default -> throw new IllegalArgumentException("Unknown selection operation");
        }
        return state();
    }
}
