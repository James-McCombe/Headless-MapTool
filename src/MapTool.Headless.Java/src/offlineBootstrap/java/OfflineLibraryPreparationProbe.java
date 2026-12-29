// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipException;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.DataStoreManager;

/** Guarded native-model assertions. This class is never part of a production build. */
public final class OfflineLibraryPreparationProbe {
    private static final String MACRO = "[r: \"headless-preparation-marker\"]\n";

    public static void main(String[] args) {
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            var input = Path.of(args[1]);
            var ids = JsonParser.parseString(Files.readString(input.resolve("identities.json"))).getAsJsonObject();
            var data = OfflineBootstrap.requireEmptyDataDirectory();
            try (var logging = OfflineBootstrap.initialize()) {
                var campaign = OfflineBootstrap.createCampaign(data);
                var initialCampaign = edt(campaign::toDto);
                var mapId = edt(() -> campaign.getZones().getFirst().getId().toString());
                var initialStore = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
                var session = new OfflineLibraryPreparation(campaign, data);
                var id = campaign.getId().toString();
                try {
                    switch (args[0]) {
                        case "reject" -> rejectCases(session, input, id, ids);
                        case "prepare" -> prepareCase(session, campaign, input, id, ids);
                        default -> throw new AssertionError("Unknown probe case");
                    }
                } finally {
                    EventQueue.invokeAndWait(session::close);
                }
                reject(IllegalStateException.class, "no longer available", () ->
                        session.prepare(input.resolve("reviewed.mtlib"), identity(ids, "reviewed", false), id));
                require(edt(campaign::toDto).equals(initialCampaign), "Native campaign changed");
                require(edt(() -> campaign.getZones().size() == 1
                        && campaign.getZones().getFirst().getId().toString().equals(mapId)
                        && campaign.getZones().getFirst().getAllTokens().isEmpty()), "Map or token state changed");
                require(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS).equals(initialStore),
                        "Native datastore changed");
                try (var files = Files.list(data)) {
                    require(files.noneMatch(path -> path.getFileName().toString().startsWith("offline-library-")),
                            "Staged archive was retained");
                }
                require(Window.getWindows().length == 0, "Unexpected window");
                IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
                IsolatedNetworkGuard.reportProtectedWrites(System.err);
                require(IsolatedNetworkGuard.offlineNetworkChecks() == 0
                        && IsolatedNetworkGuard.offlineProtectedWrites() == 0, "Guard reported unexpected I/O");
                System.out.printf("PASS %s campaign=%s map=%s tokens=0 datastore=unchanged windows=0 network=0 protectedWrites=0%n",
                        args[0], id, mapId);
                exit = 0;
            }
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        }
        System.exit(exit);
    }

    private static void rejectCases(OfflineLibraryPreparation session, Path input, String id,
                                    com.google.gson.JsonObject ids) throws Exception {
        var reviewed = input.resolve("reviewed.mtlib");
        var identity = identity(ids, "reviewed", false);
        reject(IllegalStateException.class, "no longer available", () -> session.prepare(reviewed, identity, "wrong-campaign"));
        reject(IOException.class, "SHA-256 mismatch", () -> session.prepare(reviewed,
                new OfflineLibraryPreparation.Identity("0".repeat(64), identity.namespace(), identity.version()), id));
        reject(IOException.class, "Archive identity mismatch", () -> session.prepare(reviewed,
                new OfflineLibraryPreparation.Identity(identity.sha256(), identity.namespace(), "9.9.9"), id));
        reject(IllegalArgumentException.class, "Reserved library namespace", () ->
                new OfflineLibraryPreparation.Identity(identity.sha256(), "net.rptools.rejected", identity.version()));
        reject(ZipException.class, "", () ->
                session.prepare(input.resolve("malformed.mtlib"), identity(ids, "malformed", false), id));
        reject(IOException.class, "integrity mismatch", () ->
                session.prepare(input.resolve("bad-crc.mtlib"), identity(ids, "bad-crc", false), id));
        reject(IOException.class, "Case-equivalent archive entries", () ->
                session.prepare(input.resolve("ambiguous.mtlib"), identity(ids, "ambiguous", false), id));
        for (String name : List.of("traversal", "callback")) {
            reject(IOException.class, "Unsupported offline archive entry", () ->
                    session.prepare(input.resolve(name + ".mtlib"), identity(ids, name, false), id));
        }
        reject(IOException.class, "cannot enable URI access", () ->
                session.prepare(input.resolve("uri-enabled.mtlib"), identity(ids, "uri-enabled", false), id));
        reject(IOException.class, "size range", () ->
                session.prepare(input.resolve("oversized.mtlib"), identity(ids, "oversized", false), id));
    }

    private static void prepareCase(OfflineLibraryPreparation session, Campaign campaign, Path input, String id,
                                    com.google.gson.JsonObject ids) throws Exception {
        var reviewed = input.resolve("reviewed.mtlib");
        var identity = identity(ids, "reviewed", false);
        Thread.currentThread().interrupt();
        reject(InterruptedException.class, "", () -> session.prepare(reviewed, identity, id));
        var result = session.prepare(reviewed, identity, id);
        require(result == session.prepare(reviewed, identity, id), "Identical library was not reused");
        var library = result.library();
        var info = library.getLibraryInfo().get(5, TimeUnit.SECONDS);
        var macro = library.getMTScriptMacroInfo("probe").get(5, TimeUnit.SECONDS).orElseThrow();
        require(result.campaignId().equals(campaign.getId().toString()) && result.state().equals("prepared")
                && result.identity().equals(identity) && info.namespace().equals(identity.namespace())
                && info.version().equals(identity.version()) && info.name().equals("Headless preparation fixture")
                && !info.allowsUrlAccess() && result.storedMacros().equals(List.of("probe"))
                && macro.macro().equals(MACRO) && !macro.autoExecute(), "Native library or stored macro mismatch");
        require(result.nativeAssetKey().equalsIgnoreCase(ids.get("nativeAssetKey").getAsString())
                && library.getAssetKey().toString().equalsIgnoreCase(result.nativeAssetKey()), "Native asset identity mismatch");
        require(!AssetManager.hasAssetInMemory(library.getAssetKey())
                && !AssetManager.hasAssetInMemory(new MD5Key(MACRO.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                "Library asset leaked into the global cache");
        reject(IllegalStateException.class, "Prepared namespace conflicts", () ->
                session.prepare(input.resolve("conflict.mtlib"), identity(ids, "conflict", true), id));
        require(result == session.prepare(reviewed, identity, id), "Conflicting archive replaced prepared state");
        System.out.printf("PREPARED class=%s name=%s namespace=%s version=%s sha256=%s nativeAssetKey=%s macros=%s%n",
                library.getClass().getName(), info.name(), info.namespace(), info.version(),
                identity.sha256(), result.nativeAssetKey(), result.storedMacros());
    }

    private static OfflineLibraryPreparation.Identity identity(com.google.gson.JsonObject ids, String fixture,
                                                               boolean conflict) {
        return new OfflineLibraryPreparation.Identity(ids.get(fixture).getAsString(),
                conflict ? "ORG.HEADLESS.PREPARATION" : "org.headless.preparation", "1.0.0");
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        EventQueue.invokeAndWait(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    private static void reject(Class<? extends Exception> kind, String message, Callable<?> action) throws Exception {
        try {
            action.call();
        } catch (Exception failure) {
            if (kind.isInstance(failure) && (message.isEmpty()
                    || failure.getMessage() != null && failure.getMessage().contains(message))) {
                System.out.printf("REJECT %s %s%n", kind.getSimpleName(), message);
                return;
            }
            throw failure;
        }
        throw new AssertionError("Accepted an invalid library preparation request");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
