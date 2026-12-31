// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import net.rptools.maptool.client.MapToolExpressionParser;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;

/** Read the current native tables on the adapter's event thread. */
final class NativeMacroDiscovery {
    private static final String PUBLIC = "mtscript/public/";

    private NativeMacroDiscovery() {}

    static Object execute(String operation, Campaign campaign, Map<String, Object> context, JsonObject query) {
        return switch (operation) {
            case "list_macros" -> "addon".equals(optional(query, "scope"))
                    ? listAddOns(optional(query, "namespace")) : NativeMacros.list(campaign, context, query);
            case "inspect_macro" -> "addon".equals(optional(query, "category"))
                    ? inspectAddOn(query) : NativeMacros.inspect(campaign, context, query);
            case "list_functions" -> Map.of("functions", functions(
                    NativeAdapter.requireString(query, "kind")).values());
            case "inspect_function" -> {
                var entry = functions(NativeAdapter.requireString(query, "kind"))
                        .get(NativeAdapter.requireString(query, "name"));
                if (entry == null) throw new IllegalArgumentException("Unknown function");
                yield entry;
            }
            default -> throw new IllegalArgumentException("Unknown macro discovery operation");
        };
    }

    private static String optional(JsonObject query, String key) {
        return query.has(key) ? NativeAdapter.requireString(query, key) : "";
    }

    private static Object listAddOns(String filter) {
        var manager = new LibraryManager();
        var macros = new ArrayList<Map<String, Object>>();
        for (var entry : manager.addOnLibrariesToDto().join().getLibrariesList().stream()
                .sorted(java.util.Comparator.comparing(i -> i.getDetails().getNamespace())).toList()) {
            var info = entry.getDetails();
            if (!filter.isEmpty() && !info.getNamespace().equals(filter)) continue;
            if (manager.getLibrary(info.getNamespace()).orElse(null) instanceof AddOnLibrary library) {
                for (var path : library.getAllFiles().join().stream().sorted().toList()) {
                    if (!path.startsWith(PUBLIC) || !path.endsWith(".mts")) continue;
                    var name = path.substring(PUBLIC.length(), path.length() - 4);
                    macros.add(addOnIdentity(info.getNamespace(), info.getVersion(), entry.getMd5Hash(), name));
                }
            }
        }
        return Map.of("scope", "addon", "macros", macros);
    }

    private static Object inspectAddOn(JsonObject query) {
        var namespace = NativeAdapter.requireString(query, "namespace");
        var version = NativeAdapter.requireString(query, "version");
        var assetKey = NativeAdapter.requireString(query, "assetKey");
        var name = NativeAdapter.requireString(query, "name");
        var manager = new LibraryManager();
        if (!manager.addOnLibraryExists(namespace)) throw new IllegalArgumentException("Unknown registered add-on");
        var registered = manager.getLibrary(namespace).orElse(null);
        if (!(registered instanceof AddOnLibrary library)
                || !namespace.equals(library.getNamespace().join()) || !version.equals(library.getVersion().join())
                || !assetKey.equals(library.getAssetKey().toString()))
            throw new IllegalArgumentException("Unknown registered add-on identity");
        var definition = library.getMTScriptMacroInfo(name).join().orElseThrow(
                () -> new IllegalArgumentException("Unknown public macro"));
        return Map.of("identity", addOnIdentity(namespace, version, assetKey, definition.name()), "definition", definition);
    }

    private static Map<String, Object> addOnIdentity(String namespace, String version, String assetKey, String name) {
        return Map.of("category", "addon", "namespace", namespace, "version", version, "name", name,
                "target", name + "@Lib:" + namespace, "path", PUBLIC + name + ".mts", "assetKey", assetKey);
    }

    private static Map<String, Map<String, Object>> functions(String kind) {
        var entries = new TreeMap<String, Map<String, Object>>();
        switch (kind) {
            case "javascript" -> JSMacro.registeredContexts().forEach((name, context) -> {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("kind", kind);
                entry.put("name", name);
                if (!context.isEmpty()) entry.put("context", context);
                entries.put(name, entry);
            });
            case "user_defined" -> {
                var registry = UserDefinedMacroFunctions.getInstance();
                for (var name : registry.getAliases()) {
                    var target = registry.getFunctionLocation(name);
                    if (target != null) entries.put(name, Map.of("kind", kind, "name", name, "target", target));
                }
            }
            case "native" -> {
                for (var function : MapToolExpressionParser.getMacroFunctions()) {
                    if (function instanceof UserDefinedMacroFunctions || function instanceof JSMacro) continue;
                    for (var name : function.getAliases())
                        entries.put(name, Map.of("kind", kind, "name", name));
                }
            }
            default -> throw new IllegalArgumentException("Unknown function kind");
        }
        return entries;
    }
}
