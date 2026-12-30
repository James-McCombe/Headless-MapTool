// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.parser.ParserException;

/** The exact native token and property owned by the reviewed offline inventory scenario. */
final class OfflineInventoryFixture {
    static final String ITEM = "Healing Potion";
    private static final String PROPERTY = "Inventory";
    private record OwnedModel(Campaign campaign, Zone map) {}

    private static final ThreadLocal<OwnedModel> CONTEXT = new ThreadLocal<>();

    private final Campaign campaign;
    private final Zone map;
    private final Token token;
    private final Map<String, Object> initialCharacter;

    OfflineInventoryFixture(Campaign campaign) {
        this.campaign = campaign;
        if (!EventQueue.isDispatchThread() || campaign.getZones().size() != 1)
            throw new IllegalStateException("Expected an owned offline map on the EDT");
        map = campaign.getZones().getFirst();
        if (map.toDto().getTokensCount() != 0)
            throw new IllegalStateException("Expected an empty native fixture map");
        enter();
        try {
            token = new Token();
            token.setName("Test Fighter");
            token.setType(Token.Type.PC);
            token.setProperty("HP", 25);
            token.setProperty("AC", 18);
            token.setProperty(PROPERTY, "[]");
            map.putToken(token);
            initialCharacter = Map.of("mapId", mapId(), "tokenId", tokenId(), "name", ownedToken().getName(),
                    "HP", ownedToken().getProperty("HP"), "AC", ownedToken().getProperty("AC"),
                    "inventory", JsonParser.parseString(inventory()));
            if (!"Test Fighter".equals(initialCharacter.get("name")) || !Integer.valueOf(25).equals(initialCharacter.get("HP"))
                    || !Integer.valueOf(18).equals(initialCharacter.get("AC")) || !"[]".equals(inventory()))
                throw new IllegalStateException("Native character fixture initialization did not match");
        } finally {
            leave();
        }
    }

    static Campaign currentCampaign() {
        var context = CONTEXT.get();
        return context == null ? null : context.campaign;
    }

    static Zone currentMap() {
        var context = CONTEXT.get();
        return context == null ? null : context.map;
    }

    static void withOwnedModel(Campaign campaign, Zone map, Runnable prepare) {
        enter(campaign, map);
        try {
            prepare.run();
        } finally {
            CONTEXT.remove();
        }
    }

    private static void enter(Campaign campaign, Zone map) {
        if (!EventQueue.isDispatchThread() || CONTEXT.get() != null || campaign.getZone(map.getId()) != map)
            throw new IllegalStateException("Expected an exclusive owned model on the EDT");
        CONTEXT.set(new OwnedModel(campaign, map));
    }

    void enter() {
        enter(campaign, map);
    }

    void leave() {
        CONTEXT.remove();
    }

    String mapId() { return map.getId().toString(); }
    String tokenId() { return token.getId().toString(); }

    Token ownedToken() {
        if (!EventQueue.isDispatchThread() || campaign.getZone(map.getId()) != map
                || map.getToken(token.getId()) != token)
            throw new IllegalStateException("Native inventory target is no longer owned by the session");
        return token;
    }

    Map<String, Object> character() {
        return initialCharacter;
    }

    String inventory() {
        if (!(ownedToken().getProperty(PROPERTY) instanceof String value))
            throw new IllegalStateException("Expected the native inventory JSON string");
        return value;
    }

    void write(Token target, String property, String value) throws ParserException {
        if (target != ownedToken() || !PROPERTY.equals(property))
            throw new ParserException("Token or property is outside the reviewed inventory grant");
        if (!expectedInventory(inventory()).equals(JsonParser.parseString(value)))
            throw new ParserException("Native inventory update is outside the reviewed item grant");
        token.updateProperty(map, Token.Update.setProperty, List.of(
                TokenPropertyValueDto.newBuilder().setStringValue(PROPERTY).build(),
                TokenPropertyValueDto.newBuilder().setStringValue(value).build()));
    }

    static JsonArray expectedInventory(String before) {
        var expected = JsonParser.parseString(before).getAsJsonArray();
        var entry = new JsonObject();
        entry.addProperty("name", ITEM);
        entry.addProperty("quantity", 1);
        expected.add(entry);
        return expected;
    }

    CampaignDto campaignWithoutInventory() {
        ownedToken();
        var snapshot = campaign.toDto().toBuilder();
        for (var zone : snapshot.getZonesBuilderList()) {
            if (!zone.getId().equals(mapId())) continue;
            for (var character : zone.getTokensBuilderList()) {
                if (character.getId().equals(tokenId()))
                    character.removeProperties(PROPERTY);
            }
        }
        return snapshot.build();
    }
}
