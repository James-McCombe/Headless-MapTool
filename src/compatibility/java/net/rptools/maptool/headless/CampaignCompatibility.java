// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import java.awt.EventQueue;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.CampaignFactory;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;
import net.rptools.maptool.model.zones.TokensAdded;
import net.rptools.maptool.model.zones.ZoneAdded;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.util.ImageManager;

/** Installs prepared native models through the same detached entry used by application IPC. */
public final class CampaignCompatibility {
  public static void main(String[] args) {
    int status = 1;
    try (var logging = NativeApplication.initialize()) {
      IsolatedNetworkGuard.requireMode("offline");
      check(args[0].equals(MapTool.getVersion()), "runtime version");
      var png = new ByteArrayOutputStream();
      ImageIO.write(new BufferedImage(5, 7, BufferedImage.TYPE_INT_RGB), "png", png);
      var asset = Asset.createImageAsset("Campaign fixture image", png.toByteArray());
      AssetManager.putAsset(asset);
      var image = ImageManager.getImageAndWait(asset.getMD5Key());
      check(image.getWidth() == 5 && image.getHeight() == 7, "native fixture image");
      // The public lookup can repopulate the active cache from MapTool's soft backup cache.
      var imageMap = ImageManager.class.getDeclaredField("imageMap");
      imageMap.setAccessible(true);
      var activeImages = (java.util.Map<?, ?>) imageMap.get(null);
      check(activeImages.get(asset.getMD5Key()) == image, "decoded image in native active cache");
      EventQueue.invokeAndWait(
          () -> {
            var first = fixture("A", "oldfixture");
            var second = fixture("B", "newfixture");
            first.getZone(first.getLandingMapId()).setMapAsset(asset.getMD5Key());
            verify(first, second);
          });
      check(AssetManager.getAsset(asset.getMD5Key()) == asset, "shared source asset retained");
      check(
          !activeImages.containsKey(asset.getMD5Key()), "retired image removed from active cache");
      check(IsolatedNetworkGuard.offlineNetworkChecks() == 0, "no network checks");
      check(IsolatedNetworkGuard.offlineProtectedWrites() == 0, "no protected writes");
      System.out.println(
          "PASS detached campaign DTOs, native zones and initiative, passive replacement and"
              + " disposal");
      status = 0;
    } catch (Throwable failure) {
      failure.printStackTrace(System.err);
    } finally {
      System.exit(status);
    }
  }

  private static Campaign fixture(String name, String namespace) {
    var campaign = CampaignFactory.createEmptyCampaign();
    campaign.initDefault();
    campaign.setName(name);
    var hidden = zone("Hidden", false);
    var landing = zone("Landing", true);
    var other = zone("Other", true);
    campaign.putZone(hidden);
    campaign.putZone(other);
    campaign.putZone(landing);
    // Native token construction consults the campaign's default property type.
    OfflineInventoryFixture.withOwnedModel(
        campaign,
        landing,
        () -> {
          var token = new Token();
          token.setName("Lib:" + namespace);
          token.setAllowURIAccess(true);
          landing.putToken(token);
        });
    var token = landing.getAllTokens().iterator().next();
    campaign.setLandingMapId(landing.getId());
    var dto = campaign.toDto().toBuilder();
    dto.addMacroButtonProperties(
        MacroButtonPropertiesDto.newBuilder()
            .setIndex(1)
            .setLabel("Fixture macro")
            .setCommand("[h: abort(0)]"));
    dto.addGmMacroButtonProperties(
        MacroButtonPropertiesDto.newBuilder()
            .setIndex(2)
            .setLabel("Fixture GM macro")
            .setCommand("[h: abort(0)]"));
    for (var z : dto.getZonesBuilderList()) {
      if (z.getId().equals(landing.getId().toString())) {
        z.getTokensBuilder(0)
            .putMacroProperties(
                1,
                MacroButtonPropertiesDto.newBuilder()
                    .setIndex(1)
                    .setLabel("onCampaignLoad")
                    .setCommand("[h: setProperty('UnexpectedCallback', 1)]")
                    .build());
        z.getInitiativeBuilder()
            .setCurrent(0)
            .setRound(4)
            .addTokens(
                TokenInitiativeDto.newBuilder()
                    .setTokenId(token.getId().toString())
                    .setHolding(true));
      }
    }
    var prepared = new java.util.concurrent.atomic.AtomicReference<Campaign>();
    OfflineInventoryFixture.withOwnedModel(
        campaign, landing, () -> prepared.set(Campaign.fromDto(dto.build())));
    return prepared.get();
  }

  private static Zone zone(String name, boolean visible) {
    var zone = new Zone();
    zone.setName(name);
    zone.setVisible(visible);
    zone.setWidth(320);
    zone.setHeight(480);
    zone.setUnitsPerCell(5);
    zone.setGrid(new SquareGrid());
    zone.getGrid().setSize(64);
    zone.setBackgroundPaint(new DrawableColorPaint(0));
    return zone;
  }

  private static void verify(Campaign first, Campaign second) {
    var parser = MapTool.getParser();
    var chat = MapTool.getChatProcessor();
    var manager = new LibraryManager();
    var bus = new MapToolEventBus().getMainEventBus();
    var observations = new Observations();
    var firstDto = first.toDto();
    var secondDto = second.toDto();
    var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
    bus.register(observations);
    try {
      check(
          MapTool.getCampaign() == null && NativeContext.currentZone() == null,
          "application has no campaign");
      var hidden = first.getZones().stream().filter(z -> !z.isVisible()).findFirst().orElseThrow();
      MapTool.setCampaign(first, hidden.getId());
      var landing = first.getZone(first.getLandingMapId());
      var token = landing.getAllTokens().iterator().next();
      check(
          MapTool.getCampaign() == first && NativeContext.currentZone() == landing,
          "landing rejected hidden override");
      check(
          NativeContext.zones().size() == 3 && NativeContext.zoneById(landing.getId()) == landing,
          "native zone registration");
      check(
          landing.getGrid().getSize() == 64
              && landing.getWidth() == 320
              && landing.getHeight() == 480
              && landing.getUnitsPerCell() == 5,
          "native geometry");
      check(
          first.getMacroButtonPropertiesArray().size() == 1
              && first.getGmMacroButtonPropertiesArray().size() == 1
              && first.getCampaignProperties().getDefaultTokenPropertyType() != null,
          "properties and macro tables");
      check(
          NativeContext.currentInitiativeList().getRound() == 4
              && NativeContext.currentInitiativeList().getCurrent() == 0
              && NativeContext.currentInitiativeList().getToken(0) == token,
          "initiative and token identity");
      check(
          library(manager, "oldfixture") && !library(manager, "newfixture"),
          "passive token registration");
      check(token.getProperty("UnexpectedCallback") == null, "no campaign-load macro");
      var selection = NativeContext.selection(landing);
      check(NativeContext.selection(landing) == selection, "reused native selection model");
      store.createNamespace("test", "campaign-a").join();
      MapTool.setCampaign(first, null);
      check(
          store.hasPropertyNamespace("test", "campaign-a").join() && observations.zones.size() == 3,
          "same model install is a no-op");

      var other =
          second.getZones().stream()
              .filter(z -> z.getName().equals("Other"))
              .findFirst()
              .orElseThrow();
      MapTool.setCampaign(second, other.getId());
      check(
          MapTool.getCampaign() == second && NativeContext.currentZone() == other,
          "visible explicit map wins");
      check(
          NativeContext.zoneById(landing.getId()) == null
              && NativeContext.selected(other).isEmpty(),
          "stale zone and selection removed");
      try {
        NativeContext.selection(landing);
        throw new AssertionError("stale selection model accepted");
      } catch (IllegalArgumentException expected) {
        // Old zones no longer belong to the current selection.
      }
      check(
          !library(manager, "oldfixture") && library(manager, "newfixture"),
          "only new campaign token library available");
      check(manager.getLibraries(LibraryType.ADD_ON).isEmpty(), "no add-on activation");
      check(
          !store.hasPropertyNamespace("test", "campaign-a").join(),
          "old campaign datastore cleared");
      check(
          observations.zones.size() == 6 && observations.tokenEvents == 6,
          "native addition events from each installation");
      check(
          first.toDto().equals(firstDto) && second.toDto().equals(secondDto),
          "campaign DTOs preserved");
      check(
          MapTool.getParser() == parser && MapTool.getChatProcessor() == chat,
          "application service identity");
      check(library(manager, "net.rptools.simpleStatSheet"), "bundled native library retained");
      check(
          MapTool.getClient() == null
              && MapTool.getServer() == null
              && Window.getWindows().length == 0,
          "no session or renderer");
      var fallback = CampaignFactory.createEmptyCampaign();
      var onlyHidden = zone("Only hidden", false);
      fallback.putZone(onlyHidden);
      fallback.setLandingMapId(onlyHidden.getId());
      MapTool.setCampaign(fallback, null);
      check(NativeContext.currentZone() == null, "no visible map");
      var visible = zone("Fallback", true);
      var withFallback = new Campaign(fallback);
      withFallback.putZone(visible);
      MapTool.setCampaign(withFallback, null);
      check(NativeContext.currentZone() == visible, "first visible fallback");
    } catch (Exception failure) {
      throw new AssertionError(failure);
    } finally {
      bus.unregister(observations);
      MapTool.setCampaign(null, null);
      check(
          MapTool.getCampaign() == null && NativeContext.currentZone() == null,
          "detached state released");
    }
  }

  private static boolean library(LibraryManager manager, String name) {
    try {
      return manager.getLibrary(URI.create("lib://" + name).toURL()).join().isPresent();
    } catch (java.net.MalformedURLException failure) {
      throw new AssertionError(failure);
    }
  }

  public static final class Observations {
    final List<Zone> zones = new ArrayList<>();
    int tokenEvents;

    @Subscribe
    public void zoneAdded(ZoneAdded event) {
      zones.add(event.zone());
      check(
          MapTool.getCampaign().getZone(event.zone().getId()) == event.zone(),
          "model installed before event");
    }

    @Subscribe
    public void tokensAdded(TokensAdded event) {
      tokenEvents++;
    }
  }

  private static void check(boolean condition, String description) {
    if (!condition) throw new AssertionError(description);
  }
}
