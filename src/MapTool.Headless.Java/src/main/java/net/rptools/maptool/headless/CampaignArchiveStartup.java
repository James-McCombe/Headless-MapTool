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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipException;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.util.PersistenceUtil;

/** Startup-only adapter for archives reviewed for callback-free personal GM use. */
final class CampaignArchiveStartup {
    private static final Set<String> REVIEWED_DIGESTS = Set.of(
            "34C9BE79B41317AFE9367223905DB6B2E7FCE37CBEF6C28DEA95DB27F679091D",
            "9849C9CF99711B660E5C980731090CE7295024FF4D166CA7E03B3F879A594214");

    static Map<String, Object> activate(Path source, BlankPersonalSession personal,
            CampaignLibraryIpc libraries, GUID previousCampaign, AtomicBoolean stopping) throws Failure {
        String phase = "archive_read_failed";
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
                if (replacement == null || !personal.awaitStartupReplacement(replacement) || stopping.get())
                    return null;
                phase = "archive_datastore_failed";
                PersistenceUtil.restoreReviewedCampaignData(packed);
                return NativeAdapter.blankStartupTurn(stopping, () -> NativeAdapter.campaign(MapTool.getClient()));
            }
        } catch (ZipException failure) {
            throw new Failure("archive_malformed", failure);
        } catch (IOException | ExecutionException | NoSuchAlgorithmException | RuntimeException failure) {
            throw new Failure(phase, failure);
        }
    }

    static final class Failure extends Exception {
        final String code;

        Failure(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }
    }
}
