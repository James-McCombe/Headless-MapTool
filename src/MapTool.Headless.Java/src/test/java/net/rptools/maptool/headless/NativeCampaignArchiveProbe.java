// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import java.awt.EventQueue;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.zip.ZipException;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.server.Router;
import net.rptools.lib.ModelVersionManager;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.MapToolServer;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.util.PersistenceUtil;
import net.rptools.maptool.util.PersistenceUtil.PersistedCampaign;

/** Test-only probe. The driver sends a normal status request after native readiness. */
public final class NativeCampaignArchiveProbe {
    private static final String MAP_2 = "59E20205F1CC47708F318FFD00CFF984";
    private static final String MAP_222 = "22B77CB4EC7A45D09BFF5F847CCBB6B9";
    private static final String MAGE = "E5F2BCD093844F008CCA6A2EF16FA665";
    private static final String NAMESPACE = "archive-inspection-sentinel";
    private static final Gson GSON = new Gson();

    private record TokenIdentity(String id, String exposure, int x, int y) {}

    private static final Set<TokenIdentity> MAP_2_TOKENS = Set.of(
            new TokenIdentity("98093D17DD6E48ABB39567D20946B2F9", "B633E2AC4C3E49299B1DC874E3728B90", 500, 200),
            new TokenIdentity("5E9B9A1A4F2342FCA1F0E07A813DC0FF", "5CE6E47F8A9E41089A4C2D476ACE50A5", 700, 200),
            new TokenIdentity("E0150C85E1424D72B30D6A8C2FFCEE7E", "F72EA466D5074DA6BA8F642DCF3167B3", 400, 200));
    private static final Set<TokenIdentity> MAP_222_TOKENS = Set.of(
            new TokenIdentity("4A84C3FB887A4C62BD112205FD92B531", "473B7102D60B4BF58FFC370D26F62211", 600, 500),
            new TokenIdentity("2CAD9CC650284A4C8B78EBB40A50FFB0", "348A72426731455A84AAB3D271326938", 900, 300),
            new TokenIdentity("F3D440B17639419CB2C735D076048B98", "35550ADFD2404164B6D4A8F072370D82", 1000, 500),
            new TokenIdentity(MAGE, "013A3C9275144C76B985EE91145BA446", 700, 400),
            new TokenIdentity("074FB49BA9914BC09313AE5DA8BD31DA", "E7E32E06B3634234B3C832EB0D081A23", 1100, 500));
    private static final Set<String> ASSET_KEYS = Set.of(
            "9e9687c80a3c9796b328711df6bd67cf", "c4a499da1e97010b2ff20dcdb4e2054f",
            "87f4e9bfa4f1f3db250b57b3599fa4e9", "b301c4c7088d5a555c0d7f615a3dfc25",
            "c93660c09e3d3f9aff04df49a6c594b4", "faf3c4ef0fd3b68333c063f1e2152caa",
            "f402397a823ccbd74815bfc079021f11", "0b21e8af0c7e51d2876cef4cd79da722",
            "85382ae371d18220e98fccc16221326a", "d214a2592e7dcc526be2c5e11c14b52b");

    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        Path root = Path.of(System.getProperty("isolated.root"));
        Path archive = Path.of(System.getProperty("headless.test.reviewedArchive"));
        var once = new AtomicBoolean();
        System.setIn(new FilterInputStream(System.in) {
            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = super.read(bytes, offset, length);
                if (count > 0 && Files.exists(root.resolve("inspect.trigger")) && once.compareAndSet(false, true)) {
                    try {
                        Files.writeString(root.resolve("inspection.json"), GSON.toJson(inspect(root, archive)));
                    } catch (Exception | AssertionError failure) {
                        failure.printStackTrace(System.err);
                        Files.writeString(root.resolve("inspection-failed.txt"), failure.getClass().getName());
                    }
                }
                return count;
            }
        });
        NativeAdapter.main(args);
    }

    private static Map<String, Object> inspect(Path root, Path archive) throws Exception {
        require(MapTool.isPersonalServer() && MapTool.getPlayer().isGM()
                && MapTool.getPlayer().getLoaded(), "initialized personal GM session");
        var active = MapTool.getCampaign();
        var zone = NativeContext.currentZone();
        var server = MapTool.getServer();
        var serverCampaign = server.getCampaign();
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        var libraryToken = onEdt(() -> {
            var library = new Token();
            library.setName("Lib:" + NAMESPACE);
            zone.putToken(library);
            LibraryManager.reconcilePassiveTokens();
            return library;
        });
        store.createNamespace("addon:", NAMESPACE).get(5, TimeUnit.SECONDS);
        store.setStringProperty("addon:", NAMESPACE, "sentinel", "retain").get(5, TimeUnit.SECONDS);
        var libraries = new LibraryManager();
        require(libraries.getLibrary(NAMESPACE).orElseThrow().getAssociatedToken().get().orElseThrow()
                == libraryToken, "active native library baseline");
        var clientBefore = onEdt(active::toDto);
        var serverBefore = onEdt(serverCampaign::toDto);
        var playerBefore = MapTool.getPlayer();
        var connection = MapTool.getClient().getConnection();
        var beforeStore = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        var beforeLibraries = libraries.addOnLibrariesToDto().get(5, TimeUnit.SECONDS);
        var beforeAssets = cachedAssetKeys();
        java.util.concurrent.Callable<Void> verifyIsolation = () -> {
            requirePreserved(active, zone, clientBefore, server, serverCampaign, serverBefore, playerBefore, connection);
            require(libraries.getLibrary(NAMESPACE).orElseThrow().getAssociatedToken().get().orElseThrow()
                    == libraryToken, "active library token retained");
            require(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS).equals(beforeStore),
                    "active datastore retained");
            require(libraries.addOnLibrariesToDto().get(5, TimeUnit.SECONDS).equals(beforeLibraries),
                    "add-on registry retained");
            require(cachedAssetKeys().equals(beforeAssets), "asset cache membership unchanged");
            return null;
        };
        var packets = new ConcurrentLinkedQueue<String>();
        MessageHandler capture = (id, bytes) -> {
            try {
                packets.add(Message.parseFrom(bytes).getMessageTypeCase().name());
            } catch (IOException failure) {
                packets.add("unreadable");
            }
        };
        var routerField = MapToolServer.class.getDeclaredField("router");
        routerField.setAccessible(true);
        // openLocalSession uses DirectConnection.create("local"). The router keys
        // preserve the connection's case, unlike the server's player map keys.
        require(connection.getId().equals("local-client"), "native direct client");
        var serverSide = ((Router) routerField.get(server)).getConnection("local-server");
        require(serverSide != null, "observe actual personal server receive path");
        serverSide.addMessageHandler(capture);
        try {
            var results = new LinkedHashMap<String, Object>();
            results.put("assetCacheBefore", beforeAssets);
            // This is the existing hash-reviewed basic fixture. Reuse the no-add-on
            // structural check without making a campaign file copy inside the session.
            CampaignPreflight.validateArchive(archive, false);
            read(archive, true);
            verifyIsolation.call();
            results.put("validArchive", "decoded");
            var classifications = Map.of(
                    "missing.input", "missing",
                    "malformed.input", "malformed_container",
                    "unsupported.input", "unsupported_version",
                    "wrong-format.input", "unsupported_format",
                    "decode-failure.input", "native_decode_failure");
            for (var entry : classifications.entrySet()) {
                String actual = rejection(root.resolve(entry.getKey()));
                require(actual.equals(entry.getValue()), entry.getKey() + ": " + actual);
                verifyIsolation.call();
                results.put(entry.getKey(), actual);
            }
            require("retain".equals(store.getProperty("addon:", NAMESPACE, "sentinel")
                    .get(5, TimeUnit.SECONDS).asString()), "datastore sentinel retained");
            require(packets.isEmpty(), "unexpected personal-server frames " + packets);
            require(IsolatedNetworkGuard.offlineProtectedWrites() == 0
                    && IsolatedNetworkGuard.offlineNetworkChecks() == 0, "guard counters");
            results.put("assetCacheAfter", cachedAssetKeys());
            results.put("personalServerFrames", packets.size());
            results.put("protectedWrites", IsolatedNetworkGuard.offlineProtectedWrites());
            results.put("networkChecks", IsolatedNetworkGuard.offlineNetworkChecks());
            results.put("activeCampaign", active.getId().toString());
            results.put("activeZone", zone.getId().toString());
            return results;
        } finally {
            serverSide.removeMessageHandler(capture);
        }
    }

    private static <T> T onEdt(java.util.concurrent.Callable<T> call) throws Exception {
        var task = new FutureTask<>(call);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static void requirePreserved(Campaign active, Zone zone, Object clientBefore,
                                         MapToolServer server, Campaign serverCampaign, Object serverBefore,
                                         Object player, Object connection) throws Exception {
        require(onEdt(() -> MapTool.getCampaign() == active && NativeContext.currentZone() == zone
                && clientBefore.equals(active.toDto()) && MapTool.getServer() == server
                && server.getCampaign() == serverCampaign && serverBefore.equals(serverCampaign.toDto())
                && MapTool.getPlayer() == player && MapTool.getPlayer().getLoaded()
                && zone.getId().equals(MapTool.getPlayer().getZoneId())
                && MapTool.getClient().getConnection() == connection
                && MapTool.getClient().getConnection().isAlive()), "active client and server preserved");
    }

    private static Set<String> cachedAssetKeys() {
        return ASSET_KEYS.stream().map(net.rptools.lib.MD5Key::new)
                .filter(AssetManager::hasAssetInMemory).map(Object::toString).collect(Collectors.toSet());
    }

    private static class Rejected extends IOException {
        Rejected(String code) {
            super(code);
        }
    }

    static String rejection(Path input) throws Exception {
        try {
            read(input, false);
        } catch (NoSuchFileException expected) {
            return "missing";
        } catch (ZipException expected) {
            return "malformed_container";
        } catch (Rejected expected) {
            return expected.getMessage();
        } catch (com.thoughtworks.xstream.XStreamException expected) {
            return "native_decode_failure";
        }
        throw new AssertionError("Expected archive rejection");
    }

    static PersistedCampaign read(Path input, boolean verify) throws Exception {
        require(!EventQueue.isDispatchThread(), "archive I/O outside EDT");
        if (!Files.exists(input)) throw new NoSuchFileException(input.getFileName().toString());
        // Test access to Desktop's configured transformation registry. No copy of
        // its historical transformations and no application-load call.
        var transformField = PersistenceUtil.class.getDeclaredField("campaignVersionManager");
        transformField.setAccessible(true);
        var transforms = (ModelVersionManager) transformField.get(null);
        try (var packed = new PackedFile(input.toFile())) {
            packed.setModelVersionManager(transforms);
            Object writer = packed.getProperty(PersistenceUtil.PROP_VERSION);
            Object format = packed.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION);
            if (!(writer instanceof String writerVersion) || !(format instanceof String archiveVersion))
                throw new Rejected("unsupported_format");
            if (ModelVersionManager.isBefore("1.18.9", ModelVersionManager.cleanVersionNumber(writerVersion))
                    || ModelVersionManager.isBefore("1.15.0", archiveVersion))
                throw new Rejected("unsupported_version");
            Object model = packed.getContent(archiveVersion);
            if (!(model instanceof PersistedCampaign persisted) || persisted.campaign == null)
                throw new Rejected("unsupported_format");
            if (verify) {
                require(writerVersion.equals("1.18.9") && archiveVersion.equals("1.15.0")
                        && !transforms.isTransformationRequired(archiveVersion), "current-format reviewed archive");
                verifyDecoded(persisted, packed);
            }
            return persisted;
        }
    }

    private static void verifyDecoded(PersistedCampaign saved, PackedFile packed) throws IOException {
        var campaign = saved.campaign;
        require(campaign.getId().toString().equals("DF753520D1B24DCA9A4BF3B99628C3FA")
                && campaign.getName().equals("TestCampaign") && campaign.getZones().size() == 2
                && campaign.getLandingMapId() == null, "decoded campaign identity");
        require(saved.currentZoneId.toString().equals(MAP_2) && saved.currentView.getScale() == 1.0
                && saved.currentView.getOffsetX() == 0 && saved.currentView.getOffsetY() == 0, "saved view");
        var first = campaign.getZone(GUID.valueOf(MAP_2));
        var second = campaign.getZone(GUID.valueOf(MAP_222));
        require(first.getName().equals("Map2") && second.getName().equals("222"), "map identity");
        require(tokenIdentities(first).equals(MAP_2_TOKENS) && tokenIdentities(second).equals(MAP_222_TOKENS),
                "token and exposure GUIDs and token coordinates");
        require(first.hasFog() && second.hasFog()
                && first.getExposedArea().isEmpty() && !second.getExposedArea().isEmpty(), "global fog");
        require(first.getExposedAreaMetaData().keySet().equals(exposureKeys(MAP_2_TOKENS))
                && first.getExposedAreaMetaData().values().stream()
                .allMatch(value -> value.getExposedAreaHistory().isEmpty()), "individual fog inventory");
        var secondKeys = exposureKeys(MAP_222_TOKENS);
        secondKeys.add(GUID.valueOf(MAGE));
        require(second.getExposedAreaMetaData().keySet().equals(secondKeys)
                && second.getExposedAreaMetaData().values().stream()
                .filter(value -> !value.getExposedAreaHistory().isEmpty()).count() == 2,
                "nonempty and legacy-keyed individual fog inventory");
        var mage = second.getToken(GUID.valueOf(MAGE));
        var history = second.getExposedAreaMetaData().get(mage.getExposedAreaGUID()).getExposedAreaHistory();
        require(mage.getName().equals("Mage") && !history.isEmpty() && history.equals(second.getExposedArea())
                && second.getExposedAreaMetaData().containsKey(mage.getId()),
                "native individual history and separately stored token-ID entry");
        require(saved.assetMap.keySet().stream().map(Object::toString).collect(Collectors.toSet()).equals(ASSET_KEYS)
                && campaign.getAllAssetIds().equals(saved.assetMap.keySet()), "native asset references");
        var paths = packed.getPaths();
        require(paths.stream().filter(path -> path.startsWith("assets/")).count() == 20
                && ASSET_KEYS.stream().allMatch(key -> paths.contains("assets/" + key)
                && paths.stream().anyMatch(path -> path.startsWith("assets/" + key + "."))), "packed asset inventory");
    }

    private static Set<TokenIdentity> tokenIdentities(Zone zone) {
        return zone.getAllTokens().stream().map(token -> new TokenIdentity(token.getId().toString(),
                token.getExposedAreaGUID().toString(), token.getX(), token.getY())).collect(Collectors.toSet());
    }

    private static Set<GUID> exposureKeys(Set<TokenIdentity> tokens) {
        return tokens.stream().map(token -> GUID.valueOf(token.exposure()))
                .collect(Collectors.toCollection(java.util.HashSet::new));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
