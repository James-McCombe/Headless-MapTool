// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** Static admission check for reviewed, byte-identical disposable fixtures. */
public final class CampaignPreflight {
    private static final String BASIC_SHA256 =
            "34c9be79b41317afe9367223905db6b2e7fce37cbef6c28dea95db27f679091d";
    private static final String PF2E_SHA256 =
            "61db6aa18700cac5bdd63a7e585f1a0fd7ab862df6839f8a894902b5d135dd96";
    static final String PF2E_PURSUIT_SHA256 =
            "c99178c802e938eddb5a75940ef7deeda1c49c686dc35c86b9323ee0bae8ef84";
    private static final String FIXTURE_PROFILE_PROPERTY = "isolated.fixture.profile";
    private static final String PF2E_PURSUIT_PROFILE = "pf2e-pursuit";
    private static final String ADDON_MD5 = "c6708ef88cbd167a4f45a29d880d75b4";
    private static final String ADDON_NAMESPACE = "ca.pz2e";
    private static final String NEEDS_INIT = "internal:needsInit";
    private static volatile boolean pursuitVerified;

    private CampaignPreflight() {}

    public static void main(String[] args) {
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 1 || args.length == 2, "campaign and optional reviewed profile required");
            String sha256 = args.length == 1 ? verify(Path.of(args[0]))
                    : verifyReviewed(Path.of(args[0]), ReviewedFixtureProfile.load(args[1]));
            System.out.println("PREFLIGHT_OK " + sha256);
        } catch (Rejected error) {
            System.out.println("PREFLIGHT_REJECTED " + error.getMessage());
            System.exit(1);
        } catch (Exception error) {
            System.out.println("PREFLIGHT_REJECTED isolated preflight failed");
            System.exit(1);
        }
    }

    private static String verifyReviewed(Path campaign, ReviewedFixtureProfile profile) throws IOException {
        require(System.getProperty(FIXTURE_PROFILE_PROPERTY) == null, "legacy profile cannot be combined");
        Path root = Path.of(System.getProperty("isolated.root")).toRealPath();
        require(campaign.toAbsolutePath().normalize().equals(root.resolve("campaign/ReviewedCampaign.cmpgn"))
                        && campaign.toRealPath().equals(campaign.toAbsolutePath().normalize())
                        && Files.isRegularFile(campaign, LinkOption.NOFOLLOW_LINKS),
                "disposable reviewed campaign copy required");
        require(profile.campaignSha256().equals(digest(Files.newInputStream(campaign), "SHA-256")),
                "campaign byte identity differs from reviewed fixture");
        validateArchive(campaign, true, profile);
        require(profile.campaignSha256().equals(digest(Files.newInputStream(campaign), "SHA-256")),
                "campaign byte identity changed during verification");
        return profile.campaignSha256();
    }

    /** Recheck immediately before native load. Never initialize a native MapTool class here. */
    public static String verify(Path campaign) throws IOException {
        pursuitVerified = false;
        try {
            Path root = Path.of(System.getProperty("isolated.root")).toRealPath();
            require(campaign.toRealPath().startsWith(root), "disposable copy required");
            require(Files.isRegularFile(campaign, LinkOption.NOFOLLOW_LINKS),
                    "regular campaign copy required");
            String name = campaign.getFileName().toString();
            String expected = reviewedDigest(name, System.getProperty(FIXTURE_PROFILE_PROPERTY));
            require(expected.equals(digest(Files.newInputStream(campaign), "SHA-256")),
                    "campaign byte identity differs from reviewed fixture");
            validateArchive(campaign, name.equals("pf2eTestCampaign.cmpgn"));
            require(expected.equals(digest(Files.newInputStream(campaign), "SHA-256")),
                    "campaign byte identity changed during verification");
            pursuitVerified = expected.equals(PF2E_PURSUIT_SHA256);
            return expected;
        } catch (Rejected error) {
            throw error;
        } catch (Exception error) {
            // An invalid archive or JSON parser exception can otherwise include campaign content.
            throw new Rejected("campaign preflight failed");
        }
    }

    /** The transition extension can be selected only after this process admitted the exact save. */
    static boolean verifiedPursuitProfile(boolean pf2e) {
        String selected = System.getProperty(FIXTURE_PROFILE_PROPERTY);
        if (selected == null && !pursuitVerified) return false;
        if (!pf2e || !PF2E_PURSUIT_PROFILE.equals(selected) || !pursuitVerified)
            throw new IllegalStateException("Pursuit startup transition lacks its preflight profile");
        return true;
    }

    // The new pursuit save requires a deliberate launcher selection. An unset property retains
    // the original two pins; no profile can admit both revisions of the PF2E save.
    static String reviewedDigest(String name, String profile) throws IOException {
        if (profile != null) {
            require(PF2E_PURSUIT_PROFILE.equals(profile), "unapproved fixture profile");
            require("pf2eTestCampaign.cmpgn".equals(name), "fixture does not match pursuit profile");
            return PF2E_PURSUIT_SHA256;
        }
        return switch (name) {
            case "TestCampaign.cmpgn" -> BASIC_SHA256;
            case "pf2eTestCampaign.cmpgn" -> PF2E_SHA256;
            default -> throw new Rejected("unapproved campaign filename");
        };
    }

    // Separate from the byte-identity check so synthetic archives can exercise the structure gate.
    static void validateArchive(Path campaign, boolean pf2e) throws IOException {
        validateArchive(campaign, pf2e, null);
    }

    static void validateArchive(Path campaign, boolean pf2e, ReviewedFixtureProfile profile) throws IOException {
        String assetKey = profile == null ? ADDON_MD5 : profile.assetKey();
        try (var zip = new ZipFile(campaign.toFile())) {
            var names = new HashSet<String>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                require(names.add(entries.nextElement().getName()), "duplicate archive entry");
            }
            require(names.contains("content.xml") && names.contains("properties.xml"),
                    "campaign archive is incomplete");
            var manifest = readObject(open(zip, "libraries/libraries.json"));
            if (pf2e) {
                require(manifest.size() == 1 && manifest.has("libraries")
                                && manifest.get("libraries").isJsonArray()
                                && manifest.getAsJsonArray("libraries").size() == 1,
                        "unexpected campaign add-on manifest");
                var library = manifest.getAsJsonArray("libraries").get(0).getAsJsonObject();
                require(stringEquals(library, "md5Hash", assetKey), "unexpected add-on asset identity");
                checkDetails(library.getAsJsonObject("details"), profile);
                require(names.stream().filter(n -> n.startsWith("libraries/assets/")).count() == 1,
                        "unexpected add-on assets");
                String asset = "libraries/assets/" + assetKey;
                require(assetKey.equals(digest(open(zip, asset), "MD5")), "add-on asset hash differs");
                if (profile != null)
                    require(profile.librarySha256().equals(digest(open(zip, asset), "SHA-256")),
                            "add-on SHA-256 differs from reviewed fixture");
                checkLibrary(open(zip, asset), profile);
            } else {
                require(manifest.size() == 0, "basic campaign contains add-ons");
                require(names.stream().noneMatch(n -> n.startsWith("libraries/assets/")),
                        "basic campaign contains add-on assets");
            }
            checkStore(open(zip, "data/game-data.json"), pf2e, profile);
        } catch (Rejected error) {
            throw error;
        } catch (Exception error) {
            throw new Rejected("invalid campaign archive structure");
        }
    }

    private static void checkDetails(JsonObject details, ReviewedFixtureProfile profile) throws Rejected {
        String namespace = profile == null ? ADDON_NAMESPACE : profile.namespace();
        require(stringEquals(details, "namespace", namespace)
                        && stringEquals(details, "name", "Lib:" + namespace)
                        && stringEquals(details, "version", profile == null ? "0.16.0" : profile.version()),
                "unexpected add-on metadata identity");
    }

    private static void checkLibrary(InputStream input, ReviewedFixtureProfile profile) throws IOException {
        // No archive extraction, URI resolution, JavaScript or MTS execution occurs here.
        JsonObject details = null;
        JsonObject events = null;
        try (var library = new ZipInputStream(input)) {
            var entries = new HashSet<String>();
            ZipEntry entry;
            while ((entry = library.getNextEntry()) != null) {
                require(entries.add(entry.getName()), "duplicate add-on archive entry");
                if (entry.getName().equals("library.json") || entry.getName().equals("events.json")) {
                    byte[] bytes = library.readNBytes(65537);
                    require(bytes.length <= 65536, "oversized add-on metadata");
                    var object = readObject(new java.io.ByteArrayInputStream(bytes));
                    if (entry.getName().equals("library.json")) details = object;
                    else events = object;
                }
                library.closeEntry();
            }
            require(entries.contains("library/mtscript/public/onInit.mts")
                            && entries.contains("library/mtscript/public/onFirstInit.mts"),
                    "add-on startup scripts absent");
        }
        checkDetails(details, profile);
        require(details.get("allowsUriAccess").isJsonPrimitive()
                        && details.getAsJsonPrimitive("allowsUriAccess").isBoolean()
                        && details.get("allowsUriAccess").getAsBoolean(),
                "unexpected add-on URI access metadata");
        require(events != null && events.size() == 2, "unexpected add-on events");
        checkEvents(events, "events", profile == null ? Set.of("onInit", "onFirstInit") : profile.events());
        checkEvents(events, "legacyEvents", profile == null
                ? Set.of("onInitiativeChange", "onTokenMove", "onMouseOver") : profile.legacyEvents());
    }

    private static void checkEvents(JsonObject events, String field, Set<String> expected)
            throws Rejected {
        var eventNames = new HashSet<String>();
        for (JsonElement element : events.getAsJsonArray(field)) {
            var event = element.getAsJsonObject();
            String name = event.get("name").getAsString();
            require(event.size() == 2 && stringEquals(event, "name", name)
                            && stringEquals(event, "mts", name) && eventNames.add(name),
                    "unexpected add-on callback mapping");
        }
        require(eventNames.equals(expected), "unexpected add-on callback set");
    }

    // Stream the data store. Its other values can be large and contain personal campaign data.
    static void checkStore(InputStream input, boolean pf2e) throws IOException {
        checkStore(input, pf2e, null);
    }

    private static void checkStore(InputStream input, boolean pf2e, ReviewedFixtureProfile profile) throws IOException {
        try (var reader = reader(input)) {
            Set<String> fields = new HashSet<>();
            String storeType = null;
            int recordCount = 0;
            reader.beginObject();
            while (reader.hasNext()) {
                String field = nextUniqueName(reader, fields);
                switch (field) {
                    case "dataStoreType" -> storeType = nextString(reader);
                    case "data" -> {
                        reader.beginArray();
                        while (reader.hasNext()) {
                            require(pf2e && recordCount == 0, "unexpected datastore namespace");
                            checkStoreRecord(reader, profile);
                            recordCount++;
                        }
                        reader.endArray();
                    }
                    default -> throw new Rejected("unexpected datastore field");
                }
            }
            reader.endObject();
            require("default".equals(storeType) && reader.peek() == JsonToken.END_DOCUMENT
                            && recordCount == (pf2e ? 1 : 0),
                    "unexpected datastore structure");
        } catch (Rejected error) {
            throw error;
        } catch (Exception error) {
            throw new Rejected("invalid datastore structure");
        }
    }

    private static void checkStoreRecord(JsonReader reader, ReviewedFixtureProfile profile) throws IOException {
        Set<String> fields = new HashSet<>();
        String type = null;
        String namespace = null;
        int flagCount = 0;
        reader.beginObject();
        while (reader.hasNext()) {
            String field = nextUniqueName(reader, fields);
            switch (field) {
                case "type" -> type = nextString(reader);
                case "namespace" -> namespace = nextString(reader);
                case "values" -> {
                    reader.beginArray();
                    while (reader.hasNext()) if (checkValue(reader, profile != null && profile.needsInit())) flagCount++;
                    reader.endArray();
                }
                default -> throw new Rejected("unexpected datastore namespace field");
            }
        }
        reader.endObject();
        require("addon:".equals(type) && (profile == null ? ADDON_NAMESPACE : profile.namespace()).equals(namespace) && flagCount == 1,
                "native initialized add-on datastore flag absent or duplicated");
    }

    private static boolean checkValue(JsonReader reader, boolean expectedInit) throws IOException {
        Set<String> fields = new HashSet<>();
        String name = null;
        boolean matchingFlag = false;
        reader.beginObject();
        while (reader.hasNext()) {
            String field = nextUniqueName(reader, fields);
            if (field.equals("name")) name = nextString(reader);
            else if (field.equals("booleanValue") && reader.peek() == JsonToken.BOOLEAN) {
                matchingFlag = reader.nextBoolean() == expectedInit;
            } else reader.skipValue();
        }
        reader.endObject();
        if (!NEEDS_INIT.equals(name)) return false;
        require(matchingFlag && fields.equals(Set.of("name", "booleanValue")),
                "native initialization flag differs from expected Boolean");
        return true;
    }

    private static String nextString(JsonReader reader) throws IOException {
        require(reader.peek() == JsonToken.STRING, "unexpected datastore field type");
        return reader.nextString();
    }

    private static String nextUniqueName(JsonReader reader, Set<String> fields) throws IOException {
        String field = reader.nextName();
        require(fields.add(field), "duplicate datastore field");
        return field;
    }

    private static JsonReader reader(InputStream input) {
        var reader = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        reader.setStrictness(Strictness.STRICT);
        return reader;
    }

    private static JsonObject readObject(InputStream input) throws IOException {
        try (var reader = reader(input)) {
            JsonElement value = JsonParser.parseReader(reader);
            require(reader.peek() == JsonToken.END_DOCUMENT && value.isJsonObject(), "invalid metadata");
            return value.getAsJsonObject();
        }
    }

    private static boolean stringEquals(JsonObject object, String name, String expected) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && expected.equals(value.getAsString());
    }

    private static InputStream open(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        require(entry != null && !entry.isDirectory(), "required archive entry absent");
        return zip.getInputStream(entry);
    }

    private static String digest(InputStream input, String algorithm) throws IOException {
        try (input) {
            MessageDigest hash = MessageDigest.getInstance(algorithm);
            byte[] buffer = new byte[65536];
            int bytes;
            while ((bytes = input.read(buffer)) != -1) hash.update(buffer, 0, bytes);
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new Rejected("required digest unavailable");
        }
    }

    private static void require(boolean condition, String reason) throws Rejected {
        if (!condition) throw new Rejected(reason);
    }

    private static final class Rejected extends IOException {
        Rejected(String reason) { super(reason); }
    }
}
