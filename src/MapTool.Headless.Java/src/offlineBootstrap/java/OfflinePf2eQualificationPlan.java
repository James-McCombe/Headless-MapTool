// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.OfflineBulkInitialization.Category.CREATE;
import static net.rptools.maptool.headless.OfflineBulkInitialization.Category.UPDATE;
import static net.rptools.maptool.headless.ScopedInitializationScripts.StepKind.*;
import static net.rptools.maptool.model.gamedata.data.DataType.*;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.gamedata.data.DataType;

/** Exact fixture plan derived from the prepared library's native, per-JVM traversal order. */
final class OfflinePf2eQualificationPlan {
    static final String NS = "ca.pz2e";
    static final String FIRST = "onFirstInit MTScript";
    static final String LATER = "onInit MTScript";
    private static final String DATA = "public/data/";
    private static final String SYSTEM = DATA + "system.txt";
    private static final String SELECTION = "pz2e_enabledSources";
    private static final Gson JSON = new Gson();

    record Derived(OfflineLibraryActivation.Scenario scenario, List<String> nativeFiles,
                   List<String> scripts, Map<String, Expected> finalValues) {}
    record Expected(DataType type, String sha256, int bytes) {}

    static Derived derive(OfflineLibraryPreparation.Prepared prepared, Zone zone, Path archive, Path reviewed)
            throws Exception {
        var manifest = JsonParser.parseString(Files.readString(reviewed)).getAsJsonObject();
        var files = prepared.library().getAllFiles().get(5, java.util.concurrent.TimeUnit.SECONDS);
        var js = files.stream().filter(s -> s.endsWith(".js")).toList();
        var mts = files.stream().filter(s -> s.startsWith("mtscript/public/") && s.endsWith(".mts")).toList();
        var direct = files.stream().filter(s -> s.startsWith(DATA) && s.endsWith(".json")).toList();
        var glossary = files.stream().filter(s -> s.contains("/lang_data/") && !s.contains("sf2e-overrides"))
                .toList();
        var themes = files.stream().filter(s -> s.contains("/themes/")).toList();
        require(js.size() == 172 && mts.size() == 57 && direct.size() == 19 && glossary.size() == 4 && themes.size() == 4,
                "Unexpected native archive traversal inventory");
        require(new HashSet<>(files).size() == files.size(), "Duplicate native archive path");
        require("Grasslands".equals(zone.getName()) && zone.getAllTokens().isEmpty(), "Unexpected starting map or tokens");

        var library = prepared.library().getLibraryData().join();
        Map<String, Expected> expected = new LinkedHashMap<>();
        var resources = new HashMap<String, ScopedInitializationScripts.ResourceIdentity>();
        var images = new JsonObject();
        var themesObject = new JsonObject();
        var glossaryObject = new JsonObject();
        try (var zip = new ZipFile(archive.toFile())) {
            for (var path : js) resources.put(path, verifyLinkedResource(zip, manifest, path));
        }
        for (var path : files) {
            if (path.endsWith(".png")) {
                String name = path.substring(path.lastIndexOf('/') + 1).split("\\.", 2)[0];
                images.addProperty(name, "lib://" + NS + "/" + stripPublic(path));
            }
        }
        for (var path : direct) {
            var asset = library.getStaticData(path).join().asAsset();
            var data = asset.getDataAsJson();
            String property = path.substring(path.lastIndexOf('/') + 1, path.length() - ".json".length());
            boolean array = property.equals(SELECTION) || property.equals("pz2e_publications");
            require(array ? data.isJsonArray() : data.isJsonObject(), "Unexpected native root " + path);
            expected.put(property, expected(array ? JSON_ARRAY : JSON_OBJECT, data.toString()));
        }
        for (var path : glossary) mergeGlossary(glossaryObject, library.getStaticData(path).join().asAsset()
                .getDataAsJson().getAsJsonObject());
        for (var path : themes) {
            var theme = library.getStaticData(path).join().asAsset().getDataAsJson().getAsJsonObject();
            themesObject.add(theme.get("themeName").getAsString(), theme);
        }
        // Reproduce the pinned bridge's HashMap member conversion and the resolver's compact JSON.
        // These are expected values only; no framework code or native write runs during planning.
        expected.put("pz2e_glossary", expected(JSON_OBJECT, compactBridgeInput(glossaryObject)));
        expected.put("pz2e_themes", expected(JSON_OBJECT, compactBridgeInput(themesObject)));
        var nativeSystem = library.getStaticData(SYSTEM).join().asAsset().getDataAsString();
        require(nativeSystem.equals("pf2e"), "Unexpected platform selector");
        var propertyOrder = List.copyOf(expected.keySet());
        expected.put("gameSystem", expected(STRING, "pf2e"));
        expected.put("image_dict", expected(JSON_OBJECT, images.toString()));
        expected.put("selectedTheme", expected(STRING, "Argrinyxia"));
        var custom = new JsonObject();
        for (String category : List.of("action", "ancestry", "background", "class", "condition", "effect", "feat",
                "hazard", "heritage", "item", "npc", "spell", "vehicle"))
            custom.add(category, new JsonObject());
        custom.add("source", new com.google.gson.JsonArray());
        expected.put("customContent", expected(JSON_OBJECT, custom.toString()));

        var writes = new ArrayList<OfflineBulkInitialization.OrderedWrite>();
        for (var name : List.of("gameSystem", "image_dict", "selectedTheme", "customContent"))
            addWrite(writes, FIRST, name, CREATE, expected);
        for (var name : propertyOrder) addWrite(writes, FIRST, name, CREATE, expected);
        addWrite(writes, LATER, "image_dict", UPDATE, expected);
        for (var name : propertyOrder) addWrite(writes, LATER, name, UPDATE, expected);
        addWrite(writes, LATER, SELECTION, UPDATE, expected);
        int writeBytes = writes.stream().mapToInt(w -> expected.get(w.effect().property()).bytes()).sum();
        require(writes.size() == 48 && writeBytes <= 120_000_000
                && expected.values().stream().allMatch(v -> v.bytes() <= 34_000_000), "Write inventory exceeds scope");

        var readOrder = new ArrayList<OfflineBulkInitialization.Resource>();
        for (var phase : List.of(FIRST, LATER)) {
            var paths = new ArrayList<String>();
            if (phase.equals(FIRST)) paths.add(SYSTEM);
            paths.addAll(direct);
            paths.addAll(glossary);
            paths.addAll(themes);
            var approved = manifest.getAsJsonObject("staticReads").getAsJsonArray(phase);
            var expectedPaths = new HashMap<String, JsonObject>();
            for (var entry : approved) {
                var r = entry.getAsJsonObject();
                expectedPaths.put(r.get("path").getAsString().substring("library/".length()), r);
            }
            require(Set.copyOf(paths).equals(expectedPaths.keySet()), "Static resource path differs");
            for (var path : paths) {
                var identity = expectedPaths.get(path);
                byte[] raw = library.getStaticData(path).join().asAsset().getData();
                var sha = hash(raw);
                require(raw.length == identity.get("bytes").getAsInt()
                        && sha.equalsIgnoreCase(identity.get("sha256").getAsString()), "Static resource differs " + path);
                readOrder.add(new OfflineBulkInitialization.Resource(phase, path, raw.length, sha));
            }
        }
        require(readOrder.size() == 55 && readOrder.stream().mapToLong(OfflineBulkInitialization.Resource::bytes).sum()
                == 114_334_336, "Unexpected static read scope");
        var reads = Set.of(new OfflineBulkInitialization.Read(FIRST, "gameSystem"),
                new OfflineBulkInitialization.Read(FIRST, "selectedTheme"),
                new OfflineBulkInitialization.Read(FIRST, "pz2e_themes"),
                new OfflineBulkInitialization.Read(LATER, "gameSystem"),
                new OfflineBulkInitialization.Read(LATER, SELECTION));
        var bulk = new OfflineBulkInitialization.Plan(Set.copyOf(readOrder), reads, Set.of(), writes,
                114_334_336L, writeBytes, 34_000_000, 48, readOrder);
        var effects = scriptEffects(manifest, js, mts, resources, readOrder);
        var macroRules = new ArrayList<OfflineMacroTables.Rule>();
        for (var table : List.of("campaign", "gm")) {
            for (var row : manifest.getAsJsonObject("macros").getAsJsonArray(table)) {
                var create = row.getAsJsonObject();
                var update = create.deepCopy();
                if (!update.has("group")) update.addProperty("group", "");
                macroRules.add(new OfflineMacroTables.Rule(table.equals("gm"), FIRST, create, LATER, update));
            }
        }
        require(macroRules.size() == 51 && macroRules.stream().filter(OfflineMacroTables.Rule::gm).count() == 50,
                "Unreviewed macro table shape");
        Set<OfflineDeferredExecution.Request> deferred = Set.of(
                new OfflineDeferredExecution.Call(FIRST, NS + ".updateUI", List.of()),
                new OfflineDeferredExecution.Call(LATER, NS + ".updateUI", List.of()),
                new OfflineDeferredExecution.Link(FIRST, "loadOverlays@Lib:" + NS, "", "all", false),
                new OfflineDeferredExecution.Link(LATER, "loadOverlays@Lib:" + NS, "", "all", false));
        var overlay = new NativePresentation.OverlayOptions(0, false, null);
        var frame = new NativePresentation.FrameOptions("Welcome", "Welcome", 1000, 700, false, false, null);
        var captures = Set.of(new NativePresentation.Rule(FIRST, "Welcome", "Welcome", null, frame),
                new NativePresentation.Rule(FIRST, "<javascript>", "Party Characters", overlay),
                new NativePresentation.Rule(LATER, "<javascript>", "Party Characters", overlay));
        var mapReads = new OfflineMapReads.Plan(Set.of(FIRST, LATER),
                Map.of(zone.getId(), Set.of(OfflineMapReads.Kind.TOKENS)), Map.of(),
                Set.of(OfflineMapReads.Kind.LIST, OfflineMapReads.Kind.TOKENS), true, 3, 1, 128);
        var scenario = new OfflineLibraryActivation.Scenario(prepared, zone.getId(), Duration.ofSeconds(23),
                Duration.ofSeconds(5), effects, bulk, new OfflineLibraryActivation.MapRename(zone.getId(), "Player Characters"),
                macroRules, captures, deferred, mapReads);
        return new Derived(scenario, List.copyOf(files), js, Map.copyOf(expected));
    }

    private static ScopedInitializationScripts.Effects scriptEffects(JsonObject manifest, List<String> js,
            List<String> mts, Map<String, ScopedInitializationScripts.ResourceIdentity> resources,
            List<OfflineBulkInitialization.Resource> reads) {
        var steps = new HashSet<ScopedInitializationScripts.Step>();
        var counts = new HashMap<ScopedInitializationScripts.Step, Integer>();
        var mt = new LinkedHashMap<String, String>();
        var mtReplace = new HashMap<String, String>();
        var jsReplace = new HashMap<String, ScopedInitializationScripts.JavaScriptReplacement>();
        var registrations = manifest.getAsJsonObject("registrations");
        var registrationOnly = ScopedInitializationScripts.PF2E_REST_REGISTRATION;
        require(registrationOnly.path().equals(registrations.get(registrationOnly.name()).getAsString()),
                "Registration-only resource differs");
        require(registrations.size() == 134, "Unexpected JavaScript registrations");
        for (var path : mts) {
            String name = path.substring(path.lastIndexOf('/') + 1, path.length() - 4);
            require(mt.put(NS + "." + name, name + "@Lib:" + NS) == null, "Duplicate MTScript definition");
            mtReplace.put(NS + "." + name, LATER);
        }
        for (var row : registrations.entrySet()) {
            require(js.contains(row.getValue().getAsString()), "Registration origin not approved");
            jsReplace.put(row.getKey(), new ScopedInitializationScripts.JavaScriptReplacement(
                    LATER, NS, row.getValue().getAsString()));
        }
        for (var phase : List.of(FIRST, LATER)) {
            add(steps, phase, CONTEXT, NS);
            js.forEach(path -> add(steps, phase, RESOURCE, NS + ":" + path));
            mt.keySet().forEach(name -> add(steps, phase, MT_REGISTER, name));
            registrations.keySet().forEach(name -> add(steps, phase, JS_REGISTER, name));
            for (var name : List.of("load_glossary", "setup_themes", "createGMMacros", "createCampaignMacros", "party_overlay"))
                add(steps, phase, JS_CALL, "js." + NS + "." + name);
            for (var name : List.of("Load_Addon_JSON", "updateUI")) add(steps, phase, MT_CALL, NS + "." + name);
            var expressions = manifest.getAsJsonObject("bridgeEvaluationCounts").getAsJsonObject(phase);
            int count = 0;
            for (var expression : expressions.entrySet()) {
                var step = add(steps, phase, EVAL, expression.getKey());
                int occurrences = expression.getValue().getAsInt();
                if (occurrences > 1) counts.put(step, occurrences);
                count += occurrences;
            }
            require(count == (phase.equals(FIRST) ? 70 : 121), "Incorrect approved bridge occurrences");
        }
        for (var name : List.of("Welcome", "isLibraryLoaded")) add(steps, FIRST, MT_CALL, NS + "." + name);
        var callable = new HashSet<>(registrations.keySet());
        callable.remove(registrationOnly.name());
        require(resources.values().stream().mapToLong(ScopedInitializationScripts.ResourceIdentity::bytes).sum() == 680_985,
                "Incorrect reviewed linked bytes");
        return new ScopedInitializationScripts.Effects(
                reads.stream().map(OfflineBulkInitialization.Resource::path).collect(java.util.stream.Collectors.toSet()),
                Set.copyOf(js), Set.of(NS), mt, callable,
                new ScopedInitializationScripts.Replacements(Map.of(NS, LATER), mtReplace, jsReplace),
                new ScopedInitializationScripts.LinkedPlan(steps, resources, 1_361_970, counts), registrationOnly);
    }

    private static ScopedInitializationScripts.Step add(Set<ScopedInitializationScripts.Step> all,
            String phase, ScopedInitializationScripts.StepKind kind, String name) {
        var step = new ScopedInitializationScripts.Step(phase, kind, name);
        require(all.add(step), "Duplicate review step");
        return step;
    }

    private static ScopedInitializationScripts.ResourceIdentity verifyLinkedResource(ZipFile zip,
            JsonObject manifest, String path) throws Exception {
        var identity = manifest.getAsJsonObject("linked").getAsJsonObject(path);
        try (var stream = zip.getInputStream(zip.getEntry("library/" + path))) {
            byte[] data = stream.readAllBytes();
            String actual = hash(data);
            require(identity.get("bytes").getAsInt() == data.length
                    && actual.equalsIgnoreCase(identity.get("sha256").getAsString()), "Linked resource differs " + path);
            return new ScopedInitializationScripts.ResourceIdentity(data.length, actual.toUpperCase(java.util.Locale.ROOT));
        }
    }

    private static void mergeGlossary(JsonObject target, JsonObject source) {
        for (var entry : source.entrySet()) {
            var current = target.get(entry.getKey());
            if (entry.getValue().isJsonObject()) {
                if (current == null || current.isJsonPrimitive() && current.getAsString().isEmpty()) {
                    current = new JsonObject();
                    target.add(entry.getKey(), current);
                }
                if (current.isJsonObject()) mergeGlossary(current.getAsJsonObject(), entry.getValue().getAsJsonObject());
            } else {
                require(entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString(),
                        "Unreviewed glossary value type");
                target.add(entry.getKey(), entry.getValue());
            }
        }
    }

    private static String compactBridgeInput(JsonObject object) {
        // MapToolVariableResolver parses the bridge string back to a Gson value before setLibProperty.
        return JsonParser.parseString(JSON.toJson(bridgeObject(object))).toString();
    }

    private static Map<String, Object> bridgeObject(JsonObject object) {
        var map = new HashMap<String, Object>();
        // Graal enumerates array-index property names first, then the remaining keys in insertion order.
        var entries = new ArrayList<>(object.entrySet());
        entries.sort(java.util.Comparator.comparingLong(e -> index(e.getKey())));
        for (var entry : entries) {
            JsonElement value = entry.getValue();
            require(value.isJsonObject() || value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(),
                    "Unreviewed guest bridge value shape");
            map.put(entry.getKey(), value.isJsonObject() ? bridgeObject(value.getAsJsonObject()) : value.getAsString());
        }
        return map;
    }

    private static long index(String key) {
        if (!key.matches("0|[1-9][0-9]{0,9}")) return Long.MAX_VALUE;
        long index = Long.parseLong(key);
        return index < 0xffff_ffffL ? index : Long.MAX_VALUE;
    }

    private static void addWrite(List<OfflineBulkInitialization.OrderedWrite> writes, String phase, String name,
            OfflineBulkInitialization.Category category, Map<String, Expected> expected) {
        var value = expected.get(name);
        writes.add(new OfflineBulkInitialization.OrderedWrite(
                new OfflineBulkInitialization.Write(phase, name, category, value.type()), value.sha256()));
    }

    static Expected expected(DataType type, String value) throws Exception {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        return new Expected(type, hash(data), data.length);
    }

    private static String stripPublic(String path) {
        require(path.startsWith("public/"), "Expected a public asset");
        return path.substring("public/".length());
    }

    private static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    static void require(boolean test, String message) {
        if (!test) throw new IllegalStateException(message);
    }
}
