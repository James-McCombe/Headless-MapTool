// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.isolatedhost;

import com.google.gson.JsonObject;
import com.google.protobuf.util.JsonFormat;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.GameDataImporter;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.GetAssetMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.util.PersistenceUtil;

/** Exact disposable campaign input for the callback-free native server profile. */
record ReviewedLibraryTransfer(Campaign campaign, DataStoreDto data, AddOnLibraryListDto advertisement,
                               byte[] archive) {
    private static final String CAMPAIGN_SHA = "774af724e9cf875a5d8ad8bcafe39a33a2d95aad80331ea61767f5511d1eb219";
    private static final String ARCHIVE_SHA = "f6d391cada8df0eac9fd99da907c8902089f5e60e958614db0fe2afc3c65be86";
    static final String ASSET = "5df93c52ce671e878631834e08521f2e";
    static final String NS = "ca.pz2e";
    private static final String VERSION = "0.16.1";
    private static final int ARCHIVE_BYTES = 13_860_270;
    private static final Message REQUEST = Message.newBuilder()
            .setGetAssetMsg(GetAssetMsg.newBuilder().setAssetId(ASSET)).build();

    static ReviewedLibraryTransfer read(Path path) throws Exception {
        try (var input = Files.newInputStream(path)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1;) digest.update(buffer, 0, n);
            verify(CAMPAIGN_SHA.equals(HexFormat.of().formatHex(digest.digest())), "Wrong transfer campaign");
        }
        try (var pack = new PackedFile(path.toFile())) {
            var format = pack.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION);
            verify("1.15.0".equals(format), "Unexpected campaign format");
            var saved = (PersistenceUtil.PersistedCampaign) pack.getContent((String) format);
            var data = DataStoreDto.newBuilder();
            try (var input = new InputStreamReader(pack.getFileAsInputStream("data/game-data.json"), StandardCharsets.UTF_8)) {
                JsonFormat.parser().merge(input, data);
            }
            var advertised = AddOnLibraryListDto.newBuilder();
            try (var input = new InputStreamReader(pack.getFileAsInputStream("libraries/libraries.json"), StandardCharsets.UTF_8)) {
                JsonFormat.parser().merge(input, advertised);
            }
            verify(advertised.getLibrariesCount() == 1, "Unexpected library count");
            var entry = advertised.getLibraries(0);
            verify(NS.equals(entry.getDetails().getNamespace()) && VERSION.equals(entry.getDetails().getVersion())
                    && ASSET.equals(entry.getMd5Hash()), "Wrong transfer library advertisement");
            byte[] archive;
            try (var input = pack.getFileAsInputStream("libraries/assets/" + ASSET)) {
                archive = input.readNBytes(ARCHIVE_BYTES + 1);
            }
            var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
            verify(archive.length == ARCHIVE_BYTES && ARCHIVE_SHA.equals(sha), "Wrong transfer library bytes");
            // Load the exact packed model and verified image assets without PersistenceUtil.loadCampaign,
            // which would import and register the add-on and execute initialization callbacks.
            pack.getXStream().processAnnotations(Asset.class);
            for (var key : saved.assetMap.keySet()) {
                if (key == null || AssetManager.hasAssetInMemory(key)) continue;
                var asset = pack.getAsset("assets/" + key);
                if (asset.getData() == null || asset.getData().length < 4) {
                    try (var input = pack.getFileAsInputStream("assets/" + key + "." + asset.getExtension())) {
                        asset = asset.setData(input.readAllBytes(), true);
                    }
                }
                verify(key.equals(asset.getMD5Key()), "Wrong campaign image identity");
                AssetManager.putAsset(asset);
            }
            // The packed model does not bind an InitiativeList to its owning Zone.
            // Native server startup copies the campaign and resolves entries through that binding.
            for (var zone : saved.campaign.getZones()) zone.getInitiativeList().setZone(zone);
            return new ReviewedLibraryTransfer(saved.campaign, data.build(), advertised.build(), archive);
        }
    }

    void installBaseline() throws Exception {
        verifyUnregistered();
        var asset = Asset.createAsset(NS, archive, Asset.Type.MTLIB);
        verify(ASSET.equals(asset.getMD5Key().toString()), "Wrong native archive key");
        AssetManager.putAsset(asset);
        new GameDataImporter(new DataStoreManager().getDefaultDataStoreForRemoteUpdate()).importData(data);
        verifyUnregistered();
    }

    ReviewedLibraryTransfer freshNamespaceBaseline() {
        return new ReviewedLibraryTransfer(net.rptools.maptool.headless.VanillaFixture.createCampaign(),
                net.rptools.maptool.headless.DatastoreFixture.data(false), advertisement, archive);
    }

    static boolean isExactAssetRequest(byte[] bytes, Message message) {
        return REQUEST.equals(message) && Arrays.equals(REQUEST.toByteArray(), bytes);
    }

    void verifyImageReferences(com.google.gson.JsonObject observed) throws IOException {
        var seen = new java.util.HashSet<String>();
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String path = entry.getName();
                if (!path.endsWith(".png")) continue;
                verify(path.startsWith("library/public/"), "Non-public image in reviewed archive");
                String file = path.substring(path.lastIndexOf('/') + 1);
                String key = file.substring(0, file.indexOf('.'));
                verify(seen.add(key), "Ambiguous archive image key");
                var uri = observed.get(key);
                verify(uri != null && uri.isJsonPrimitive() && uri.getAsJsonPrimitive().isString()
                        && ("lib://" + NS + "/" + path.substring("library/public/".length())).equals(uri.getAsString()),
                        "Image dictionary does not match reviewed archive references");
            }
        }
        verify(seen.size() == 83 && observed.size() == seen.size(), "Unexpected image dictionary size");
    }

    void record(JsonObject event, CampaignDto hosted, DataStoreDto hostedData, int assetRequests) throws Exception {
        verifyUnregistered();
        event.addProperty("campaignId", hosted.getId());
        event.addProperty("campaignBytes", hosted.getSerializedSize());
        event.addProperty("dataBytes", hostedData.getSerializedSize());
        event.addProperty("assetKey", ASSET);
        event.addProperty("archiveSha256", ARCHIVE_SHA);
        event.addProperty("assetRequests", assetRequests);
        event.addProperty("registered", false);
    }

    private static void verifyUnregistered() throws Exception {
        verify(new LibraryManager().getLibraries(LibraryType.ADD_ON).isEmpty(), "Unexpected library registration");
    }

    private static void verify(boolean condition, String failure) throws IOException {
        if (!condition) throw new IOException(failure);
    }
}
