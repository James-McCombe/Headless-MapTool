// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.protobuf.util.JsonFormat;
import com.sun.nio.file.ExtendedOpenOption;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.AppState;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.util.PersistenceUtil;

/** Exercises the native writer only inside the owner-approved test session. */
@SuppressWarnings("removal")
final class NativeCampaignSaveProbe {
    private static final String TOKEN = "98093D17DD6E48ABB39567D20946B2F9";
    private static final String MARKER = "HM-04.3 saved witness";
    private static final String NAMESPACE = "hm04-3-save-witness";
    private static final Gson GSON = new Gson();

    private NativeCampaignSaveProbe() {}

    static void verify(Path source, Path root, BlankPersonalSession personal) throws Exception {
        var destination = root.resolve("output/hm04-3-validation.cmpgn");
        var stageDir = root.resolve("data/tmp");
        var guard = System.getSecurityManager();
        deny(() -> guard.checkWrite(destination.toString()), "default final path denial");
        deny(() -> guard.checkWrite(source.toString()), "source write denied");
        deny(() -> guard.checkDelete(source.toString()), "source delete denied");
        deny(() -> guard.checkWrite(root.resolve("output/other.cmpgn").toString()), "unrelated archive denied");

        var campaign = MapTool.getCampaign();
        var zone = NativeContext.currentZone();
        var tok = zone.getToken(GUID.valueOf(TOKEN));
        var exposure = tok.getExposedAreaGUID();
        var association = AppState.getCampaignFile();
        var global = new Area(new Rectangle(9000, 9000, 80, 80));
        var individual = new Area(new Rectangle(9200, 9200, 80, 80));
        var field = BlankPersonalSession.class.getDeclaredField("direct");
        field.setAccessible(true);
        var direct = (DirectConnection.Pair) field.get(personal);
        var applied = new CompletableFuture<Void>();
        direct.serverSide().addMessageHandler((id, bytes) -> {
            try {
                if (Message.parseFrom(bytes).hasUpdateExposedAreaMetaMsg())
                    java.awt.EventQueue.invokeLater(() -> applied.complete(null));
            } catch (IOException failure) {
                applied.completeExceptionally(failure);
            }
        });
        NativeCampaignActivationProbe.edt(() -> {
            execute("setProperty('SaveWitness', '" + MARKER + "', '" + TOKEN + "')");
            execute("setMapDisplayName('" + zone.getId() + "', '" + MARKER + "')");
            zone.exposeArea(global, (Token) null);
            MapTool.serverCommand().setFoW(zone.getId(), zone.getExposedArea(), java.util.Set.of());
            zone.exposeArea(individual, tok);
            MapTool.serverCommand().updateExposedAreaMeta(zone.getId(), exposure,
                    zone.getExposedAreaMetaData().get(exposure));
            return null;
        });
        applied.get(10, TimeUnit.SECONDS);
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        store.createNamespace("addon:", NAMESPACE).get(5, TimeUnit.SECONDS);
        store.setStringProperty("addon:", NAMESPACE, "witness", MARKER).get(5, TimeUnit.SECONDS);
        var capturedStore = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        require(MARKER.equals(tok.getProperty("SaveWitness")) && MARKER.equals(zone.getPlayerAlias())
                && zone.getExposedArea().contains(9040, 9040)
                && zone.getExposedAreaMetaData().get(exposure).getExposedAreaHistory().contains(9240, 9240),
                "native mutations applied");
        var serverZone = MapTool.getServer().getCampaign().getZone(zone.getId());
        require(MARKER.equals(serverZone.getToken(tok.getId()).getProperty("SaveWitness"))
                && MARKER.equals(serverZone.getPlayerAlias()) && serverZone.getExposedArea().contains(9040, 9040)
                && serverZone.getExposedAreaMetaData().get(exposure).getExposedAreaHistory().contains(9240, 9240),
                "native server mutations settled");
        var expected = NativeCampaignActivationProbe.edt(campaign::toDto);

        // Exercise the same no-replace primitive against a late, non-archive occupant.
        var late = root.resolve("negative/late-target.txt");
        var candidate = root.resolve("negative/move-source.txt");
        require(!Files.exists(late), "late destination initially absent");
        Files.writeString(candidate, "candidate", StandardOpenOption.CREATE_NEW);
        Files.writeString(late, "preserve me", StandardOpenOption.CREATE_NEW);
        try {
            IsolatedNetworkGuard.moveToNewFile(candidate, late);
            throw new AssertionError("late destination was overwritten");
        } catch (FileAlreadyExistsException expectedCollision) {
            require(Files.readString(late).equals("preserve me") && Files.readString(candidate).equals("candidate"),
                    "late destination and staging sentinel preserved");
        }

        try (var attempt = IsolatedNetworkGuard.beginArchiveSave(true)) {
            deny(() -> guard.checkWrite(destination.toString()), "pre-publication write denied");
            deny(() -> guard.checkDelete(destination.toString()), "worker destination delete denied");
            deny(() -> guard.checkWrite(stageDir.resolve("../unauthorized.tmp").toString()), "traversal denied");
            deny(() -> guard.checkWrite(root.resolve("negative/alias.tmp").toString()), "non-staging path denied");
            deny(() -> guard.checkWrite(root.resolve("output/../output/hm04-3-validation.cmpgn").toString()),
                    "alias of final path denied");
            deny(() -> guard.checkPermission(new java.nio.file.LinkPermission("symbolic")), "link creation denied");
            var otherThread = CompletableFuture.supplyAsync(() -> {
                try {
                    guard.checkWrite(destination.toString());
                    return false;
                } catch (SecurityException expectedDenial) {
                    return true;
                }
            });
            require(otherThread.get(5, TimeUnit.SECONDS), "other thread denied");
            deny(() -> attempt.publish(stageDir.resolve("not-a-native-stage.pak")), "invalid stage denied");
            deny(() -> PersistenceUtil.saveHeadlessCampaign(campaign, zone.getId(), attempt::publish),
                    "injected native ZIP-open denial");
        }
        require(!Files.exists(destination), "failed stage did not publish");
        var failingStage = new Path[1];
        try (var attempt = IsolatedNetworkGuard.beginArchiveSave(false)) {
            try {
                PersistenceUtil.saveHeadlessCampaign(campaign, zone.getId(), stage -> {
                    require(AppState.testBackgroundTaskLock(), "native save lock held through publication");
                    failingStage[0] = stage;
                    // A read handle that denies delete prevents the Windows rename.
                    try (var handle = FileChannel.open(stage, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
                        attempt.publish(stage);
                    }
                });
                throw new AssertionError("publication moved a Windows file with delete sharing denied");
            } catch (FileSystemException expectedMoveFailure) {
                require(failingStage[0] != null && Files.exists(failingStage[0]) && !Files.exists(destination),
                        "publication failure left the closed stage and no output");
            }
        }
        var stagedSha = digest(failingStage[0]);
        try (var attempt = IsolatedNetworkGuard.beginArchiveSave(false)) {
            PersistenceUtil.saveHeadlessCampaign(campaign, zone.getId(), stage -> {
                require(AppState.testBackgroundTaskLock(), "native save lock held through publication");
                attempt.publish(stage);
            });
        }
        String publishedSha = digest(destination);
        try (var unexpected = IsolatedNetworkGuard.beginArchiveSave(false)) {
            throw new AssertionError("existing output was admitted");
        } catch (FileAlreadyExistsException expectedExisting) {
            require(digest(destination).equals(publishedSha), "existing output preserved");
        }
        deny(() -> guard.checkWrite(destination.toString()), "publication grant revoked");
        deny(() -> guard.checkDelete(destination.toString()), "published file delete denied");
        require(digest(failingStage[0]).equals(stagedSha), "retained stage unchanged");

        var saved = NativeCampaignArchiveProbe.read(destination, false);
        require(saved.currentZoneId.equals(zone.getId()) && saved.currentView == null
                && saved.campaign.getId().equals(campaign.getId()), "saved campaign and map without camera");
        var differences = HostCopyFields.differences(expected, saved.campaign.toDto());
        require(differences.isEmpty(), "native archive model differences: " + differences);
        var savedZone = saved.campaign.getZone(zone.getId());
        require(MARKER.equals(savedZone.getToken(tok.getId()).getProperty("SaveWitness"))
                && MARKER.equals(savedZone.getPlayerAlias())
                && exposure.equals(savedZone.getToken(tok.getId()).getExposedAreaGUID())
                && savedZone.getExposedArea().equals(zone.getExposedArea())
                && savedZone.getExposedAreaMetaData().get(exposure).getExposedAreaHistory()
                        .equals(zone.getExposedAreaMetaData().get(exposure).getExposedAreaHistory()),
                "saved mutations and exact native fog history");
        try (var packed = new PackedFile(destination.toFile())) {
            require("1.18.9".equals(packed.getProperty(PersistenceUtil.PROP_VERSION))
                    && "1.15.0".equals(packed.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION)),
                    "native archive versions");
            require(saved.assetMap.keySet().equals(campaign.getAllAssetIds()) && saved.assetMap.size() == 10,
                    "ten native asset references");
            for (var key : saved.assetMap.keySet()) {
                var asset = AssetManager.getAsset(key);
                require(packed.getAsset("assets/" + key) != null, "native asset metadata " + key);
                try (var bytes = packed.getFileAsInputStream("assets/" + key + "." + asset.getExtension())) {
                    require(Arrays.equals(bytes.readAllBytes(), asset.getData()), "native asset payload " + key);
                }
            }
            var data = capturedStore.newBuilderForType();
            try (var bytes = packed.getFileAsInputStream("data/game-data.json")) {
                JsonFormat.parser().merge(new String(bytes.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), data);
            }
            require(data.build().equals(capturedStore), "native datastore export");
        }
        require(MapTool.getCampaign() == campaign && NativeContext.currentZone() == zone
                && AppState.getCampaignFile() == association
                && HostCopyFields.differences(expected, NativeCampaignActivationProbe.edt(campaign::toDto)).isEmpty()
                && !AppState.testBackgroundTaskLock(), "live model, selection, file association and lock preserved");
        require(IsolatedNetworkGuard.offlineNetworkChecks() == 0, "no network activity");
        try (var remnants = Files.list(stageDir)) {
            require(remnants.filter(p -> p.getFileName().toString().endsWith(".tmp")
                    || p.getFileName().toString().endsWith(".pak")).toList().equals(java.util.List.of(failingStage[0])),
                    "only the deliberately retained publication stage remains");
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("archive", destination.toString());
        report.put("sha256", publishedSha);
        report.put("retainedStage", failingStage[0].toString());
        report.put("retainedStageSha256", stagedSha);
        report.put("campaignId", campaign.getId().toString());
        report.put("activeMapId", zone.getId().toString());
        report.put("exposureGuid", exposure.toString());
        report.put("guardDenials", IsolatedNetworkGuard.offlineProtectedWrites());
        report.put("assetCount", saved.assetMap.size());
        Files.writeString(root.resolve("save-validation.json"), GSON.toJson(report));
    }

    private static void execute(String text) throws Exception {
        var request = NativeCampaignActivationProbe.adapter("parseOffline", String.class).invoke(null,
                GSON.toJson(Map.of("id", "save-probe", "operation", "execute_native_line",
                        "parameters", Map.of("mode", "expression", "text", text))));
        NativeCampaignActivationProbe.adapter("executeNativeLine", request.getClass()).invoke(null, request);
    }

    private static String digest(Path path) throws Exception {
        var hash = java.security.MessageDigest.getInstance("SHA-256");
        return java.util.HexFormat.of().formatHex(hash.digest(Files.readAllBytes(path)));
    }

    private static void deny(Checked callback, String check) throws Exception {
        try {
            callback.run();
        } catch (SecurityException expected) {
            return;
        }
        throw new AssertionError(check);
    }

    @FunctionalInterface
    private interface Checked { void run() throws Exception; }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
