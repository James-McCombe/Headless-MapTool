// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.LibraryType;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.maptool.server.proto.CampaignDto;

/** Guard and read-only evidence for the unmodified production NativeAdapter main. */
public final class ConnectedLibraryTransferProbe {
    private static final String NS = "ca.pz2e";
    private static final String VERSION = "0.16.1";
    private static final String ASSET = "5df93c52ce671e878631834e08521f2e";
    private static final String ARCHIVE = "f6d391cada8df0eac9fd99da907c8902089f5e60e958614db0fe2afc3c65be86";

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("client");
        int port = Integer.parseInt(System.getProperty("isolated.port"));
        if (args.length != 2) throw new IllegalArgumentException("Expected transfer evidence inputs");
        var owned = Path.of("").toRealPath();
        var snapshots = Path.of(args[0]).toRealPath();
        boolean imageDictionary = "image-dict".equals(args[1]);
        boolean firstWrite = imageDictionary || "first-write".equals(args[1]);
        var resourceManifest = firstWrite || "namespace-setup".equals(args[1]) ? null : Path.of(args[1]).toRealPath();
        var verifier = new Thread(() -> verify(owned, snapshots, resourceManifest, firstWrite, imageDictionary), "transfer-verification");
        verifier.setDaemon(true);
        verifier.start();
        IsolatedNetworkGuard.allowClientConnection();
        NativeAdapter.main(new String[]{"--host", "127.0.0.1", "--port", Integer.toString(port),
                "--username", "production-smoke-gm", "--timeout", "75"});
    }

    private static void verify(Path output, Path snapshots, Path resourceManifest, boolean firstWrite, boolean imageDictionary) {
        try {
            if (!StageOne.campaignReady.await(80, TimeUnit.SECONDS)) throw new IllegalStateException("Campaign missing");
            var parameters = new JsonObject();
            parameters.addProperty("namespace", NS);
            parameters.addProperty("assetKey", ASSET);
            var expected = readSnapshot(snapshots);
            var client = MapTool.getClient();
            var actual = NativeServerSnapshot.capture(client);
            if (!actual.fingerprint().equals(expected.fingerprint())) {
                Files.writeString(output.resolve("snapshot-differences.json"), new Gson().toJson(Map.of(
                        "expected", expected.fingerprint(), "actual", actual.fingerprint(),
                        "fields", actual.differingFields(expected), "datastoreMatches", actual.datastoreMatches(expected))), StandardOpenOption.CREATE_NEW);
            }
            var projection = new FutureTask<>(expected::nativeReconstruction);
            EventQueue.invokeLater(projection);
            var reconstructed = projection.get(10, TimeUnit.SECONDS);
            actual.requireTransferState(expected);
            actual.requireBaseline(reconstructed.campaignId(), reconstructed.fingerprint());
            var readyProof = output.resolve("snapshot-verified");
            Files.createFile(readyProof);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            AddOnLibrary library = null;
            while (library == null && System.nanoTime() < deadline && StageOne.stopping.getCount() != 0) {
                var candidate = new FutureTask<>(() -> {
                    try {
                        return NativeLibraryAssets.prepared(parameters);
                    } catch (IllegalArgumentException pending) {
                        return null;
                    }
                });
                EventQueue.invokeLater(candidate);
                library = candidate.get(10, TimeUnit.SECONDS);
                if (library == null) Thread.sleep(100);
            }
            if (library == null) throw new IllegalStateException("Reviewed library was not prepared");
            var bytes = new FutureTask<>(() -> NativeLibraryAssets.verifiedArchive(parameters));
            EventQueue.invokeLater(bytes);
            if (!ARCHIVE.equals(sha(bytes.get(10, TimeUnit.SECONDS)))) throw new IllegalStateException("Archive SHA differs");
            if (!NS.equals(library.getNamespace().get(5, TimeUnit.SECONDS))
                    || !VERSION.equals(library.getVersion().get(5, TimeUnit.SECONDS))
                    || !ASSET.equals(library.getAssetKey().toString()))
                throw new IllegalStateException("Prepared library identity differs");
            if (resourceManifest == null) {
                verifyNamespaceSetup(output, parameters, actual, client, library, firstWrite, imageDictionary);
                return;
            }
            var manifest = JsonParser.parseString(Files.readString(resourceManifest)).getAsJsonObject();
            var resources = manifest.getAsJsonArray("resources");
            int verified = 0;
            for (var resource : resources) {
                var item = resource.getAsJsonObject();
                String name = item.get("path").getAsString().substring("library/".length());
                int expectedSize = item.get("bytes").getAsInt();
                byte[] contents;
                if (name.startsWith("public/")) {
                    String uriPath = name.substring("public/".length());
                    try (var input = library.read(URI.create("lib://" + NS + "/" + uriPath).toURL()).get(8, TimeUnit.SECONDS)) {
                        contents = input.readNBytes(expectedSize + 1);
                    }
                } else if (name.equals("mtscript/public/loadOverlays.mts")) {
                    contents = library.getMTScriptMacroInfo("loadOverlays").get(8, TimeUnit.SECONDS)
                            .orElseThrow().macro().getBytes(StandardCharsets.UTF_8);
                } else {
                    throw new IllegalStateException("Resource is outside the reviewed readback path");
                }
                if (contents.length != expectedSize || !sha(contents).equalsIgnoreCase(item.get("sha256").getAsString())) {
                    throw new IllegalStateException("Prepared resource differs");
                }
                verified++;
            }
            if (verified != 21 || !new LibraryManager().getLibraries(LibraryType.ADD_ON).isEmpty())
                throw new IllegalStateException("Resource inventory or registration differs");
            NativeServerSnapshot.capture(client).requireBaseline(actual.campaignId(), actual.fingerprint());
            var pendingProof = output.resolve("transfer-proof.pending");
            Files.writeString(pendingProof, new Gson().toJson(Map.of(
                    "campaignId", actual.campaignId(), "snapshotSha256", actual.fingerprint(),
                    "resourcesVerified", verified, "archiveSha256", ARCHIVE, "assetKey", ASSET,
                    "libraryRegistered", false, "pid", ProcessHandle.current().pid(),
                    "rawMatches", actual.fingerprint().equals(expected.fingerprint()), "nativeReconstructionMatches", true)),
                    StandardOpenOption.CREATE_NEW);
            Files.move(pendingProof, output.resolve("transfer-proof.json"), StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception failure) {
            System.err.println("Transfer evidence failed: " + failure.getClass().getSimpleName());
            try {
                Files.writeString(output.resolve("transfer-failure.txt"),
                        failure.getClass().getName() + ": " + String.valueOf(failure.getMessage()),
                        StandardOpenOption.CREATE_NEW);
            } catch (Exception ignored) {
                // The native failure still fences the adapter.
            }
            StageOne.fail("Transfer evidence verification failed");
        }
    }

    private static void verifyNamespaceSetup(Path output, JsonObject parameters, NativeServerSnapshot baseline,
            net.rptools.maptool.client.MapToolClient client, AddOnLibrary library,
            boolean firstWrite, boolean imageDictionary) throws Exception {
        var start = new FutureTask<>(() -> NativeLibraryAssets.setupNamespace(parameters, baseline.campaignId(), ARCHIVE,
                firstWrite ? new ConnectedNamespaceSetup.FirstWrite("gameSystem", "pf2e",
                        imageDictionary ? "image_dict" : null) : null));
        EventQueue.invokeLater(start);
        var result = start.get(5, TimeUnit.SECONDS).get(45, TimeUnit.SECONDS);
        if (result.failure() != null) {
            Files.writeString(output.resolve("namespace-failure.json"), new Gson().toJson(Map.of(
                    "phases", result.phases(), "nativeFailureType", result.failure().getClass().getName(),
                    "nativeFailure", String.valueOf(result.failure().getMessage()),
                    "namespaceCommandCompleted", result.namespaceCommandCompleted(),
                    "markerCommandCompleted", result.markerCommandCompleted(),
                    "firstWriteCompleted", result.writeCompleted(), "linkedEvaluations", result.linkedEvaluations())),
                    StandardOpenOption.CREATE_NEW);
            throw new IllegalStateException("Native namespace setup failed", result.failure());
        }
        var check = new FutureTask<>(() -> {
            if (new LibraryManager().getLibrary(NS).orElse(null) != library
                    || JSScriptEngine.hasAddOnContext("addon:" + NS) != firstWrite)
                throw new IllegalStateException("Registration identity or callback boundary differs");
            var manager = new DataStoreManager();
            var store = manager.getDefaultDataStoreForRemoteUpdate();
            var marker = store.getProperty("addon:", NS, "internal:needsInit").join();
            if (marker.getDataType() != DataType.BOOLEAN || !marker.asBoolean()
                    || store.getProperties("addon:", NS).join().size() != (imageDictionary ? 3 : firstWrite ? 2 : 1))
                throw new IllegalStateException("Unexpected native sender namespace state");
            var data = manager.toDto().join();
            var unrelated = data.toBuilder().clearData().addAllData(data.getDataList().stream()
                    .filter(entry -> !NS.equals(entry.getNamespace())).toList()).build();
            NativeServerSnapshot.fromDtos(client.getCampaign().toDto(), unrelated)
                    .requireBaseline(baseline.campaignId(), baseline.fingerprint());
            if (!imageDictionary) return new JsonObject();
            var image = store.getProperty("addon:", NS, "image_dict").join();
            if (image.getDataType() != DataType.JSON_OBJECT) throw new IllegalStateException("Sender JSON type differs");
            return image.asJsonObject();
        });
        EventQueue.invokeLater(check);
        var images = check.get(10, TimeUnit.SECONDS);
        var pending = output.resolve("transfer-proof.pending");
        Files.writeString(pending, new Gson().toJson(Map.ofEntries(
                Map.entry("campaignId", baseline.campaignId()), Map.entry("archiveSha256", ARCHIVE),
                Map.entry("assetKey", ASSET), Map.entry("version", VERSION), Map.entry("pid", ProcessHandle.current().pid()),
                Map.entry("libraryRegistered", true), Map.entry("namespaceCommandCompleted", result.namespaceCommandCompleted()),
                Map.entry("markerCommandCompleted", result.markerCommandCompleted()), Map.entry("phases", result.phases()),
                Map.entry("markerType", "BOOLEAN"), Map.entry("markerValue", true),
                Map.entry("unrelatedStateUnchanged", true), Map.entry("javascriptContextCreated", result.contextCreated()),
                Map.entry("onFirstInitEntered", result.callbackEntered()), Map.entry("resolverRestored", result.resolverRestored()),
                Map.entry("linkedEvaluations", result.linkedEvaluations()), Map.entry("firstWriteCompleted", result.writeCompleted()),
                Map.entry("imageDictionary", images), Map.entry("imageDictionaryType", imageDictionary ? "JSON_OBJECT" : "unobserved"))),
                StandardOpenOption.CREATE_NEW);
        Files.move(pending, output.resolve("transfer-proof.json"), StandardCopyOption.ATOMIC_MOVE);
    }

    private static NativeServerSnapshot readSnapshot(Path source) throws Exception {
        try (var campaign = Files.newInputStream(source.resolve("campaign.pb"));
             var data = Files.newInputStream(source.resolve("datastore.pb"))) {
            return NativeServerSnapshot.fromDtos(CampaignDto.parseFrom(campaign), DataStoreDto.parseFrom(data));
        }
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
