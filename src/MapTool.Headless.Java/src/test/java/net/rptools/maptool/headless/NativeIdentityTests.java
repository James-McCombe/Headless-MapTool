// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.awt.geom.Area;
import java.util.Set;
import net.rptools.maptool.server.ServerPolicy;
import java.util.List;
import net.rptools.maptool.client.AppState;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.ShapeType;
import net.rptools.maptool.model.SightType;
import net.rptools.maptool.model.Sights;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeIdentityTests {
    public static void main(String[] args) throws Exception {
        int exit = 1;
        try {
            try (var fixture = NativeGameplayFixture.start()) {
                EventQueue.invokeAndWait(() -> {
                    try {
                        verify(fixture);
                    } catch (ParserException error) {
                        throw new AssertionError(error);
                    }
                });
            }
            System.out.println("PASS native impersonation, token filters and viewport boundary");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void verify(NativeGameplayFixture fixture) throws ParserException {
        var zone = fixture.zone();
        var other = fixture.decoy();
        var client = MapTool.getClient();
        var player = client.getPlayer();
        zone.setVisible(true);
        other.setVisible(true);
        zone.setVisionType(Zone.VisionType.DAY);
        zone.getGrid().setSize(50);
        zone.setUnitsPerCell(5);
        var alpha = token(zone, "Alpha", 0, NativeGameplayFixture.PLAYER);
        var beta = token(zone, "Beta", 50, NativeGameplayFixture.PLAYER);
        var gamma = token(zone, "Gamma", 500, "other-player");
        var duplicateName = token(other, "Alpha", 0, NativeGameplayFixture.PLAYER);
        gamma.setVisible(false);
        var grid = zone.getGrid();
        var large = grid.getFootprints().stream()
                .filter(footprint -> footprint.getBounds(grid).width > alpha.getFootprintBounds(zone).width)
                .findFirst().orElseThrow();
        gamma.setFootprint(grid, large);
        alpha.setState("Probe", true);
        beta.setState("Probe", java.math.BigDecimal.ZERO);
        alpha.setPropertyType("FixtureA");
        beta.setPropertyType("FixtureB");
        beta.setType(Token.Type.PC);
        alpha.setType(Token.Type.PC);
        gamma.setType(Token.Type.NPC);
        alpha.setHasSight(true);
        var properties = client.getCampaign().getCampaignProperties();
        var sights = new Sights();
        sights.add(new SightType("Fixture short", 10, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
        properties.setSightTypes(sights);
        client.getCampaign().replaceCampaignProperties(properties);
        alpha.setSightType("Fixture short");
        beta.setSightType("Fixture short");
        beta.setHasSight(true);
        zone.setHasFog(true);
        zone.getExposedArea().add(new Area(alpha.getFootprintBounds(zone)));
        zone.getExposedArea().add(new Area(beta.getFootprintBounds(zone)));
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setUseIndividualViews(true);
        policy.setUseIndividualFOW(true);
        client.setServerPolicy(policy);
        var selection = NativeContext.selection(zone);
        selection.replaceSelection(List.of(alpha.getId(), beta.getId()));
        require(NativeContext.playerView(zone).getTokens().size() == 2, "two native sight sources");
        var before = zone.toDto();

        equal(null, "[r: hasImpersonated()]", "0", true);
        equal(null, "[r: getImpersonated()]", "", true);
        equal(beta, "[r: hasImpersonated()]", "0", true);
        names(null, "{\"selected\":true}", "Alpha", "Beta");
        names(beta, "{\"current\":true}", "Beta");
        names(null, "{\"impersonated\":true}");
        equal(null, "[r: impersonate('Alpha')]", "Alpha", true);
        equal(null, "[r: hasImpersonated()]", "1", false);
        equal(null, "[r: hasImpersonated(1)]", "1", true);
        equal(null, "[r: getImpersonated()]", alpha.getId().toString(), true);
        equal(null, "[r: getImpersonatedName(1)]", "Alpha", true);
        equal(null, "[h: switchToken('Beta')][r: getImpersonatedName()]", "Alpha", true);
        equal(null, "[h: switchToken('Beta')][r: currentToken()]", beta.getId().toString(), true);
        names(beta, "{\"impersonated\":true}", "Alpha");
        names(beta, "{\"impersonated\":false}", "Beta", "Gamma");
        names(beta, "{\"range\":{\"upto\":1,\"distancePerCell\":false}}", "Beta");
        names(beta, "{\"area\":{\"offsets\":[{\"x\":0,\"y\":0}]}}", "Alpha");
        names(null, "{\"pc\":true}", "Alpha", "Beta");
        names(null, "{\"npc\":true}", "Gamma");
        names(null, "{\"owned\":[\"other-player\"]}", "Gamma");
        names(null, "{\"exposed\":true}", "Alpha", "Beta", "Gamma");
        names(null, "{\"setStates\":\"Probe\"}", "Alpha");
        names(null, "{\"unsetStates\":[\"Probe\"]}", "Beta", "Gamma");
        names(null, "{\"propertyType\":[\"FixtureA\"]}", "Alpha");
        names(null, "{\"layer\":[\"TOKEN\"]}", "Alpha", "Beta", "Gamma");
        equal(alpha, "[r: isVisible(25,25)]", "1", false);
        equal(alpha, "[r: isVisible(525,25)]", "0", false);
        require(NativeContext.playerView(zone).getTokens().size() == 2
                && selection.getSelectedTokenIds().size() == 2 && zone.toDto().equals(before),
                "native identity leaves selection, vision sources and model fog intact");

        rejects(null, "[r: getTokens('json','{\"visible\":true}')]", true, "visibility is unavailable");
        rejects(null, "[r: getVisibleTokens()]", true, "visibility is unavailable");
        rejects(null, "[r: getVisibleTokenNames()]", true, "visibility is unavailable");
        names(null, "{\"visible\":true,\"layer\":\"BACKGROUND\"}");
        NativeContext.switchMap(other);
        equal(null, "[r: hasImpersonated()]", "0", true);
        equal(null, "[r: getImpersonatedName(1)]", "", true);
        names(null, "{\"impersonated\":true}");
        names(null, "{\"mapName\":\"" + zone.getName() + "\",\"impersonated\":true}", "Alpha");
        require(NativeContext.headlessImpersonatedToken(other) != duplicateName, "no name fallback across maps");
        NativeContext.switchMap(zone);

        player.setRole(Player.Role.PLAYER);
        equal(null, "[r: impersonate('')]", "", false);
        rejects(null, "[r: impersonate('Gamma')]", false, null);
        rejects(null, "[r: impersonate()]", false, null);
        equal(alpha, "[r: impersonate()]", "Alpha", false);
        equal(null, "[r: getImpersonatedName()]", "Alpha", false);
        rejects(alpha, "[r: getTokens('json','{\"visible\":false}')]", true, "visibility is unavailable");
        rejects(alpha, "[r: getTokens('json','{\"mapName\":\"" + other.getName()
                + "\",\"visible\":true}')]", true, "visibility is unavailable");
        // Explicit MTScript targeting follows native macro trust. A typed Player line
        // does not gain the trusted macro's explicit-token authority.
        other.setVisible(false);
        NativeContext.switchMap(other);
        rejects(duplicateName, "[r: impersonate()]", false, null);
        NativeContext.switchMap(zone);
        player.setName("no-eligible-token");
        equal(null, "[r: hasImpersonated(1)]", "0", true);
        require(!NativeContext.playerView(zone).isUsingTokenView(), "Player without owned sources");
        rejects(null, "[r: impersonate()]", false, null);
        player.setName(NativeGameplayFixture.PLAYER);
        equal(alpha, "[r: impersonate()]", "Alpha", false);
        zone.removeTokens(List.of(alpha.getId()));
        equal(null, "[r: getImpersonatedName()]", "", true);
    }

    private static Token token(Zone zone, String name, int x, String owner) {
        var token = new Token();
        token.setName(name);
        token.setVisible(true);
        token.setSnapToGrid(true);
        token.setX(x);
        token.addOwner(owner);
        zone.putToken(token);
        return token;
    }

    private static void names(Token context, String conditions, String... names) throws ParserException {
        var actual = JsonParser.parseString(line(context,
                "[r: getTokenNames('json','" + conditions + "')]", true)).getAsJsonArray();
        require(actual.size() == names.length && actual.asList().stream().map(e -> e.getAsString())
                .collect(java.util.stream.Collectors.toSet()).equals(Set.of(names)),
                conditions + " yielded " + actual);
    }

    private static void equal(Token context, String expression, String expected, boolean trusted)
            throws ParserException {
        var result = line(context, expression, trusted);
        require(result.equals(expected), expression + " expected " + expected + ", got " + result);
    }

    private static void rejects(Token context, String expression, boolean trusted, String diagnostic) {
        try {
            line(context, expression, trusted);
            throw new AssertionError("Expected parser rejection for " + expression);
        } catch (ParserException expected) {
            require(diagnostic == null || expected.getMessage().contains(diagnostic), expected.getMessage());
        }
    }

    private static String line(Token token, String expression, boolean trusted) throws ParserException {
        var location = MacroLocationFactory.getInstance().createChatLocation();
        return MapTool.getParser().parseLine(token, expression, new MapToolMacroContext("fog fixture", location, trusted));
    }
}
