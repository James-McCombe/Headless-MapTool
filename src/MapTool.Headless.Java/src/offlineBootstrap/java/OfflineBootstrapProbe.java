// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.AppUtil;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.CampaignFactory;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.TokenProperty;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.ZoneFactory;
import net.rptools.maptool.model.drawing.DrawableTexturePaint;
import net.rptools.maptool.util.ImageManager;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory;

/** Exercises only the prerequisites and the native unsaved campaign factory. */
public final class OfflineBootstrapProbe {
    private static final int MAX_TEXTURE_BYTES = 8 * 1024 * 1024;

    public static void main(String[] args) {
        int exitCode = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"),
                    "Headless runtime flags required");
            require(IsolatedPreferencesFactory.isActive(), "In-memory Preferences factory required");
            require(args.length == 1, "Select one bootstrap check");
            if (Boolean.getBoolean("isolated.imageIoMemoryCache")) {
                // Mirror desktop's memory-only ImageIO setup before native image consumers initialize.
                ImageIO.setUseCache(false);
                require(!ImageIO.getUseCache(), "ImageIO disk cache remained enabled");
            }
            if (Boolean.getBoolean("isolated.sessionLocalLogging")) {
                initializeSessionLogging();
            }
            switch (args[0]) {
                case "write-preferences" -> checkPreferences(true);
                case "read-preferences" -> checkPreferences(false);
                case "asset", "campaign" -> {
                    var grass = prepareGrass();
                    if (args[0].equals("campaign")) {
                        require(!EventQueue.isDispatchThread(), "Factory must run off the EDT");
                        var campaign = CampaignFactory.createBasicCampaign();
                        EventQueue.invokeAndWait(() -> checkCampaign(campaign, grass));
                    }
                }
                default -> throw new IllegalArgumentException("Unknown bootstrap check");
            }
            require(Window.getWindows().length == 0, "Unexpected AWT window");
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0, "Unexpected Java networking check");
            require(IsolatedNetworkGuard.offlineProtectedWrites() == 0, "Unexpected protected Java write");
            System.out.printf("PASS %s windows=0 networkChecks=0 protectedWrites=0%n", args[0]);
            exitCode = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(exitCode);
    }

    private static void initializeSessionLogging() {
        var builder = ConfigurationBuilderFactory.newConfigurationBuilder();
        builder.setConfigurationName("offline-bootstrap");
        builder.add(builder.newAppender("diagnostics", "Console")
                .addAttribute("target", "SYSTEM_ERR")
                .add(builder.newLayout("PatternLayout").addAttribute("pattern", "%level %logger - %msg%n")));
        builder.add(builder.newRootLogger(Level.INFO).add(builder.newAppenderRef("diagnostics")));
        var configuration = builder.build(false);
        // LoggerContext derives hostName only when its context properties lack this entry.
        configuration.getProperties().put("hostName", "headless-offline");
        var context = Configurator.initialize(OfflineBootstrapProbe.class.getClassLoader(), configuration);
        require(context != null && LogManager.getContext(false) == context && context.getConfiguration() == configuration,
                "Session Log4j configuration was not selected");
        LogManager.getLogger(OfflineBootstrapProbe.class).info("Session-local bootstrap diagnostics active");
    }

    private static void checkPreferences(boolean write) throws Exception {
        var user = java.util.prefs.Preferences.userRoot().node("headless-bootstrap-probe");
        var system = java.util.prefs.Preferences.systemRoot().node("headless-bootstrap-probe");
        require(user.get("marker", null) == null && system.get("marker", null) == null,
                "Unexpected preferences from another process");
        require(AppPreferences.defaultGridSize.get() == 100, "Expected fresh native default grid size");
        if (write) {
            user.put("marker", "user");
            system.put("marker", "system");
            AppPreferences.defaultGridSize.set(73);
            user.flush();
            system.flush();
            require(user.get("marker", "").equals("user") && system.get("marker", "").equals("system"),
                    "User and system preferences were not isolated");
            require(AppPreferences.defaultGridSize.get() == 73, "Native preference write was not visible locally");
        }
        System.out.printf("PREFERENCES factory=%s gridSize=%d markerPresent=%b%n",
                System.getProperty("java.util.prefs.PreferencesFactory"), AppPreferences.defaultGridSize.get(),
                user.get("marker", null) != null);
    }

    private static Asset prepareGrass() throws Exception {
        require(!EventQueue.isDispatchThread(), "Asset preparation must run off the EDT");
        var data = Path.of(System.getProperty("MAPTOOL_DATADIR")).toRealPath();
        require(AppUtil.getAppHome().toPath().toRealPath().equals(data), "MapTool data root mismatch");
        byte[] texture = readGrass();
        var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(texture));
        require(sha.equals("e305a00823f88464cf284b47575b55f01346218773f97a80e2b1827b28daeb46"),
                "Bundled grass texture digest mismatch");
        var grassPath = data.resolve("resource/Default/Textures/Grass.png");
        Files.createDirectories(grassPath.getParent());
        Files.write(grassPath, texture, java.nio.file.StandardOpenOption.CREATE_NEW);

        // Preload the native local cache before ZoneFactory waits on image resolution.
        // Its asynchronous loader otherwise falls through to server-backed retrieval on a miss.
        AssetManager.setUsePersistentCache(false);
        var grass = Asset.createImageAsset(ZoneFactory.DEFAULT_MAP_NAME, texture);
        AssetManager.putAsset(grass);
        var local = AssetManager.getAsset(grass.getMD5Key());
        require(local != null && Arrays.equals(texture, local.getData()), "Grass texture absent from native cache");
        var decoded = ImageManager.getImageAndWait(grass.getMD5Key());
        require(decoded != null && decoded != ImageManager.BROKEN_IMAGE
                && decoded != ImageManager.TRANSFERING_IMAGE, "Native grass image failed to resolve");
        System.out.printf("GRASS sha256=%s assetId=%s bytes=%d width=%d height=%d%n",
                sha, grass.getMD5Key(), texture.length, decoded.getWidth(), decoded.getHeight());
        return grass;
    }

    private static byte[] readGrass() throws IOException {
        var bundled = CampaignFactory.class.getClassLoader().getResourceAsStream("default_images.zip");
        if (bundled == null) throw new IOException("Bundled default_images.zip is missing");
        try (var zip = new ZipInputStream(bundled)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory() || !entry.getName().equals("Textures/Grass.png")) continue;
                byte[] bytes = zip.readNBytes(MAX_TEXTURE_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_TEXTURE_BYTES) {
                    throw new IOException("Bundled Grass.png exceeds the admitted size range");
                }
                return bytes;
            }
        }
        throw new IOException("Bundled Textures/Grass.png is missing");
    }

    private static void checkCampaign(Campaign campaign, Asset grass) {
        require(EventQueue.isDispatchThread(), "Campaign inspection must run on the EDT");
        var maps = campaign.getZones();
        require(campaign.getId() != null && maps.size() == 1 && campaign.getLandingMapId() == null,
                "Native campaign identity or map inventory mismatch");
        var zone = maps.getFirst();
        require(zone.getId() != null && campaign.getZone(zone.getId()) == zone
                && ZoneFactory.DEFAULT_MAP_NAME.equals(zone.getName()), "Native Grasslands map identity mismatch");
        require(zone.getAllTokens().isEmpty(), "Unexpected native default tokens");
        var grid = zone.getGrid();
        require(grid instanceof SquareGrid && grid.getSize() == 100 && zone.getUnitsPerCell() == 5
                && grid.getOffsetX() == 0 && grid.getOffsetY() == 0, "Unexpected native default grid");
        require(zone.isVisible() && !zone.hasFog() && zone.getVisionType() == Zone.VisionType.OFF
                && zone.getTokenVisionDistance() == 1000, "Unexpected native default visibility or vision");
        require(zone.getBackgroundPaint() instanceof DrawableTexturePaint texture
                && texture.getAssetId().equals(grass.getMD5Key()), "Native map did not use the bundled texture");
        var properties = campaign.getCampaignProperties();
        var basic = properties.getTokenTypeMap().get("Basic");
        require(basic != null && basic.size() == 12 && basic.stream().map(TokenProperty::getName)
                .toList().containsAll(java.util.List.of("Strength", "HP", "Description"))
                && properties.getTokenStatesMap().containsKey("Dead")
                && properties.getTokenBarsMap().containsKey("Health"), "Native default campaign properties missing");
        System.out.printf(
                "CAMPAIGN id=%s mapId=%s maps=1 name=%s landingMapId=unset tokens=0 "
                        + "grid=%s gridSize=%d offset=0,0 units=%.1f visible=true fog=false vision=%s "
                        + "visionDistance=%d textureId=%s basicProperties=%d%n",
                campaign.getId(), zone.getId(), zone.getName(), grid.getClass().getSimpleName(), grid.getSize(),
                zone.getUnitsPerCell(), zone.getVisionType(), zone.getTokenVisionDistance(), grass.getMD5Key(), basic.size());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
