// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import net.rptools.maptool.client.AppUtil;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.CampaignFactory;
import net.rptools.maptool.model.ZoneFactory;
import net.rptools.maptool.model.drawing.DrawableTexturePaint;
import net.rptools.maptool.util.ImageManager;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory;

/** Native default campaign preparation for a fresh, caller-owned offline session. */
final class OfflineBootstrap {
    private static final int MAX_TEXTURE_BYTES = 8 * 1024 * 1024;
    private static final String GRASS_SHA256 = "e305a00823f88464cf284b47575b55f01346218773f97a80e2b1827b28daeb46";

    private OfflineBootstrap() {}

    static Path requireEmptyDataDirectory() throws IOException {
        var data = Path.of(System.getProperty("MAPTOOL_DATADIR")).toAbsolutePath().normalize();
        if (data.getParent() == null || !Files.isDirectory(data) || !data.equals(data.toRealPath())) {
            throw new IllegalArgumentException("Offline mode requires an owned data directory");
        }
        try (var children = Files.list(data)) {
            if (children.findAny().isPresent()) {
                throw new IllegalArgumentException("Offline mode requires an empty data directory");
            }
        }
        return data;
    }

    static LoggerContext initialize() {
        OfflinePreferencesFactory.install();
        var builder = ConfigurationBuilderFactory.newConfigurationBuilder();
        builder.setConfigurationName("native-offline");
        builder.add(builder.newAppender("diagnostics", "Console").addAttribute("target", "SYSTEM_ERR")
                .add(builder.newLayout("PatternLayout").addAttribute("pattern", "%level %logger - %msg%n")));
        builder.add(builder.newRootLogger(Level.INFO).add(builder.newAppenderRef("diagnostics")));
        var configuration = builder.build(false);
        configuration.getProperties().put("hostName", "headless-offline");
        var context = Configurator.initialize(OfflineBootstrap.class.getClassLoader(), configuration);
        if (context == null || context.getConfiguration() != configuration) {
            configuration.stop();
            throw new IllegalStateException("Offline logging configuration unavailable");
        }
        try {
            ImageIO.setUseCache(false);
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }

    static Campaign createCampaign(Path data) throws Exception {
        if (!AppUtil.getAppHome().toPath().toRealPath().equals(data)) {
            throw new IllegalStateException("Offline MapTool data root mismatch");
        }
        byte[] texture = readGrass();
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(texture));
        if (!GRASS_SHA256.equals(digest)) throw new IOException("Bundled Grasslands texture digest mismatch");
        var path = data.resolve("resource/Default/Textures/Grass.png");
        Files.createDirectories(path.getParent());
        Files.write(path, texture, StandardOpenOption.CREATE_NEW);

        AssetManager.setUsePersistentCache(false);
        var grass = Asset.createImageAsset(ZoneFactory.DEFAULT_MAP_NAME, texture);
        AssetManager.putAsset(grass);
        var local = AssetManager.getAsset(grass.getMD5Key());
        if (local == null || !Arrays.equals(texture, local.getData())) {
            throw new IllegalStateException("Grasslands texture missing from native cache");
        }
        var image = ImageManager.getImageAndWait(grass.getMD5Key());
        if (image == null || image == ImageManager.BROKEN_IMAGE || image == ImageManager.TRANSFERING_IMAGE) {
            throw new IllegalStateException("Grasslands texture could not be decoded");
        }

        var campaign = CampaignFactory.createBasicCampaign();
        var maps = campaign.getZones();
        if (maps.size() != 1 || !ZoneFactory.DEFAULT_MAP_NAME.equals(maps.getFirst().getName())
                || !(maps.getFirst().getBackgroundPaint() instanceof DrawableTexturePaint paint)
                || !grass.getMD5Key().equals(paint.getAssetId())) {
            throw new IllegalStateException("Native default map did not use the Grasslands texture");
        }
        LogManager.getLogger(OfflineBootstrap.class).info("Resolved native Grasslands texture {}", grass.getMD5Key());
        return campaign;
    }

    private static byte[] readGrass() throws IOException {
        var bundled = CampaignFactory.class.getClassLoader().getResourceAsStream("default_images.zip");
        if (bundled == null) throw new IOException("Bundled default images unavailable");
        try (var zip = new ZipInputStream(bundled)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory() || !entry.getName().equals("Textures/Grass.png")) continue;
                byte[] texture = zip.readNBytes(MAX_TEXTURE_BYTES + 1);
                if (texture.length == 0 || texture.length > MAX_TEXTURE_BYTES) {
                    throw new IOException("Bundled Grasslands texture exceeds the admitted size range");
                }
                return texture;
            }
        }
        throw new IOException("Bundled Grasslands texture unavailable");
    }
}
