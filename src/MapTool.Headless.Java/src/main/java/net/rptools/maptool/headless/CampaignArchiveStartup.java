// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.sun.nio.file.ExtendedOpenOption;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipException;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.util.PersistenceUtil;

/** Shared native archive loader and explicit reviewed startup fixture. */
final class CampaignArchiveStartup {
    private static final Set<String> REVIEWED_DIGESTS = Set.of(
            "34C9BE79B41317AFE9367223905DB6B2E7FCE37CBEF6C28DEA95DB27F679091D",
            "9849C9CF99711B660E5C980731090CE7295024FF4D166CA7E03B3F879A594214");

    static Map<String, Object> activateReviewed(Path source, BlankPersonalSession personal,
            CampaignLibraryIpc libraries, GUID previousCampaign, AtomicBoolean stopping) throws Failure {
        return loadReviewed(source, personal, libraries, previousCampaign, stopping);
    }

    static Map<String, Object> open(Path source, BlankPersonalSession personal,
            CampaignLibraryIpc libraries, GUID previousCampaign) throws Failure {
        return loadNative(source, personal, libraries, previousCampaign, new AtomicBoolean(), false);
    }

    static Map<String, Object> loadNative(Path source, BlankPersonalSession personal,
            CampaignLibraryIpc libraries, GUID previousCampaign, AtomicBoolean stopping, boolean startup) throws Failure {
        var lifecycleStarted = new AtomicBoolean();
        try {
            if (!source.isAbsolute() || !Files.isRegularFile(source))
                throw new Failure("archive_unavailable", null);
            var path = source.toRealPath();
            try (var handle = FileChannel.open(path, StandardOpenOption.READ,
                         ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE);
                 var packed = new PackedFile(path.toFile())) {
                if (!packed.hasFile("properties.xml") || !packed.hasFile("content.xml"))
                    throw new Failure("archive_malformed", null);
                if (stopping.get()) return null;
                var client = MapTool.getClient();
                Runnable requireSession = () -> {
                    if (stopping.get() || StageOne.failure.get() != null || MapTool.getClient() != client
                            || !client.getConnection().isAlive())
                        throw new IllegalStateException("Native campaign load session unavailable");
                };
                var decoded = PersistenceUtil.loadCampaign(path.toFile(), () -> {
                    try {
                        NativeAdapter.blankStartupTurn(stopping, () -> {
                            requireSession.run();
                            lifecycleStarted.set(true);
                            libraries.invalidate();
                            return null;
                        });
                        requireSession.run();
                    } catch (ExecutionException failure) {
                        throw new CompletionException(failure);
                    }
                }, library -> {
                    try {
                        var registration = NativeAdapter.blankStartupTurn(stopping, () ->
                                new LibraryManager().registerAwaitedAddOnLibrary(library, requireSession));
                        if (registration == null) throw new IllegalStateException("Campaign load cancelled");
                        if (startup) {
                            if (!personal.awaitStartupReplacement(registration))
                                throw new IllegalStateException("Campaign load cancelled");
                        } else {
                            com.google.common.util.concurrent.Uninterruptibles.getUninterruptibly(registration);
                        }
                    } catch (ExecutionException failure) {
                        throw new CompletionException(failure);
                    }
                });
                if (stopping.get()) return null;
                if (decoded == null || decoded.campaign == null)
                    throw new Failure("archive_read_failed", null, lifecycleStarted.get());
                var replacement = NativeAdapter.blankStartupTurn(stopping, () -> {
                    var previousModel = MapTool.getCampaign();
                    var previousFile = net.rptools.maptool.client.AppState.getCampaignFile();
                    net.rptools.maptool.client.AppState.setCampaignFile(path.toFile());
                    decoded.campaign.setName(net.rptools.maptool.client.AppState.getCampaignName());
                    try {
                        return personal.replaceCampaign(libraries, previousCampaign,
                                decoded.campaign, decoded.currentZoneId, true);
                    } catch (RuntimeException failure) {
                        if (MapTool.getCampaign() == previousModel)
                            net.rptools.maptool.client.AppState.setCampaignFile(previousFile);
                        throw failure;
                    }
                });
                if (replacement == null || stopping.get()) return null;
                if (startup) {
                    if (!personal.awaitStartupReplacement(replacement)) return null;
                } else {
                    com.google.common.util.concurrent.Uninterruptibles.getUninterruptibly(replacement);
                }
                var summary = NativeAdapter.blankStartupTurn(stopping, () -> {
                    recordRecent(path);
                    return NativeAdapter.campaign(MapTool.getClient());
                });
                if (startup) return summary;
                var result = new java.util.LinkedHashMap<String, Object>(summary);
                result.put("fileAssociated", path.toFile().equals(net.rptools.maptool.client.AppState.getCampaignFile()));
                result.put("recentFirst", path.toFile().equals(
                        net.rptools.maptool.client.AppStatePersisted.getMruCampaigns().getFirst()));
                return result;
            }
        } catch (Failure failure) {
            throw failure;
        } catch (ZipException failure) {
            throw new Failure("archive_malformed", failure, lifecycleStarted.get());
        } catch (Exception | LinkageError failure) {
            throw new Failure(lifecycleStarted.get() ? "archive_activation_failed" : "archive_read_failed",
                    failure, lifecycleStarted.get());
        }
    }

    private static Map<String, Object> loadReviewed(Path source, BlankPersonalSession personal,
            CampaignLibraryIpc libraries, GUID previousCampaign, AtomicBoolean stopping) throws Failure {
        String phase = "archive_read_failed";
        boolean replacementStarted = false;
        try {
            if (!source.isAbsolute() || !Files.isRegularFile(source))
                throw new Failure("archive_unavailable", null);
            var path = source.toRealPath();
            // On Windows, hold out writes and deletion until all native archive reads finish.
            try (var handle = FileChannel.open(path, StandardOpenOption.READ,
                         ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE);
                 var packed = new PackedFile(path.toFile())) {
                if (!packed.hasFile("properties.xml") || !packed.hasFile("content.xml"))
                    throw new Failure("archive_malformed", null);
                var digest = MessageDigest.getInstance("SHA-256");
                new DigestInputStream(Channels.newInputStream(handle), digest)
                        .transferTo(OutputStream.nullOutputStream());
                if (!REVIEWED_DIGESTS.contains(HexFormat.of().withUpperCase().formatHex(digest.digest())))
                    throw new Failure("archive_not_reviewed", null);
                if (stopping.get()) return null;
                var decoded = PersistenceUtil.prepareReviewedCampaign(packed);
                phase = "archive_activation_failed";
                var replacement = NativeAdapter.blankStartupTurn(stopping, () ->
                        personal.replaceCampaign(libraries, previousCampaign, decoded.campaign, decoded.currentZoneId));
                if (replacement == null || stopping.get()) return null;
                replacementStarted = true;
                if (!personal.awaitStartupReplacement(replacement)) return null;
                phase = "archive_datastore_failed";
                PersistenceUtil.restoreReviewedCampaignData(packed);
                return NativeAdapter.blankStartupTurn(stopping, () -> NativeAdapter.campaign(MapTool.getClient()));
            }
        } catch (ZipException failure) {
            throw new Failure("archive_malformed", failure);
        } catch (IOException | ExecutionException | NoSuchAlgorithmException | RuntimeException failure) {
            throw new Failure(phase, failure, replacementStarted);
        }
    }

    private static void recordRecent(Path path) {
        var file = path.toFile();
        var recent = new java.util.ArrayList<java.io.File>();
        recent.add(file);
        for (var previous : net.rptools.maptool.client.AppStatePersisted.getMruCampaigns()) {
            if (recent.size() == 9) break;
            if (!previous.equals(file)) recent.add(previous);
        }
        net.rptools.maptool.client.AppStatePersisted.setMruCampaigns(recent);
        net.rptools.maptool.client.AppPreferences.loadDirectory.set(file.getParentFile());
    }

    static final class Failure extends Exception {
        final String code;
        final boolean replacementStarted;

        Failure(String code, Throwable cause) {
            this(code, cause, false);
        }

        Failure(String code, Throwable cause, boolean replacementStarted) {
            super(code, cause);
            this.code = code;
            this.replacementStarted = replacementStarted;
        }
    }
}
