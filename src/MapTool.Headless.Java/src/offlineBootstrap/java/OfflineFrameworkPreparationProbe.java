// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import net.rptools.lib.MD5Key;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.CampaignProperties;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;
import net.rptools.maptool.model.gamedata.OfflineMemoryDataStore;

/** Verifies native setup and preparation without registering or executing the framework. */
public final class OfflineFrameworkPreparationProbe {
    private static final String PROPERTIES_SHA = "5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8";
    private static final String PNG_KEY = "53d79c5d327e02fb0f130c91a9ccb6b2";

    public static void main(String[] args) {
        int status = 1;
        var meter = args.length == 3 && args[2].equals("--memory-sizing") ? new MemorySamples() : null;
        try {
            if (meter != null) meter.start();
            run(args, meter);
            status = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            phase("probe failed");
        } finally {
            if (meter != null) meter.close();
        }
        System.exit(status);
    }

    private static void run(String[] args, MemorySamples meter) throws Exception {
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
            require(campaign.getMacroButtonPropertiesArray().isEmpty()
                    && campaign.getGmMacroButtonPropertiesArray().isEmpty()
                    && map.getInitiativeList().getTokens().isEmpty()
                    && new LibraryManager().getLibraries(LibraryType.ADD_ON).isEmpty(),
                    "Expected empty initial initiative, macro tables and add-on registry");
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
                if (meter != null) meter.phase("before-import", true);
                long importStart = System.nanoTime();
                var prepared = session.prepare(frameworkFile, identity, campaign.getId().toString());
                if (meter != null) {
                    meter.phase("after-import", false);
                    System.out.printf(Locale.ROOT, "IMPORT_NANOS %d%n", System.nanoTime() - importStart);
                }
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
                if (args.length == 3 && args[2].equals("--effect-order")) {
                    var files = library.getAllFiles().get(5, TimeUnit.SECONDS);
                    System.out.println("NATIVE_FILE_ORDER " + new com.google.gson.Gson().toJson(files));
                }
                if (meter != null) {
                    verifyImportedData(frameworkFile, prepared, meter);
                    meter.phase("prepared-before-gc", false);
                    System.gc();
                    meter.phase("prepared-after-gc", false);
                    Reference.reachabilityFence(prepared);
                }
                phase("bundled resources resolved; native postcondition inspection begin");
                require(new LibraryManager().getLibraries(LibraryType.ADD_ON).isEmpty(),
                        "Preparation unexpectedly registered an add-on");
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
                if (meter != null) meter.phase("after-disposal", false);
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

    /** Verify the already imported native assets without reparsing JSON or running scripts. */
    private static void verifyImportedData(Path archive, OfflineLibraryPreparation.Prepared prepared,
                                           MemorySamples meter) throws Exception {
        var library = prepared.library().getLibraryData().get(5, TimeUnit.SECONDS);
        try (var zip = new ZipFile(archive.toFile())) {
            var entries = zip.stream().filter(entry -> !entry.isDirectory()
                    && entry.getName().startsWith("library/public/data/")
                    && entry.getName().endsWith(".json")).toList();
            require(entries.size() == 19 && prepared.storedMacros().size() == 57,
                    "Unexpected reviewed direct-resource or macro inventory");
            for (var entry : entries) {
                String path = entry.getName().substring("library/".length());
                meter.phase("verify:" + path + ":before", false);
                long start = System.nanoTime();
                var value = library.getStaticData(path).get(5, TimeUnit.SECONDS);
                long lookupNanos = System.nanoTime() - start;
                require(value.getDataType() == DataType.ASSET && !value.isUndefined(),
                        "Native resource is missing: " + path);
                var asset = value.asAsset();
                var json = asset.getDataAsJson();
                boolean expectedArray = path.equals("public/data/pz2e_enabledSources.json")
                        || path.equals("public/data/pz2e_publications.json");
                require(expectedArray ? json.isJsonArray() : json.isJsonObject(), "Wrong JSON root: " + path);
                byte[] expected;
                var digest = MessageDigest.getInstance("SHA-256");
                try (var stream = new DigestInputStream(zip.getInputStream(entry), digest)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                    expected = digest.digest();
                }
                byte[] actual = digest.digest(asset.getData());
                require(asset.getType() == Asset.Type.JSON && asset.getData().length == entry.getSize()
                                && MessageDigest.isEqual(expected, actual), "Native resource identity differs: " + path);
                System.out.printf(Locale.ROOT, "RESOURCE %s\t%d\t%s\t%s\t%d\t%d%n", path, entry.getSize(),
                        HexFormat.of().withUpperCase().formatHex(actual), expectedArray ? "array" : "object",
                        lookupNanos, System.nanoTime() - start);
                meter.phase("verify:" + path + ":after", false);
            }
        }
    }

    /** Samples the JVM externally to the importer call path, without replacing native classes. */
    private static final class MemorySamples implements AutoCloseable {
        private final java.lang.management.MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        private final List<BufferPoolMXBean> buffers = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);
        private final List<java.lang.management.GarbageCollectorMXBean> collectors =
                ManagementFactory.getGarbageCollectorMXBeans();
        private final Thread importer = Thread.currentThread();
        private final Thread sampler = new Thread(this::run, "preparation-memory-samples");
        private final long started = System.nanoTime();
        private volatile boolean running = true;
        private String stage = "startup";
        private boolean importing;

        void start() {
            sampler.setDaemon(true);
            synchronized (this) { sample("phase"); }
            sampler.start();
        }

        synchronized void phase(String next, boolean importActive) {
            stage = next;
            importing = importActive;
            sample("phase");
        }

        private void run() {
            try {
                while (running) {
                    Thread.sleep(50);
                    synchronized (this) { if (running) sample("periodic"); }
                }
            } catch (InterruptedException expected) {
                Thread.currentThread().interrupt();
            }
        }

        private void sample(String kind) {
            var heap = memory.getHeapMemoryUsage();
            var nonHeap = memory.getNonHeapMemoryUsage();
            long direct = 0;
            long mapped = 0;
            for (var pool : buffers) {
                if (pool.getName().equals("direct")) direct += pool.getMemoryUsed();
                else if (pool.getName().startsWith("mapped")) mapped += pool.getMemoryUsed();
            }
            long gcCount = 0;
            long gcMillis = 0;
            for (var gc : collectors) {
                gcCount += Math.max(0, gc.getCollectionCount());
                gcMillis += Math.max(0, gc.getCollectionTime());
            }
            String activity = "other";
            if (importing && kind.equals("periodic")) {
                for (var frame : importer.getStackTrace()) {
                    if (frame.getClassName().startsWith("com.google.gson.")) {
                        activity = "gson";
                        break;
                    }
                    if (frame.getClassName().endsWith(".AddOnLibraryImporter")) activity = "native-importer";
                }
            }
            System.out.printf(Locale.ROOT,
                    "MEMORY %s\t%d\t%s\t%s\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",
                    java.time.Instant.now(), System.nanoTime() - started, stage, kind, activity, heap.getUsed(),
                    heap.getCommitted(), heap.getMax(), nonHeap.getUsed(), nonHeap.getCommitted(),
                    direct, mapped, gcCount, gcMillis);
        }

        @Override
        public void close() {
            running = false;
            sampler.interrupt();
            synchronized (this) { sample("final"); }
        }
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
