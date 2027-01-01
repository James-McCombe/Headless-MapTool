// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.google.protobuf.util.JsonFormat;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.lib.MD5Key;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.util.ImageManager;
import net.rptools.maptool.util.PersistenceUtil;

/** Reopen acceptance for the hash-pinned HM-04.3 output, with no save grant. */
final class NativeCampaignReopenProbe {
    private static final GUID MAP_2 = GUID.valueOf("59E20205F1CC47708F318FFD00CFF984");
    private static final GUID ELF = GUID.valueOf("98093D17DD6E48ABB39567D20946B2F9");
    private static final GUID EXPOSURE = GUID.valueOf("B633E2AC4C3E49299B1DC874E3728B90");
    private static final MD5Key SHARED = new MD5Key("c93660c09e3d3f9aff04df49a6c594b4");
    private static final String NAMESPACE = "hm04-3-save-witness";
    private static final String WITNESS = "HM-04.3 saved witness";
    private static final Rectangle GLOBAL = new Rectangle(9000, 9000, 80, 80);
    private static final Rectangle INDIVIDUAL = new Rectangle(9200, 9200, 80, 80);

    private NativeCampaignReopenProbe() {}

    private static Path original() {
        return Path.of(System.getProperty("headless.test.reopenOriginal"));
    }

    static void verifyBeforeActivation(Path archive, Path root) throws Exception {
        var reference = NativeCampaignArchiveProbe.read(original(), false);
        var cached = reference.assetMap.keySet().stream().filter(AssetManager::hasAssetInMemory).toList();
        require(cached.equals(java.util.List.of(SHARED)), "fresh cache contains only shared Grasslands texture");
        require(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS).getDataCount() == 0,
                "fresh datastore is empty before archive import");
        require(MapTool.getCampaign().getName().equals("Default")
                && NativeContext.currentZone().getName().equals("Grasslands"), "fresh startup campaign");
        try (var packed = new PackedFile(archive.toFile())) {
            require("1.18.9".equals(packed.getProperty(PersistenceUtil.PROP_VERSION))
                    && "1.15.0".equals(packed.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION)),
                    "original native writer and archive format");
            try (var manifest = packed.getFileAsInputStream("libraries/libraries.json")) {
                require(JsonParser.parseReader(new InputStreamReader(manifest, StandardCharsets.UTF_8))
                        .getAsJsonObject().size() == 0, "no embedded add-on manifest entries");
            }
            require(packed.getPaths().stream().noneMatch(p -> p.startsWith("libraries/assets/")),
                    "no embedded add-on payload");
            var store = DataStoreDto.newBuilder();
            try (var bytes = packed.getFileAsInputStream("data/game-data.json")) {
                JsonFormat.parser().merge(new InputStreamReader(bytes, StandardCharsets.UTF_8), store);
            }
            require(store.getDataStoreType().equals("default") && store.getDataCount() == 1
                    && store.getData(0).getType().equals("addon:")
                    && store.getData(0).getNamespace().equals(NAMESPACE)
                    && store.getData(0).getValuesCount() == 1
                    && store.getData(0).getValues(0).getName().equals("witness")
                    && store.getData(0).getValues(0).getStringValue().equals(WITNESS), "expected inert archived datastore");
        }
        var model = NativeCampaignArchiveProbe.read(archive, false);
        require(MAP_2.equals(model.currentZoneId) && model.currentView == null,
                "saved Map2 GUID and absent optional camera");
        Files.writeString(root.resolve("fresh.json"), new Gson().toJson(Map.of(
                "pid", ProcessHandle.current().pid(), "blankCampaign", MapTool.getCampaign().getId().toString(),
                "assetsAlreadyCached", cached.stream().map(Object::toString).toList(), "datastoreRecords", 0)));
    }

    static void verifyAfterActivation(Path archive, Path root, DirectConnection.Pair direct) throws Exception {
        var activated = MapTool.getCampaign();
        // Derive the oracle from the separately hash-pinned Desktop fixture plus
        // the known pre-save changes. Never use the reopened model as expected data.
        var reference = NativeCampaignArchiveProbe.read(original(), false);
        var map = reference.campaign.getZone(MAP_2);
        map.setPlayerAlias(WITNESS);
        var elf = map.getToken(ELF);
        elf.setProperty("SaveWitness", WITNESS);
        require(EXPOSURE.equals(elf.getExposedAreaGUID()), "expected original Elf exposure association");
        map.getExposedArea().add(new Area(GLOBAL));
        map.getExposedAreaMetaData().get(EXPOSURE).addToExposedAreaHistory(new Area(INDIVIDUAL));
        var diff = NativeCampaignActivationProbe.edt(
                () -> HostCopyFields.differences(reference.campaign.toDto(), activated.toDto()));
        require(diff.isEmpty(), "reopened campaign versus independent pre-save expectations " + diff);
        require(activated.getZones().size() == 2
                && activated.getZones().stream().mapToInt(zone -> zone.getAllTokens().size()).sum() == 8
                && activated.getAllAssetIds().equals(reference.assetMap.keySet())
                && reference.assetMap.size() == 10, "model, token and asset inventory");
        require(NativeCampaignActivationProbe.edt(() -> {
            var zone = NativeContext.currentZone();
            var history = zone.getExposedAreaMetaData().get(EXPOSURE).getExposedAreaHistory();
            var sight = NativeContext.calculationView(zone, "reopen sight check")
                    .getVisibleArea(NativeContext.playerView(zone));
            return MAP_2.equals(zone.getId()) && zone.getExposedArea().contains(GLOBAL)
                    && history.contains(INDIVIDUAL) && !sight.intersects(GLOBAL) && !sight.intersects(INDIVIDUAL)
                    && !zone.getExposedArea().intersects(INDIVIDUAL) && !history.intersects(GLOBAL)
                    && zone.getExposedAreaMetaData().entrySet().stream()
                            .filter(entry -> !entry.getKey().equals(EXPOSURE))
                            .noneMatch(entry -> entry.getValue().getExposedAreaHistory().intersects(INDIVIDUAL));
        }), "both explored regions outside native sight and individual history isolated");

        try (var packed = new PackedFile(archive.toFile());
             var source = new PackedFile(original().toFile())) {
            var assetPaths = source.getPaths().stream().filter(path -> path.startsWith("assets/")).toList();
            require(assetPaths.size() == 20 && packed.getPaths().stream()
                    .filter(path -> path.startsWith("assets/")).collect(java.util.stream.Collectors.toSet())
                    .equals(Set.copyOf(assetPaths)), "native asset archive inventory");
            for (var key : reference.assetMap.keySet()) {
                var asset = AssetManager.getAsset(key);
                require(asset != null && packed.getAsset("assets/" + key) != null,
                        "restored native asset and metadata " + key);
                var originalPayload = assetPaths.stream().filter(path -> path.startsWith("assets/" + key + "."))
                        .findFirst().orElseThrow();
                try (var archived = packed.getFileAsInputStream(originalPayload);
                     var expected = source.getFileAsInputStream(originalPayload)) {
                    var payload = archived.readAllBytes();
                    require(Arrays.equals(payload, expected.readAllBytes()) && Arrays.equals(payload, asset.getData()),
                            "original, saved and fresh cache payload agree for " + key);
                }
                var image = ImageManager.getImageAndWait(key);
                require(image != null && image != ImageManager.BROKEN_IMAGE && image != ImageManager.TRANSFERING_IMAGE,
                        "native image available in new JVM " + key);
            }
            // Campaign replacement clears the old store. Apply Desktop's native
            // import to the new campaign before handing the fixture to Java IPC.
            var packet = new CompletableFuture<String>();
            MessageHandler observer = (id, bytes) -> {
                try {
                    var message = Message.parseFrom(bytes);
                    if (message.hasUpdateDataMsg()) {
                        var change = message.getUpdateDataMsg();
                        if (change.getNamespace().equals(NAMESPACE) && change.getValue().getName().equals("witness"))
                            packet.complete(change.getValue().getStringValue());
                    }
                } catch (Exception failure) {
                    packet.completeExceptionally(failure);
                }
            };
            direct.serverSide().addMessageHandler(observer);
            try {
                var importer = PersistenceUtil.class.getDeclaredMethod("loadGameData", PackedFile.class);
                importer.setAccessible(true);
                importer.invoke(null, packed);
                require(WITNESS.equals(packet.get(5, TimeUnit.SECONDS)), "native datastore transmission observed");
                var value = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                        .getProperty("addon:", NAMESPACE, "witness").get(5, TimeUnit.SECONDS);
                require(WITNESS.equals(value.asString()), "native datastore restored from archive");
            } finally {
                direct.serverSide().removeMessageHandler(observer);
            }
        }
        require(MapTool.getCampaign() == activated && MapTool.getPlayer().getLoaded()
                && java.awt.Window.getWindows().length == 0
                && IsolatedNetworkGuard.offlineNetworkChecks() == 0
                && IsolatedNetworkGuard.offlineProtectedWrites() == 0, "active campaign and default write guard retained");
        Files.writeString(root.resolve("reopen.json"), new Gson().toJson(Map.of(
                "maps", 2, "tokens", 8, "assetPayloadsAndDecodedImages", 10, "datastoreWitness", WITNESS,
                "savedMap", MAP_2.toString(), "exposureGuid", EXPOSURE.toString(),
                "fogMatchesPreSave", true, "historyOutsideSightAndIsolated", true,
                "protectedWrites", 0, "networkChecks", 0)));
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
