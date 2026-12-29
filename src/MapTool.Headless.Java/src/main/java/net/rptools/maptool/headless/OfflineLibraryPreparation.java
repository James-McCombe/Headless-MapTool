// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.maptool.model.library.addon.AddOnLibraryImporter;

/** One prepared native add-on bound to an offline campaign. No active registration or IPC. */
final class OfflineLibraryPreparation implements AutoCloseable {
    private static final int MAX_ARCHIVE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_FRAMEWORK_ARCHIVE_BYTES = 14 * 1024 * 1024;
    private static final String PUBLIC_MTS = "mtscript/public/";
    // Pinned LibraryManager names and prefixes, without initializing its global managers.
    private static final Set<String> RESERVED_NAMES = Set.of("rptools", "maptool", "maptools", "internal",
            "builtin", "standard");
    private static final List<String> RESERVED_PREFIXES = List.of("rptools.", "maptool.", "maptools.",
            "tokentool.", "net.rptools.", "internal.", "_", "builtin.", "standard.", ".");

    record Identity(String sha256, String namespace, String version) {
        Identity {
            if (sha256 == null || !sha256.matches("[A-Fa-f0-9]{64}") || namespace == null
                    || !namespace.matches("[A-Za-z][A-Za-z0-9-]*(?:\\.[A-Za-z0-9][A-Za-z0-9-]*)*")
                    || namespace.length() > 128 || version == null || version.isBlank() || version.length() > 128)
                throw new IllegalArgumentException("Invalid reviewed library identity");
            sha256 = sha256.toUpperCase(Locale.ROOT);
            String folded = namespace.toLowerCase(Locale.ROOT);
            if (RESERVED_NAMES.contains(folded) || RESERVED_PREFIXES.stream().anyMatch(folded::startsWith))
                throw new IllegalArgumentException("Reserved library namespace");
        }
    }

    static final Identity REVIEWED_FRAMEWORK = new Identity(
            "F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86", "ca.pz2e", "0.16.1");

    record Prepared(String campaignId, Identity identity, String nativeAssetKey, AddOnLibrary library,
                    List<String> storedMacros) {
        String state() { return "prepared"; }
    }

    private final Campaign campaign;
    private final Path data;
    private final AtomicBoolean preparing = new AtomicBoolean();
    // Publication and disposal are confined to the EDT.
    private Prepared prepared;
    private boolean activationFixture;
    private Map<MD5Key, Asset> preparedAssets;
    private boolean closed;
    private volatile boolean revoked;

    OfflineLibraryPreparation(Campaign campaign, Path data) throws IOException {
        this.campaign = Objects.requireNonNull(campaign);
        this.data = data.toAbsolutePath().normalize();
        String configured = System.getProperty("MAPTOOL_DATADIR");
        if (configured == null || !this.data.equals(Path.of(configured).toAbsolutePath().normalize())
                || !Files.isDirectory(this.data, LinkOption.NOFOLLOW_LINKS) || !this.data.equals(this.data.toRealPath()))
            throw new IllegalArgumentException("Expected owned offline data directory");
    }

    Prepared prepare(Path source, Identity reviewed, String campaignId) throws IOException, InterruptedException {
        return prepare(source, reviewed, campaignId, false);
    }

    Prepared prepareActivationFixture(Path source, Identity reviewed, String campaignId)
            throws IOException, InterruptedException {
        return prepare(source, reviewed, campaignId, true);
    }

    private Prepared prepare(Path source, Identity reviewed, String campaignId, boolean forActivation)
            throws IOException, InterruptedException {
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("Prepare libraries outside the EDT");
        if (Thread.interrupted()) throw new InterruptedException("Library preparation cancelled");
        Objects.requireNonNull(reviewed);
        boolean framework = REVIEWED_FRAMEWORK.equals(reviewed);
        if (framework && forActivation)
            throw new IOException("Reviewed framework profile permits preparation only");
        int archiveLimit = framework ? MAX_FRAMEWORK_ARCHIVE_BYTES : MAX_ARCHIVE_BYTES;
        if (!preparing.compareAndSet(false, true)) throw new IllegalStateException("Library preparation is already in progress");
        var assets = new ConcurrentHashMap<MD5Key, Asset>();
        var pending = new AtomicBoolean(true);
        try {
            onEdt(() -> { requireOpen(campaignId); return null; });
            var archive = source.toAbsolutePath().normalize();
            if (!archive.getFileName().toString().endsWith(".mtlib")
                    || !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS) || !archive.equals(archive.toRealPath()))
                throw new IOException("Expected a regular local .mtlib without links");

            var staged = Files.createTempFile(data, "offline-library-", ".mtlib");
            Prepared candidate;
            try {
                try (var input = Files.newInputStream(archive, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] bytes = input.readNBytes(archiveLimit + 1);
                    if (bytes.length == 0 || bytes.length > archiveLimit)
                        throw new IOException("Library archive exceeds the admitted size range");
                    Files.write(staged, bytes);
                }
                byte[] stagedBytes = Files.readAllBytes(staged);
                if (!sha256(stagedBytes).equals(reviewed.sha256()))
                    throw new IOException("Reviewed archive SHA-256 mismatch");
                var existing = onEdt(() -> existing(reviewed, campaignId, forActivation));
                if (existing != null) return existing;

                String assetKey = new MD5Key(stagedBytes).toString();
                var reference = new NativeAddOns.Reference(reviewed.namespace(), reviewed.version(), assetKey);
                if (framework) NativeLibraryArchive.validateReviewedFramework(staged, reference);
                else NativeLibraryArchive.validateOffline(staged, reference,
                        forActivation && OfflineReviewedMacro.fixture(reviewed) == null);
                var library = new AddOnLibraryImporter(assets).importFromFile(staged.toFile());
                Asset nativeArchive = assets.get(library.getAssetKey());
                if (!library.getNamespace().join().equals(reviewed.namespace())
                        || !library.getVersion().join().equals(reviewed.version())
                        || !library.getAssetKey().toString().equalsIgnoreCase(assetKey)
                        || nativeArchive == null || nativeArchive.getType() != Asset.Type.MTLIB
                        || !sha256(nativeArchive.getData()).equals(reviewed.sha256()))
                    throw new IOException("Native library identity mismatch");
                var macros = library.getAllFiles().join().stream().filter(path -> path.startsWith(PUBLIC_MTS))
                        .map(path -> path.substring(PUBLIC_MTS.length(), path.length() - 4)).sorted().toList();
                if (macros.isEmpty()) throw new IOException("Native library has no stored public MTScript");
                candidate = new Prepared(campaignId, reviewed, assetKey, library, macros);
            } finally {
                Files.delete(staged);
            }

            var worker = Thread.currentThread();
            return onEdt(() -> {
                requireOpen(campaignId);
                synchronized (pending) {
                    if (!pending.get() || worker.isInterrupted())
                        throw new IllegalStateException("Library preparation cancelled");
                    preparedAssets = assets;
                    prepared = candidate;
                    activationFixture = forActivation;
                    pending.set(false);
                    return candidate;
                }
            });
        } finally {
            // The EDT owns the map after publication, including if the worker is interrupted as it returns.
            synchronized (pending) {
                if (pending.getAndSet(false)) assets.clear();
            }
            preparing.set(false);
        }
    }

    private Prepared existing(Identity reviewed, String campaignId, boolean forActivation) {
        requireOpen(campaignId);
        if (prepared == null || (prepared.identity().equals(reviewed) && activationFixture == forActivation))
            return prepared;
        if (prepared.identity().namespace().equalsIgnoreCase(reviewed.namespace()))
            throw new IllegalStateException("Prepared namespace conflicts with the reviewed library");
        throw new IllegalStateException("Offline session already owns one prepared library");
    }

    private void requireOpen(String campaignId) {
        if (closed || revoked || !campaign.getId().toString().equals(campaignId))
            throw new IllegalStateException("Offline session or campaign is no longer available");
    }

    Prepared current() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Inspect prepared libraries on the EDT");
        return revoked ? null : prepared;
    }

    Set<MD5Key> scopedAssetKeys() {
        if (!EventQueue.isDispatchThread() || preparedAssets == null)
            throw new IllegalStateException("Expected owned assets on the EDT");
        return Set.copyOf(preparedAssets.keySet());
    }

    void revoke() {
        revoked = true;
    }

    boolean isActivationFixture(Prepared candidate) {
        return current() == candidate && activationFixture;
    }

    @Override
    public void close() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Close offline library state on the EDT");
        closed = true;
        if (preparedAssets != null) preparedAssets.clear();
        preparedAssets = null;
        prepared = null;
        activationFixture = false;
    }

    private static <T> T onEdt(Callable<T> operation) throws InterruptedException {
        var task = new FutureTask<>(operation);
        EventQueue.invokeLater(task);
        try {
            return task.get();
        } catch (InterruptedException failure) {
            task.cancel(false);
            throw failure;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException("Offline library state transition failed", failure.getCause());
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
