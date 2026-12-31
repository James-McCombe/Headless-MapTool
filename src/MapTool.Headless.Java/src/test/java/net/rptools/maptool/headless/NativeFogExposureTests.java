// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.awt.geom.Area;
import java.util.List;
import net.rptools.maptool.client.AppState;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeFogExposureTests {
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
            System.out.println("PASS native fog exposure and selection");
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
        for (var map : List.of(zone, other)) {
            map.setVisible(true);
            map.setHasFog(true);
            map.setVisionType(Zone.VisionType.NIGHT);
        }
        var alpha = token(zone, "Alpha", 0, NativeGameplayFixture.PLAYER, true);
        var beta = token(zone, "Beta", 200, "other-player", true);
        var shared = token(zone, "Explored in darkness", 400, "other-player", false);
        var individual = token(zone, "Alpha history", 600, "other-player", false);
        var foreign = token(zone, "Beta history", 800, "other-player", false);
        var unexplored = token(zone, "Unexplored", 1000, null, false);
        var hidden = token(zone, "Hidden", 1200, "other-player", false);
        hidden.setVisible(false);
        var ownerOnly = token(zone, "Owner only", 1400, "other-player", false);
        ownerOnly.setVisibleOnlyToOwner(true);
        var remote = token(other, "Other map", 400, "other-player", false);
        other.getExposedArea().add(area(other, remote));
        zone.getExposedArea().add(area(zone, shared));
        zone.getExposedArea().add(area(zone, beta));
        zone.getExposedArea().add(area(zone, hidden));
        zone.getExposedArea().add(area(zone, ownerOnly));
        zone.setExposedAreaMetaData(alpha.getExposedAreaGUID(), new ExposedAreaMetaData(area(zone, individual)));
        zone.setExposedAreaMetaData(beta.getExposedAreaGUID(), new ExposedAreaMetaData(area(zone, foreign)));

        var client = MapTool.getClient();
        var player = client.getPlayer();
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setUseIndividualViews(true);
        policy.setUseIndividualFOW(true);
        client.setServerPolicy(policy);
        var before = zone.toDto();
        var otherBefore = other.toDto();

        require(NativeContext.playerView(zone).getRole() == Player.Role.GM
                && NativeContext.playerView(zone).getTokens().equals(zone.getTokensFiltered(Token::getHasSight)), "GM fallback sources");
        expect(zone, alpha, beta, shared, individual, foreign, ownerOnly);
        AppState.setShowAsPlayer(true);
        require(NativeContext.playerView(zone).getRole() == Player.Role.PLAYER && player.isGM(),
                "effective role is separate from authenticated ownership");
        AppState.setShowAsPlayer(false);

        player.setRole(Player.Role.PLAYER);
        require(NativeContext.playerView(zone).getRole() == Player.Role.PLAYER
                && NativeContext.playerView(zone).getTokens().equals(List.of(alpha)), "strict Player fallback sources");
        expect(zone, alpha, beta, shared, individual);
        require(!zone.isTokenVisible(unexplored) && !zone.isTokenVisible(hidden)
                && !zone.isTokenVisible(foreign), "unexplored, hidden and foreign-history distinctions");
        require(other.isTokenVisible(remote) && !other.isTokenVisible(shared)
                && NativeContext.currentZone() == zone && NativeAdapter.selection.existingSelection(other) == null,
                "inactive-zone predicate uses exact zone without switching or creating selection");
        try {
            line(null, "[r: getExposedTokens('json')]", false);
            throw new AssertionError("Untrusted exposure accepted");
        } catch (ParserException expected) {
            require(expected.getMessage() != null, "native trust error");
        }
        player.setName("other-player");
        require(NativeContext.playerView(zone).getTokens().equals(List.of(beta)), "second Player fallback sources");
        expect(zone, alpha, beta, shared, foreign, ownerOnly);
        player.setName(NativeGameplayFixture.PLAYER);
        require(zone.toDto().equals(before) && other.toDto().equals(otherBefore), "read-only DTOs and fog histories");

        var selection = NativeContext.selection(zone);
        line(beta, "[h: selectTokens('Alpha|Alpha history|Beta history|Owner only', 0, '|')]", true);
        require(selection.getSelectedTokenIds().equals(java.util.Set.of(alpha.getId(), individual.getId())),
                "ownership and exposure admit only eligible selection");
        expect(zone, alpha, beta, shared, individual);
        line(beta, "[h: selectTokens('Unexplored', 1)]", true);
        require(!selection.getSelectedTokenIds().contains(unexplored.getId()), "append also rejects unexplored token");
        policy.setUseIndividualFOW(false);
        client.setServerPolicy(policy);
        expect(zone, alpha, beta, shared);
        policy.setUseIndividualFOW(true);
        client.setServerPolicy(policy);
        zone.setVisionType(Zone.VisionType.OFF);
        expect(zone, alpha, beta, shared);
        zone.setVisionType(Zone.VisionType.NIGHT);
        zone.setHasFog(false);
        expect(zone, alpha, beta, alpha, shared, individual, foreign, unexplored, ownerOnly);
        zone.setHasFog(true);

        NativeContext.switchMap(other);
        expect(other, null, remote);
        other.setVisible(false);
        expect(other, null);
        NativeContext.selection(other).replaceSelection(List.of(remote.getId()));
        require(NativeContext.selection(other).getSelectedTokenIds().isEmpty(), "hidden map selection inhibited");
    }

    private static Token token(Zone zone, String name, int x, String owner, boolean sight) {
        var token = new Token();
        token.setName(name);
        token.setX(x);
        token.setVisible(true);
        token.setHasSight(sight);
        token.setExposedAreaGUID(new GUID());
        if (owner != null) token.addOwner(owner);
        zone.putToken(token);
        return token;
    }

    private static Area area(Zone zone, Token token) {
        return new Area(token.getFootprintBounds(zone));
    }

    private static void expect(Zone zone, Token context, Token... included) throws ParserException {
        var ordered = zone.getAllTokens().stream().filter(List.of(included)::contains).toList();
        var ids = ordered.stream().map(t -> t.getId().toString()).toList();
        var names = ordered.stream().map(Token::getName).toList();
        require(JsonParser.parseString(line(context, "[r: getExposedTokens('json')]", true)).getAsJsonArray()
                .asList().stream().map(element -> element.getAsString()).toList().equals(ids), "native ordered IDs " + names);
        require(line(context, "[r: getExposedTokens()]", true).equals(String.join(",", ids)), "default ID delimiter");
        require(line(context, "[r: getExposedTokens('|')]", true).equals(String.join("|", ids)), "custom ID delimiter");
        require(line(context, "[r: getExposedTokenNames()]", true).equals(String.join(",", names)), "default name delimiter");
        require(line(context, "[r: getExposedTokenNames('|')]", true).equals(String.join("|", names)), "custom name delimiter");
        require(JsonParser.parseString(line(context, "[r: getExposedTokenNames('json')]", true)).getAsJsonArray()
                .asList().stream().map(element -> element.getAsString()).toList().equals(names), "native ordered names");
    }

    private static String line(Token token, String expression, boolean trusted) throws ParserException {
        var location = MacroLocationFactory.getInstance().createChatLocation();
        return MapTool.getParser().parseLine(token, expression, new MapToolMacroContext("fog fixture", location, trusted));
    }
}
