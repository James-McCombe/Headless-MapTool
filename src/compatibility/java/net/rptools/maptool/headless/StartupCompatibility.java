// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.Window;
import java.net.URI;
import javax.imageio.ImageIO;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.CampaignFactory;
import net.rptools.maptool.model.ZoneFactory;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;

/** Application-only assertions from Increment 8, followed by an unsaved default campaign. */
public final class StartupCompatibility {
  public static void main(String[] args) {
    int exit = 1;
    try {
      verify(args[0]);
      System.out.println("PASS shared startup, native resources, chat and default campaign");
      exit = 0;
    } catch (Throwable failure) {
      failure.printStackTrace(System.err);
    } finally {
      // Native image and asset workers live for the process lifetime.
      System.exit(exit);
    }
  }

  private static void verify(String version) throws Exception {
    IsolatedNetworkGuard.requireMode("offline");
    var root = OfflineBootstrap.requireEmptyDataDirectory();
    try (var logging = OfflineBootstrap.initialize()) {
      var engine = CampaignFactory.class.getProtectionDomain().getCodeSource().getLocation();
      var adapter = NativeAdapter.class.getProtectionDomain().getCodeSource().getLocation();
      check(URI.create(adapter.toString()).getPath().endsWith(".jar"), "packaged adapter");
      check(
          MapTool.class.getProtectionDomain().getCodeSource().getLocation().equals(adapter),
          "overlay precedence");
      check(!engine.equals(adapter), "external engine");
      check(version.equals(MapTool.getVersion()), "runtime version");
      check(
          MapTool.getParser() != null && !ImageIO.getUseCache(), "parser and memory-only ImageIO");
      var processor = MapTool.getChatProcessor();
      var libraries = new LibraryManager();
      int builtIns = libraries.getLibraries(LibraryType.BUILT_IN).size();
      check(
          builtIns > 0 && libraries.getLibraries(LibraryType.ADD_ON).isEmpty(),
          "passive libraries");
      MapTool.initializeHeadlessApplication();
      check(processor == MapTool.getChatProcessor(), "shared chat processor");
      check(libraries.getLibraries(LibraryType.BUILT_IN).size() == builtIns, "stable libraries");
      check(
          processor
              .process("Startup :)")
              .contains("cp://net/rptools/maptool/client/image/smiley/emsmile.png"),
          "native smiley translation");
      check(
          NativeContext.scopedOfflineCampaign() == null && NativeContext.currentZone() == null,
          "application has no campaign context");
      check(MapTool.getClient() == null && MapTool.getServer() == null, "no implicit session");
      check(MapTool.getFrame() == null && Window.getWindows().length == 0, "windowless startup");
      var campaign = OfflineBootstrap.createCampaign(root);
      check(
          campaign.getZones().size() == 1
              && ZoneFactory.DEFAULT_MAP_NAME.equals(campaign.getZones().getFirst().getName()),
          "native default zone");
      check(
          MapTool.getClient() == null
              && MapTool.getServer() == null
              && Window.getWindows().length == 0,
          "campaign creation must not start a session or window");
      System.out.println("Built-in libraries: " + builtIns);
    }
    check(IsolatedNetworkGuard.offlineNetworkChecks() == 0, "unexpected network access");
    check(IsolatedNetworkGuard.offlineProtectedWrites() == 0, "unexpected protected write");
  }

  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
