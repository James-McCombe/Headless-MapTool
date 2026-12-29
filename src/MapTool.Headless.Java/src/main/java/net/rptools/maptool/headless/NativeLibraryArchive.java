// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import java.util.zip.CRC32;
import net.rptools.lib.MD5Key;

/** Static view of a verified MTLib asset. No importer, extracted files or runtime registration. */
final class NativeLibraryArchive {
    static final long MAX_EXPANDED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_TEXT_BYTES = 1_048_576;
    private static final int MAX_TOTAL_TEXT_BYTES = 16 * MAX_TEXT_BYTES;
    private static final Set<String> METADATA = Set.of("library.json", "events.json", "mts_properties.json",
            "slash_commands.json", "stat_sheets.json");
    private static final Pattern JS_REGISTRATION = Pattern.compile("MTScript\\.registerMacro\\s*\\(\\s*(['\"])([\\w.-]+)\\1\\s*,");
    private static final Pattern MTS_REGISTRATION = Pattern.compile("(?i)\\bdefineFunction\\s*\\(\\s*(['\"])([\\w.-]+)\\1\\s*,");

    private record Script(String path, String language, String visibility, long bytes, String source,
                          String qualifiedMacroName, List<String> literalRegistrationCandidates) {
        Map<String, Object> summary() {
            return Map.of("path", path, "language", language, "visibility", visibility, "bytes", bytes,
                    "qualifiedMacroName", qualifiedMacroName, "literalRegistrationCandidates", literalRegistrationCandidates);
        }
    }
    private static final long MAX_OFFLINE_EXPANDED_BYTES = 8L * 1024 * 1024;
    private static final Set<String> OFFLINE_DIRECTORIES = Set.of("library/", "library/mtscript/",
            "library/mtscript/public/");
    private static final Pattern OFFLINE_SCRIPT = Pattern.compile("library/mtscript/public/[A-Za-z][A-Za-z0-9_-]{0,63}\\.mts");
    private static final Set<String> ACTIVATION_ENTRIES = Set.of("events.json",
            "library/public/first.js", "library/public/init.js",
            "library/mtscript/public/first.mts", "library/mtscript/public/init.mts");
    private static final Set<String> OFFLINE_METADATA = Set.of("name", "namespace", "version", "authors",
            "license", "description", "shortDescription", "allowsUriAccess");

    private final Map<String, Script> scripts = new TreeMap<>();
    private final Map<String, JsonElement> metadata = new TreeMap<>();

    static NativeLibraryArchive read(Path file, NativeAddOns.Reference reference) throws IOException {
        return read(file, reference, false, false);
    }

    static void validateOffline(Path file, NativeAddOns.Reference reference, boolean activation) throws IOException {
        read(file, reference, true, activation);
    }

    private static NativeLibraryArchive read(Path file, NativeAddOns.Reference reference, boolean offline,
                                             boolean activation)
            throws IOException {
        try (var input = Files.newInputStream(file)) {
            if (!new MD5Key(input).toString().equalsIgnoreCase(reference.assetKey()))
                throw new IOException("Asset digest mismatch");
        }
        var archive = new NativeLibraryArchive();
        var names = new HashSet<String>();
        var foldedNames = new HashSet<String>();
        long expandedLimit = offline ? MAX_OFFLINE_EXPANDED_BYTES : MAX_EXPANDED_BYTES;
        int total = 0;
        long expanded = 0;
        try (var zip = new ZipFile(file.toFile())) {
            if (zip.size() > (offline ? 36 : MAX_ENTRIES)) throw new IOException("Too many archive entries");
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String path = entry.getName();
                if (!names.add(path)) throw new IOException("Duplicate archive entry");
                if (offline) {
                    if (!foldedNames.add(path.toLowerCase(Locale.ROOT)))
                        throw new IOException("Case-equivalent archive entries");
                    boolean supported = entry.isDirectory() ? OFFLINE_DIRECTORIES.contains(path)
                            : path.equals("library.json") || (activation
                                    ? ACTIVATION_ENTRIES.contains(path) : OFFLINE_SCRIPT.matcher(path).matches());
                    if (!supported) throw new IOException("Unsupported offline archive entry");
                }
                if (entry.isDirectory()) {
                    if (entry.getSize() != 0) throw new IOException("Invalid archive directory entry");
                    continue;
                }
                if (entry.getSize() < 0 || entry.getSize() > expandedLimit - expanded)
                    throw new IOException("Archive expanded size exceeds limit");
                expanded += entry.getSize();
                // Validate every entry, including binary resources, before native import.
                try (var input = zip.getInputStream(entry)) {
                    var crc = new CRC32();
                    byte[] buffer = new byte[8192];
                    long count = 0;
                    for (int length; (length = input.read(buffer)) != -1;) {
                        count += length;
                        if (count > entry.getSize()) throw new IOException("Archive entry size mismatch");
                        crc.update(buffer, 0, length);
                    }
                    if (count != entry.getSize() || crc.getValue() != entry.getCrc())
                        throw new IOException("Archive entry integrity mismatch");
                }
                boolean mts = path.startsWith("library/mtscript/") && path.toLowerCase(Locale.ROOT).endsWith(".mts");
                boolean js = path.startsWith("library/") && path.toLowerCase(Locale.ROOT).endsWith(".js");
                if (!mts && !js && !METADATA.contains(path)) continue;
                if (entry.getSize() < 0 || entry.getSize() > MAX_TEXT_BYTES)
                    throw new IOException("Archive text entry exceeds limit");
                byte[] bytes;
                try (var input = zip.getInputStream(entry)) {
                    bytes = input.readNBytes(MAX_TEXT_BYTES + 1);
                }
                total += bytes.length;
                if (bytes.length != entry.getSize() || total > MAX_TOTAL_TEXT_BYTES)
                    throw new IOException("Archive text exceeds limit");
                String source = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                if (source.startsWith("\ufeff")) source = source.substring(1);
                if (METADATA.contains(path)) {
                    archive.metadata.put(path, JsonParser.parseString(source));
                } else {
                    String visibility = path.startsWith("library/mtscript/public/") || path.startsWith("library/public/")
                            ? "public" : "private";
                    String qualifiedName = mts && visibility.equals("public")
                            ? path.substring("library/mtscript/public/".length(), path.length() - 4)
                                + "@lib:" + reference.namespace() : "";
                    var registrations = (mts ? MTS_REGISTRATION : JS_REGISTRATION).matcher(source).results()
                            .map(match -> (mts ? "" : "js.") + match.group(2)).distinct().sorted().toList();
                    archive.scripts.put(path, new Script(path, mts ? "mtscript" : "javascript", visibility,
                            bytes.length, source, qualifiedName, registrations));
                }
            }
        }
        var info = archive.metadata.get("library.json");
        if (info == null || !info.isJsonObject()
                || !reference.namespace().equals(metadataString(info.getAsJsonObject(), "namespace"))
                || !reference.version().equals(metadataString(info.getAsJsonObject(), "version")))
            throw new IOException("Archive identity mismatch");
        if (offline) archive.requireOfflineMetadata(info.getAsJsonObject());
        if (activation) {
            var expected = JsonParser.parseString("""
                    {"events":[{"name":"onFirstInit","js":"public/first.js","mts":"first"},
                               {"name":"onInit","js":"public/init.js","mts":"init"}]}""");
            if (!names.containsAll(ACTIVATION_ENTRIES) || !expected.equals(archive.metadata.get("events.json")))
                throw new IOException("Unexpected activation fixture callback inventory");
        }
        return archive;
    }

    private void requireOfflineMetadata(JsonObject info) throws IOException {
        if (!OFFLINE_METADATA.containsAll(info.keySet()) || metadataString(info, "name").isBlank())
            throw new IOException("Unsupported offline library metadata");
        var uri = info.get("allowsUriAccess");
        if (uri != null && (!uri.isJsonPrimitive() || !uri.getAsJsonPrimitive().isBoolean() || uri.getAsBoolean()))
            throw new IOException("Offline libraries cannot enable URI access");
        if (scripts.isEmpty()) throw new IOException("Offline library has no stored public MTScript");
    }

    private static String metadataString(JsonObject metadata, String name) throws IOException {
        var value = metadata.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IOException("Invalid library metadata");
        return value.getAsString();
    }

    Object manifest() {
        return Map.of("metadata", metadata, "scripts", scripts.values().stream().map(Script::summary).toList(),
                "registrationAnalysis", "lexical candidates");
    }

    Object inspect(String path) {
        var script = scripts.get(path);
        if (script == null) throw new IllegalArgumentException("Unknown script path");
        var result = new LinkedHashMap<>(script.summary());
        result.put("source", script.source());
        result.put("sourceHints", NativeMacros.sourceHints(script.source()));
        return result;
    }
}
