// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;

/** Read effects against the native model of one reviewed offline scenario. */
public final class OfflineMapReads {
    public enum Kind { LIST, LOOKUP, TOKENS, ID, NAME, MAP, X, Y, PC, PROPERTY }

    record Plan(Set<String> phases, Map<GUID, Set<Kind>> zones, Map<GUID, Set<String>> properties,
                Set<Kind> required, boolean list, int maxReads, int maxItems, int maxResultChars) {
        Plan {
            phases = Set.copyOf(phases);
            var immutableZones = new HashMap<GUID, Set<Kind>>();
            zones.forEach((id, reads) -> immutableZones.put(id, Set.copyOf(reads)));
            zones = Map.copyOf(immutableZones);
            var immutableProperties = new HashMap<GUID, Set<String>>();
            properties.forEach((id, names) -> immutableProperties.put(id, Set.copyOf(names)));
            properties = Map.copyOf(immutableProperties);
            required = Set.copyOf(required);
            if (phases.isEmpty() || phases.stream().anyMatch(String::isBlank) || zones.isEmpty() || !zones.keySet().containsAll(properties.keySet())
                    || maxReads < 1 || maxItems < 0 || maxResultChars < 1)
                throw new IllegalArgumentException("Invalid offline map read plan");
        }
    }

    record Evidence(int reads, int items, int resultChars, Set<Kind> completed) {}

    private final OfflineLibraryActivation owner;
    private final Plan plan;
    private final EnumSet<Kind> completed = EnumSet.noneOf(Kind.class);
    private int reads;
    private int items;
    private int chars;
    private IllegalStateException denial;

    OfflineMapReads(OfflineLibraryActivation owner, Plan plan) {
        this.owner = owner;
        this.plan = plan;
    }

    public static boolean active() {
        var owner = OfflineLibraryActivation.callbackSession();
        return owner != null && owner.mapReads() != null;
    }

    private static OfflineMapReads current() {
        var owner = OfflineLibraryActivation.callbackSession();
        if (owner == null) throw new IllegalStateException("No approved offline map read scenario");
        if (owner.mapReads() == null)
            throw owner.rejectDeferred("Offline map reads require reviewed scenario authority");
        owner.callbackLibrary();
        return owner.mapReads();
    }

    private IllegalStateException deny(String effect) {
        var failure = new IllegalStateException("Offline map read rejected: " + effect);
        if (denial == null) denial = failure;
        owner.retainScriptDenial(failure);
        return failure;
    }

    IllegalStateException denial() { return denial; }

    void requireComplete() {
        if (!completed.containsAll(plan.required())) throw deny("required reads incomplete");
    }

    Evidence evidence() { return new Evidence(reads, items, chars, Set.copyOf(completed)); }

    private void admit(Kind kind, Zone zone) {
        owner.callbackLibrary();
        if (!plan.phases().contains(owner.snapshot().phase())) throw deny("callback phase");
        if (kind == Kind.LIST) {
            if (!plan.list()) throw deny("map listing");
        } else {
            if (zone == null) throw deny("unknown campaign map");
            if (owner.callbackReadCampaign().getZone(zone.getId()) != zone
                    || !plan.zones().getOrDefault(zone.getId(), Set.of()).contains(kind))
                throw deny("unapproved map or operation");
        }
        if (reads == plan.maxReads()) throw deny("read count limit");
        reads++;
    }

    private void chargeItems(int count) {
        if (count > plan.maxItems() - items) throw deny("collection result-size limit");
        items += count;
    }

    private void chargeChars(int count) {
        if (count > plan.maxResultChars() - chars) throw deny("text result-size limit");
        chars += count;
    }

    public static void rejectUnsupported() {
        if (active()) throw current().deny("unsupported map or token operation");
    }

    public static void rejectUnsupportedHandle() {
        throw current().deny("unsupported token handle operation");
    }

    public static Zone currentReadZone() {
        return current().owner.callbackReadZone();
    }

    public static List<Zone> listZones(boolean visibleOnly) {
        var scope = current();
        scope.admit(Kind.LIST, null);
        var zones = scope.owner.callbackReadCampaign().getZones().stream()
                .filter(zone -> scope.plan.zones().containsKey(zone.getId()))
                .filter(zone -> !visibleOnly || zone.isVisible())
                .toList();
        scope.chargeItems(zones.size());
        return zones;
    }

    public static String finishListing(String result) {
        return current().finishText(Kind.LIST, result);
    }

    public static String mapName(Zone zone) {
        var scope = current();
        scope.admit(Kind.LOOKUP, zone);
        return scope.finishText(Kind.LOOKUP, zone.getName());
    }

    public static List<Token> tokens(Zone zone) {
        var scope = current();
        if (!JSScriptEngine.inTrustedContext()) throw scope.deny("untrusted JavaScript context");
        scope.admit(Kind.TOKENS, zone);
        var tokens = zone.getAllTokens();
        scope.chargeItems(tokens.size());
        scope.completed.add(Kind.TOKENS);
        return tokens;
    }

    private void admitToken(Zone zone, Token token, Kind kind) {
        if (!JSScriptEngine.inTrustedContext()) throw deny("untrusted JavaScript context");
        admit(kind, zone);
        if (zone.getToken(token.getId()) != token) throw deny("stale or foreign token");
    }

    private String finishText(Kind kind, String value) {
        chargeChars(value == null ? 0 : value.length());
        completed.add(kind);
        return value;
    }

    public static String tokenText(Zone zone, Token token, Kind kind) {
        var scope = current();
        scope.admitToken(zone, token, kind);
        return scope.finishText(kind, switch (kind) {
            case ID -> token.getId().toString();
            case NAME -> token.getName();
            case MAP -> zone.getDisplayName();
            default -> throw scope.deny("unsupported token text");
        });
    }

    public static int tokenCoordinate(Zone zone, Token token, Kind kind) {
        var scope = current();
        scope.admitToken(zone, token, kind);
        int result = kind == Kind.X ? token.getX() : token.getY();
        scope.finishText(kind, Integer.toString(result));
        return result;
    }

    public static boolean tokenIsPc(Zone zone, Token token) {
        var scope = current();
        scope.admitToken(zone, token, Kind.PC);
        boolean result = token.getType() == Token.Type.PC;
        scope.finishText(Kind.PC, Boolean.toString(result));
        return result;
    }

    public static String tokenProperty(Zone zone, Token token, String property, boolean defaults) {
        var scope = current();
        scope.admitToken(zone, token, Kind.PROPERTY);
        if (!scope.plan.properties().getOrDefault(zone.getId(), Set.of()).contains(property))
            throw scope.deny("unapproved token property");
        Object value = token.getProperty(property);
        if (value == null && defaults)
            value = token.getPropertyDefault(property, scope.owner.callbackReadCampaign().getCampaignProperties());
        return scope.finishText(Kind.PROPERTY, value == null ? null : value.toString());
    }
}
