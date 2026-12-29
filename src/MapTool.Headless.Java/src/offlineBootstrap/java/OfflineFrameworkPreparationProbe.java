// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import net.rptools.lib.MD5Key;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.CampaignProperties;
import net.rptools.maptool.model.gamedata.OfflineMemoryDataStore;

/** Verifies native setup and preparation without registering or executing the framework. */
public final class OfflineFrameworkPreparationProbe {
    private static final String PROPERTIES_SHA = "5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8";
    private static final String PNG_KEY = "53d79c5d327e02fb0f130c91a9ccb6b2";

    public static void main(String[] args) {
        int status = 1;
        try {
            run(args);
            status = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            phase("probe failed");
        }
        System.exit(status);
    }

    private static void run(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                    IsolatedNetworkGuard.offlineNetworkChecks(), IsolatedNetworkGuard.offlineProtectedWrites());
        }));
        phase("reviewed input verification begin");
        var propertiesFile = Path.of(args[0]).toRealPath();
        var frameworkFile = Path.of(args[1]).toRealPath();
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        verifyDigest(propertiesFile, PROPERTIES_SHA);
        verifyDigest(frameworkFile, OfflineLibraryPreparation.REVIEWED_FRAMEWORK.sha256());
        phase("offline bootstrap begin");
        try (var logging = OfflineBootstrap.initialize()) {
            phase("offline bootstrap complete; native campaign creation begin");
            var campaign = OfflineBootstrap.createCampaign(data);
            phase("native campaign creation complete");
            var map = campaign.getZones().getFirst();
            phase("campaign properties archive loading begin");
            var properties = loadLocalProperties(propertiesFile);
            phase("campaign properties archive loading complete; property and sight installation begin");
            EventQueue.invokeAndWait(() -> campaign.replaceCampaignProperties(properties));
            phase("property and sight installation complete; initial native postconditions begin");
            var relevant = Set.of("PZ2E_Character", "PZ2E_Item", "PZ2E_Hazard");
            require(campaign.getTokenTypeMap().keySet().containsAll(relevant), "Missing PF2e property types");
            require(properties.getSightTypes().get("Darkvision").isPresent()
                    && properties.getSightTypes().get("Greater Darkvision").isPresent()
                    && properties.getSightTypes().get("Low-light").isPresent(), "Missing PF2e sights");
            var store = OfflineMemoryDataStore.create();
            require(store.getPropertyTypes().get(5, TimeUnit.SECONDS).isEmpty(), "Expected an empty native datastore");
            var before = campaign.toDto();
            phase("initial native postconditions complete");
            var session = new OfflineLibraryPreparation(campaign, data);
            var identity = OfflineLibraryPreparation.REVIEWED_FRAMEWORK;
            try {
                try {
                    session.prepareActivationFixture(frameworkFile, identity, campaign.getId().toString());
                    throw new AssertionError("Preparation profile unexpectedly granted activation");
                } catch (IOException expected) {
                    require(expected.getMessage().contains("preparation only"), "Unexpected activation rejection");
                }
                phase("activation rejection verified; framework archive validation and native import begin");
                var prepared = session.prepare(frameworkFile, identity, campaign.getId().toString());
                phase("framework archive validation and AddOnLibrary construction complete; bundled resource checks begin");
                var library = prepared.library();
                var namespace = library.getNamespace().get(5, TimeUnit.SECONDS);
                require("ca.pz2e".equals(namespace) && "0.16.1".equals(library.getVersion().get(5, TimeUnit.SECONDS)),
                        "Native imported library identity differs");
                require(!AssetManager.hasAssetInMemory(library.getAssetKey()), "Archive was globally published");
                require(prepared.storedMacros().containsAll(Set.of("onFirstInit", "onInit", "Spawn_NPC", "Spawn_Item",
                        "Inventory_Form_To_JS")), "Missing expected native macro inventory");
                URL text = resource(namespace, "data/system.txt");
                require("pf2e".equals(library.readAsString(text).get(5, TimeUnit.SECONDS).strip()),
                        "Native bundled system resource differs");
                phase("system text resolved; inventory JS resolution begin");
                var script = library.readAsString(resource(namespace, "script/Inventory/view_inventory.js"))
                        .get(5, TimeUnit.SECONDS);
                require(script.contains("ca.pz2e.view_inventory"), "Native JS resource differs");
                phase("inventory JS resolved; NPC PNG resolution begin");
                try (var png = library.read(resource(namespace, "image/NPCDefault.png")).get(5, TimeUnit.SECONDS)) {
                    require(PNG_KEY.equals(new MD5Key(png).toString()), "Native PNG asset differs");
                }
                phase("bundled resources resolved; native postcondition inspection begin");
                require(store.getPropertyTypes().get(5, TimeUnit.SECONDS).isEmpty(), "Preparation populated a datastore");
                require(campaign.toDto().equals(before) && map.getAllTokens().isEmpty()
                        && Window.getWindows().length == 0, "Preparation changed native state or opened a window");
                var sights = new TreeSet<String>();
                for (var sight : properties.getSightTypes()) sights.add(sight.getName());
                System.out.println(new com.google.gson.Gson().toJson(Map.of(
                        "campaignId", campaign.getId().toString(), "mapId", map.getId().toString(),
                        "mapName", map.getName(), "vision", map.getVisionType().name(), "fog", map.hasFog(),
                        "gridSize", map.getGrid().getSize(), "tokens", map.getAllTokens().size(),
                        "propertyTypes", new TreeSet<>(campaign.getTokenTypeMap().keySet()), "sights", sights,
                        "library", Map.of("namespace", namespace, "version", "0.16.1", "assetKey", prepared.nativeAssetKey(),
                                "prepared", true, "registered", false, "initialized", false,
                                "publicMacros", prepared.storedMacros().size(), "resourceChecks", Set.of("text", "js", "png")))));
            } finally {
                phase("prepared-library cleanup begin");
                EventQueue.invokeAndWait(session::close);
                phase("prepared-library cleanup complete");
            }
            try (var files = Files.list(data)) {
                require(files.noneMatch(path -> path.getFileName().toString().startsWith("offline-library-")),
                        "Staged archive was retained");
            }
            require(IsolatedNetworkGuard.offlineNetworkChecks() == 0 && IsolatedNetworkGuard.offlineProtectedWrites() == 0,
                    "Guard reported unexpected I/O");
        }
        phase("probe complete");
    }

    /** Use the pinned native packed-model and asset readers without the desktop server upload. */
    private static CampaignProperties loadLocalProperties(Path path) throws Exception {
        try (var pack = new PackedFile(path.toFile())) {
            phase("packed-model deserialization begin");
            var properties = (CampaignProperties) pack.getContent();
            phase("packed-model deserialization complete; local property asset preparation begin");
            pack.getXStream().processAnnotations(Asset.class);
            for (var key : properties.getAllImageAssets()) {
                if (key == null || AssetManager.hasAssetInMemory(key)) continue;
                var asset = pack.getAsset("assets/" + key);
                if (asset.getData() == null || asset.getData().length < 4) {
                    try (var image = pack.getFileAsInputStream("assets/" + key + "." + asset.getExtension())) {
                        asset = asset.setData(image.readAllBytes(), true);
                    }
                }
                require(key.equals(asset.getMD5Key()), "Campaign property asset digest mismatch");
                AssetManager.putAsset(asset);
            }
            phase("local property asset preparation complete");
            return properties;
        }
    }

    private static URL resource(String namespace, String path) throws Exception {
        return URL.of(URI.create("lib://" + namespace + "/" + path), new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) throws IOException {
                throw new IOException("Resource probe permits only the owned AddOnLibrary reader");
            }
        });
    }

    private static void verifyDigest(Path path, String expected) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        require(expected.equals(HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes))), "Reviewed fixture digest mismatch");
    }

    private static void phase(String name) {
        System.err.printf("PHASE %s %s [networkChecks=%d protectedWrites=%d]%n",
                java.time.Instant.now(), name, IsolatedNetworkGuard.offlineNetworkChecks(),
                IsolatedNetworkGuard.offlineProtectedWrites());
        System.err.flush();
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
