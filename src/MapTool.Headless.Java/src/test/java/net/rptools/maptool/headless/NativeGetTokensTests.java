// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.awt.geom.Area;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeGetTokensTests {
    private final Zone active;
    private final Zone inactive;
    private final Token alpha;
    private final Token bravo;
    private final Token charlie;
    private final Token delta;
    private final Token echo;
    private final Token object;
    private final Token background;
    private final Token remote;
    private final LightSource lantern = light("Lantern");
    private final LightSource candle = light("Candle");

    public static void main(String[] args) {
        int exit = 1;
        try {
            try (var fixture = NativeGameplayFixture.start()) {
                EventQueue.invokeAndWait(() -> {
                    try {
                        new NativeGetTokensTests(fixture).run();
                    } catch (ParserException failure) {
                        throw new AssertionError(failure);
                    }
                });
            }
            System.out.println("PASS native getTokens parameter and combination acceptance");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private NativeGetTokensTests(NativeGameplayFixture fixture) {
        active = fixture.zone();
        inactive = fixture.decoy();
        active.setName("Main");
        inactive.setName("Annex");
        configure(active);
        configure(inactive);
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setMovementMetric(WalkerMetric.ONE_ONE_ONE);
        MapTool.getClient().setServerPolicy(policy);

        alpha = token(active, "Alpha", 0, 0, Token.Type.PC, Zone.Layer.TOKEN, NativeGameplayFixture.PLAYER);
        bravo = token(active, "Bravo", 50, 0, Token.Type.PC, Zone.Layer.TOKEN, "Other");
        charlie = token(active, "Charlie", 100, 0, Token.Type.NPC, Zone.Layer.TOKEN,
                NativeGameplayFixture.PLAYER, "Other");
        delta = token(active, "Delta", 0, 50, Token.Type.NPC, Zone.Layer.TOKEN);
        echo = token(active, "Echo", 500, 0, Token.Type.NPC, Zone.Layer.GM);
        echo.setOwnedByAll(true);
        echo.setVisible(false);
        alpha.setZOrder(10);
        delta.setZOrder(-3);
        active.sortZOrder();
        object = token(active, "Object", 50, 50, Token.Type.PC, Zone.Layer.OBJECT);
        background = token(active, "Backdrop", -50, 0, Token.Type.NPC, Zone.Layer.BACKGROUND);
        token(active, "Lib:Utility", 0, 0, Token.Type.NPC, Zone.Layer.TOKEN);
        token(active, "image:Utility", 0, 0, Token.Type.NPC, Zone.Layer.OBJECT);
        remote = token(inactive, "Remote", 0, 0, Token.Type.PC, Zone.Layer.TOKEN);
        alpha.setState("Marked", true);
        alpha.setState("Wounded", new BigDecimal("2"));
        bravo.setState("Marked", BigDecimal.ZERO);
        bravo.setState("Wounded", true);
        charlie.setState("Marked", true);
        charlie.setState("Wounded", false);
        alpha.setPropertyType("Hero");
        bravo.setPropertyType("hero");
        charlie.setPropertyType("Monster");
        var props = MapTool.getCampaign().getCampaignProperties();
        var lights = new CategorizedLights();
        lights.addToCategory("Fixture", lantern);
        lights.addToCategory("Other", candle);
        props.setLightSources(lights);
        var sights = new Sights();
        sights.add(new SightType("Short", 10, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
        props.setSightTypes(sights);
        MapTool.getCampaign().replaceCampaignProperties(props);
        alpha.addLightSource(lantern.getId());
        alpha.addLightSource(candle.getId());
        echo.addLightSource(lantern.getId());
        alpha.setHasSight(true);
        alpha.setSightType("Short");
        active.setVisionType(Zone.VisionType.DAY);
        active.setHasFog(true);
        active.getExposedArea().add(new Area(alpha.getFootprintBounds(active)));
    }

    private void run() throws ParserException {
        var before = MapTool.getCampaign().toDto();
        signatures();
        ordinaryFilters();
        ownership();
        perspective();
        require(before.equals(MapTool.getCampaign().toDto()), "queries changed native campaign");
        spatial();
        require(NativeContext.currentZone() == active, "named map queries did not switch maps");
    }

    private void signatures() throws ParserException {
        var expected = ordered(active, alpha, bravo, charlie, delta, echo, object, background);
        equal(null, "getTokens()", String.join(",", ids(expected)), true);
        equal(null, "getTokens('::')", String.join("::", ids(expected)), true);
        equal(null, "getTokens('')", String.join("", ids(expected)), true);
        equal(null, "getTokens('JSON')", String.join("JSON", ids(expected)), true);
        equal(null, "getTokenNames()", String.join(",", names(expected)), true);
        equal(null, "getTokenNames('::')", String.join("::", names(expected)), true);
        check(active, null, null, alpha, bravo, charlie, delta, echo, object, background);
        check(active, null, "{}", alpha, bravo, charlie, delta, echo);
        check(active, null, "{\"layer\":[]}");
        equal(null, "getTokens(',','{\"layer\":[]}')", "", true);
        check(inactive, null, "{\"mapName\":\"Annex\"}", remote);
        rejects(null, "getTokens(',', '{}', 3)", true, null);
        rejects(null, "getTokens(',', '[]')", true, null);
        rejects(null, "getTokens(',', '')", true, null);
        rejects(null, "getTokens(',', '{broken')", true, null);
        rejects(null, "getTokens()", false, "permission");
        System.out.println("PASS signatures, ordering, delimiters and native errors");
    }

    private void ordinaryFilters() throws ParserException {
        check(active, null, "{\"pc\":true}", alpha, bravo);
        check(active, null, "{\"pc\":false}", charlie, delta, echo);
        check(active, null, "{\"npc\":1}", charlie, delta, echo);
        check(active, null, "{\"npc\":0}", alpha, bravo);
        check(active, null, "{\"npc\":\"false\"}", charlie, delta, echo);
        check(active, null, "{\"npc\":[]}", alpha, bravo);
        check(active, null, "{\"pc\":null}", charlie, delta, echo);
        check(active, null, "{\"npc\":true,\"pc\":true}");
        check(active, null, "{\"SetStates\":\"Marked\"}", alpha, charlie);
        check(active, null, "{\"setStates\":\"Wounded\"}", alpha, bravo);
        check(active, null, "{\"setStates\":[\"Marked\",\"Wounded\"]}", alpha);
        check(active, null, "{\"unsetStates\":[\"Marked\",\"Wounded\"]}", delta, echo);
        check(active, null, "{\"setStates\":\"Marked\",\"unsetStates\":\"Wounded\",\"npc\":true}", charlie);
        check(active, null, "{\"setStates\":\"missing\"}");
        check(active, null, "{\"setStates\":\"marked\"}");
        check(active, null, "{\"unsetStates\":\"missing\"}", alpha, bravo, charlie, delta, echo);
        check(active, null, "{\"setStates\":[]}", alpha, bravo, charlie, delta, echo);
        bad("{\"setStates\":{}}");
        bad("{\"unsetStates\":null}");
        check(active, null, "{\"propertyType\":\"Hero\"}", alpha);
        check(active, null, "{\"propertyType\":[\"Hero\",\"hero\"]}", alpha, bravo);
        check(active, null, "{\"propertyType\":\"HERO\"}");
        check(active, null, "{\"propertyType\":[]}");
        bad("{\"propertyType\":{}}");
        for (String layer : List.of("gm", "HIDDEN")) check(active, null, "{\"layer\":\"" + layer + "\"}", echo);
        check(active, null, "{\"layer\":\"TOKEN\"}", alpha, bravo, charlie, delta);
        check(active, null, "{\"layer\":\"OBJECT\",\"pc\":true}", object);
        check(active, null, "{\"layer\":\"BACKGROUND\"}", background);
        check(active, null, "{\"layer\":[\"object\",\"background\",\"object\"]}", object, background);
        bad("{\"layer\":\"bad\"}");
        bad("{\"layer\":null}");
        check(active, null, "{\"mapName\":\"Main\"}", alpha, bravo, charlie, delta, echo);
        check(inactive, null, "{\"mapName\":\"Annex\",\"layer\":[\"TOKEN\",\"GM\"]}", remote);
        check(active, null, "{\"MAPNAME\":\"Annex\",\"LAYER\":[]}", alpha, bravo, charlie, delta, echo);
        bad("{\"mapName\":\"annex\"}");
        bad("{\"mapName\":\"missing\"}");
        bad("{\"mapName\":\"" + inactive.getId() + "\"}");
        bad("{\"mapName\":null}");
        check(active, null, "{\"exposed\":true,\"unknown\":{}}", alpha, bravo, charlie, delta, echo);
        lights();
        System.out.println("PASS states, classification, property type, layers, maps, lights and ignored conditions");
    }

    private void lights() throws ParserException {
        check(active, null, "{\"light\":true}", alpha, echo);
        check(active, null, "{\"light\":1}", alpha, echo);
        check(active, null, "{\"light\":false}", bravo, charlie, delta);
        check(active, null, "{\"light\":0}", bravo, charlie, delta);
        check(active, null, "{\"light\":{}}", alpha, echo);
        check(active, null, "{\"light\":{\"category\":\"Fixture\"}}", alpha, echo);
        check(active, null, "{\"light\":{\"name\":\"Candle\"}}");
        check(active, null, "{\"light\":{\"category\":\"Other\",\"name\":\"Lantern\"}}");
        check(active, null, "{\"light\":{\"category\":\"Other\",\"name\":\"Candle\",\"value\":false}}",
                bravo, charlie, delta, echo);
        check(active, null, "{\"light\":{\"category\":\"*\",\"name\":\"missing\"}}");
        bad("{\"light\":{\"category\":\"bad\"}}");
        bad("{\"light\":[]}");
        bad("{\"light\":2}");
        bad("{\"light\":null}");
        // The pinned wildcard helper returns false after searching the first campaign category.
        check(active, null, "{\"light\":{\"name\":\"Lantern\"}}", alpha, echo);
        check(active, null, "{\"light\":{\"category\":\"Other\",\"name\":\"Candle\"}}", alpha);
        bad("{\"light\":{\"category\":\"$token\"}}");
        bravo.addLightSource(candle.getId());
        check(active, null, "{\"light\":{\"category\":\"Other\",\"name\":\"Candle\"}}", alpha, bravo);
        bravo.removeLightSource(candle.getId());
        check(active, null, "{\"light\":{\"category\":\"Other\",\"name\":\"Candle\"}}", alpha);
    }

    private void ownership() throws ParserException {
        var player = MapTool.getPlayer();
        for (var role : List.of(Player.Role.GM, Player.Role.PLAYER)) {
            player.setRole(role);
            var self = role == Player.Role.GM ? alpha : bravo;
            var foreign = role == Player.Role.GM ? bravo : alpha;
            player.setName(role == Player.Role.GM ? NativeGameplayFixture.PLAYER : "Other");
            owned("\"Se-Lf\"", self, charlie, echo);
            owned("1", self, charlie, echo);
            owned("\"notself\"", foreign, delta);
            owned("0", foreign, delta);
            owned("\"others\"", foreign);
            owned("\"any\"", alpha, bravo, charlie, echo);
            owned("\"none\"", delta);
            owned("\"single\"", alpha, bravo);
            owned("\"multiple\"", charlie, echo);
            owned("\"byall\"", echo);
            owned("\"notbyall\"", alpha, bravo, charlie, delta);
            owned("[\"Other\"]", bravo, charlie, echo);
            owned("[\"Other\",\"" + NativeGameplayFixture.PLAYER + "\"]", alpha, bravo, charlie, echo);
            owned("[\"other\"]", echo);
            owned("[]");
            owned("\"array\"");
            owned("\"invalid\"");
            owned("true");
            owned("false");
            bad("{\"owned\":{}}");
            bad("{\"owned\":null}");
            check(active, null, "{\"owned\":\"single\",\"propertyType\":\"Hero\"}", alpha);
        }
        player.setName(NativeGameplayFixture.PLAYER);
        player.setRole(Player.Role.GM);
        System.out.println("PASS ownership modes and arrays under distinct isolated GM and Player identities");
    }

    private void perspective() throws ParserException {
        var selection = NativeContext.selection(active);
        selection.replaceSelection(List.of());
        check(active, null, "{\"selected\":true}");
        check(active, null, "{\"selected\":false}", alpha, bravo, charlie, delta, echo);
        selection.replaceSelection(List.of(alpha.getId()));
        check(active, null, "{\"selected\":true}", alpha);
        selection.replaceSelection(List.of(alpha.getId(), bravo.getId()));
        check(active, null, "{\"selected\":true}", alpha, bravo);
        check(active, null, "{\"current\":true}");
        check(active, bravo, "{\"current\":true}", bravo);
        check(active, bravo, "{\"current\":false}", alpha, charlie, delta, echo);
        check(active, bravo, "{\"impersonated\":true}");
        equal(null, "impersonate('Alpha')", "Alpha", true);
        check(active, bravo, "{\"selected\":true,\"impersonated\":true}", alpha);
        check(active, bravo, "{\"impersonated\":true,\"current\":true}");
        check(active, bravo, "{\"impersonated\":false,\"selected\":true}", bravo);
        check(inactive, null, "{\"mapName\":\"Annex\",\"selected\":false,\"impersonated\":false}", remote);
        NativeContext.selection(inactive).replaceSelection(List.of(remote.getId()));
        check(inactive, null, "{\"mapName\":\"Annex\",\"selected\":true}", remote);
        var switched = line(alpha, "[h: switchToken('Bravo')][r: getTokenNames('json','{\"current\":true}')]", true);
        require(switched.equals("[\"Bravo\"]"), "line-local switch: " + switched);
        check(active, alpha, "{\"impersonated\":true}", alpha);
        equal(null, "impersonate('')", "", true);
        var player = MapTool.getPlayer();
        for (var role : List.of(Player.Role.GM, Player.Role.PLAYER)) {
            player.setRole(role);
            check(active, alpha, "{\"pc\":true,\"npc\":true,\"visible\":true}");
            check(active, alpha, "{\"layer\":[],\"visible\":false}");
            rejects(alpha, query("getTokens", "{\"visible\":true}"), true, "visibility is unavailable");
            rejects(alpha, query("getTokenNames", "{\"visible\":false}"), true, "visibility is unavailable");
            rejects(alpha, query("getTokens", "{\"visible\":true,\"pc\":true,\"npc\":true}"), true,
                    "visibility is unavailable");
            equal(alpha, "isVisible(25,25)", "1", false);
            equal(alpha, "isVisible(525,25)", "0", false);
            equal(alpha, "getExposedTokenNames('json')", "[\"Alpha\"]", true);
        }
        check(active, alpha, "{\"selected\":true,\"current\":true}", alpha);
        inactive.setVisible(false);
        // Trusted MTScript access is observed separately from normal player map navigation.
        check(inactive, null, "{\"mapName\":\"Annex\"}", remote);
        rejects(null, query("getTokens", "{\"mapName\":\"Annex\"}"), false, "permission");
        System.out.println("OBSERVED trusted isolated Player can query a hidden named map; typed untrusted call denied");
        inactive.setVisible(true);
        player.setRole(Player.Role.GM);
        System.out.println("PASS context, selection, viewport boundary and separate sight/exposure controls");
    }

    private void spatial() throws ParserException {
        check(active, null, "{\"range\":{\"token\":\"" + alpha.getId()
                + "\",\"from\":\"5\",\"upto\":\"5\"}}", bravo, delta);
        check(active, null, "{\"area\":{\"token\":\"" + alpha.getId()
                + "\",\"offsets\":[{\"x\":\"1\",\"y\":0,\"ignored\":true}]}}", bravo);
        check(active, null, "{\"range\":{\"token\":\"Alpha\",\"from\":5,\"upto\":5}}", bravo, delta);
        check(active, null, "{\"range\":{\"token\":\"Alpha\",\"from\":1,\"upto\":1,\"distancePerCell\":false}}",
                bravo, delta);
        check(active, null, "{\"range\":{\"token\":\"Alpha\"}}", bravo, charlie, delta, echo);
        check(active, null, "{\"range\":{\"token\":\"Alpha\",\"upto\":0}}");
        check(active, alpha, "{\"range\":{\"upto\":5},\"owned\":\"any\",\"layer\":\"TOKEN\"}", bravo);
        check(active, alpha, "{\"range\":{\"upto\":10},\"light\":false}", bravo, charlie, delta);
        check(active, null, "{\"range\":{\"token\":\"Alpha\",\"upto\":10},\"area\":{\"token\":\"Alpha\","
                + "\"offsets\":[{\"x\":0,\"y\":0},{\"x\":2,\"y\":0}]}}", charlie);
        check(active, alpha, "{\"layer\":[\"TOKEN\",\"BACKGROUND\"],\"area\":{\"metric\":\"ignored\","
                + "\"offsets\":[{\"x\":-1,\"y\":0},{\"x\":0,\"y\":1},{\"x\":2,\"y\":0}]}}",
                background, delta, charlie);
        check(active, alpha, "{\"area\":{\"offsets\":[]}}");
        check(inactive, null, "{\"mapName\":\"Annex\",\"area\":{\"token\":\"Remote\",\"offsets\":[{\"x\":0,\"y\":0}]}}",
                remote);
        check(inactive, null, "{\"mapName\":\"Annex\",\"range\":{\"token\":\"Remote\"}}");
        equal(null, "impersonate('Alpha')", "Alpha", true);
        check(active, echo, "{\"range\":{\"upto\":5}}", bravo, delta);
        check(active, echo, "{\"area\":{\"offsets\":[{\"x\":0,\"y\":0}]}}", alpha);
        equal(null, "impersonate('')", "", true);
        bad("{\"range\":{}}");
        bad("{\"range\":[]}");
        bad("{\"range\":{\"token\":\"missing\"}}");
        bad("{\"range\":{\"token\":\"Remote\"}}");
        bad("{\"range\":{\"token\":\"Alpha\",\"metric\":\"bad\"}}");
        bad("{\"range\":{\"token\":\"Alpha\",\"from\":\"bad\"}}");
        bad("{\"area\":{}}");
        bad("{\"area\":{\"token\":\"Alpha\"}}");
        bad("{\"area\":{\"token\":\"Alpha\",\"offsets\":[{\"x\":0}]}}");
        bad("{\"area\":{\"token\":\"Alpha\",\"offsets\":[0]}}");
        bad("{\"area\":{\"token\":\"Alpha\",\"offsets\":[{\"x\":\"bad\",\"y\":0}]}}");
        rejects(remote, query("getTokens", "{\"range\":{}}"), true, "filter map");
        var detached = new Token();
        detached.setName("Detached");
        rejects(detached, query("getTokens", "{\"range\":{}}"), true, null);

        var before = MapTool.getCampaign().toDto();
        for (var metric : WalkerMetric.values()) {
            var distance = switch (metric) {
                case NO_DIAGONALS, MANHATTAN -> 2;
                case ONE_TWO_ONE, ONE_ONE_ONE -> 1;
            };
            var range = "\"layer\":\"OBJECT\",\"range\":{\"token\":\"Alpha\",\"distancePerCell\":false,"
                    + "\"metric\":\"" + metric.name() + "\",\"from\":" + distance + ",\"upto\":";
            check(active, null, "{" + range + distance + "}}", object);
            check(active, null, "{" + range + (distance - 1) + "}}");
        }
        var straightLine = "{\"layer\":\"OBJECT\",\"range\":{\"token\":\"Alpha\","
                + "\"metric\":\"NO_GRID\",\"distancePerCell\":false,\"upto\":";
        check(active, null, straightLine + "1}}");
        check(active, null, straightLine + "2}}", object);
        require(before.equals(MapTool.getCampaign().toDto()), "spatial reads changed native campaign");
        geometry(new IsometricGrid(), "Iso");
        geometry(new HexGridHorizontal(), "HexH");
        geometry(new HexGridVertical(), "HexV");
        geometry(new GridlessGrid(), "Gridless");
        footprint();
        var old = token(active, "Old source", 0, 0, Token.Type.PC, Zone.Layer.TOKEN);
        active.removeTokens(List.of(old.getId()));
        rejects(old, query("getTokens", "{\"range\":{}}"), true, null);
        var duplicate = new Token();
        duplicate.setId(alpha.getId());
        inactive.putToken(duplicate);
        rejects(null, query("getTokens", "{\"range\":{\"token\":\"Alpha\"}}"), true, "Ambiguous");
        rejects(null, query("getTokens", "{\"area\":{\"token\":\"Alpha\",\"offsets\":[]}}"), true, "Ambiguous");
        inactive.removeTokens(List.of(duplicate.getId()));
        System.out.println("PASS range and area source resolution, metrics, grids, footprints and intersections");
    }

    private void geometry(Grid grid, String name) throws ParserException {
        var map = new Zone();
        map.setName(name);
        map.setGrid(grid);
        map.setBackgroundPaint(new DrawableColorPaint(0));
        configure(map);
        MapTool.getCampaign().putZone(map);
        var source = token(map, "Source", 0, 0, Token.Type.PC, Zone.Layer.TOKEN);
        var neighbor = token(map, "Same position", 0, 0, Token.Type.NPC, Zone.Layer.TOKEN);
        token(map, "Distant", 500, 500, Token.Type.NPC, Zone.Layer.TOKEN);
        if (grid instanceof GridlessGrid) {
            for (var occupant : List.of(source, neighbor)) {
                occupant.setWidth(40);
                occupant.setHeight(40);
                occupant.setSnapToGrid(false);
            }
        }
        var mapArg = "{\"mapName\":\"" + name + "\",";
        check(map, null, mapArg + "\"range\":{\"token\":\"Source\",\"from\":0,\"upto\":0}}", neighbor);
        check(map, null, mapArg + "\"area\":{\"token\":\"Source\",\"offsets\":[{\"x\":0,\"y\":0}]}}",
                source, neighbor);
        if (grid instanceof GridlessGrid) {
            check(map, null, mapArg + "\"area\":{\"token\":\"Source\",\"offsets\":[{\"x\":10,\"y\":10}]}}",
                    source, neighbor);
            check(map, null, mapArg + "\"area\":{\"token\":\"Source\",\"offsets\":[{\"x\":75,\"y\":75}]}}");
        }
    }

    private void footprint() throws ParserException {
        var grid = active.getGrid();
        var large = grid.getFootprints().stream()
                .filter(size -> size.getOccupiedCells(new CellPoint(0, 0)).size() > 1).findFirst().orElseThrow();
        var target = token(active, "Large", 300, 300, Token.Type.PC, Zone.Layer.OBJECT);
        target.setFootprint(grid, large);
        var origin = grid.convert(new ZonePoint(target.getX(), target.getY()));
        var overhang = target.getOccupiedCells(grid).stream().filter(cell -> !cell.equals(origin)).findFirst().orElseThrow();
        var probe = grid.convert(overhang);
        var source = token(active, "Probe", probe.x, probe.y, Token.Type.PC, Zone.Layer.TOKEN);
        check(active, source, "{\"layer\":\"OBJECT\",\"area\":{\"offsets\":[{\"x\":0,\"y\":0}]}}", target);
        check(active, source, "{\"layer\":\"OBJECT\",\"range\":{\"from\":0,\"upto\":0}}", target);
    }

    private void owned(String value, Token... expected) throws ParserException {
        check(active, null, "{\"owned\":" + value + "}", expected);
    }

    private static void configure(Zone zone) {
        zone.setVisible(true);
        zone.getGrid().setSize(50);
        zone.setUnitsPerCell(5);
    }

    private static LightSource light(String name) {
        return LightSource.createRegular(name, new GUID(), LightSource.Type.NORMAL, false, true,
                List.of(new Light(ShapeType.CIRCLE, 0, 10, 0, 0, null, 40, false, false)));
    }

    private static Token token(Zone zone, String name, int x, int y, Token.Type type, Zone.Layer layer,
                               String... owners) {
        var token = new Token();
        token.setName(name);
        token.setX(x);
        token.setY(y);
        token.setVisible(true);
        token.setSnapToGrid(true);
        token.setSnapToScale(true);
        token.setType(type);
        token.setLayer(layer);
        for (var owner : owners) token.addOwner(owner);
        zone.putToken(token);
        return token;
    }

    private static List<Token> ordered(Zone zone, Token... expected) {
        var members = Set.of(expected);
        var ordered = zone.getAllTokens().stream().filter(members::contains).toList();
        require(ordered.size() == expected.length, "expected tokens belong to " + zone.getName() + ": "
                + Arrays.toString(expected));
        return ordered;
    }

    private static List<String> ids(List<Token> tokens) {
        return tokens.stream().map(token -> token.getId().toString()).toList();
    }

    private static List<String> names(List<Token> tokens) {
        return tokens.stream().map(Token::getName).toList();
    }

    private static void check(Zone zone, Token context, String conditions, Token... expected) throws ParserException {
        var order = ordered(zone, expected);
        json(context, query("getTokens", conditions), ids(order));
        json(context, query("getTokenNames", conditions), names(order));
    }

    private static void json(Token context, String expression, List<String> expected) throws ParserException {
        var actual = JsonParser.parseString(line(context, "[r: " + expression + "]", true))
                .getAsJsonArray().asList().stream().map(item -> item.getAsString()).toList();
        require(actual.equals(expected), expression + " returned " + actual + "; expected " + expected);
    }

    private static String query(String function, String conditions) {
        return function + "('json'" + (conditions == null ? "" : ",'" + conditions + "'") + ")";
    }

    private static void bad(String conditions) throws ParserException {
        rejects(null, query("getTokens", conditions), true, null);
    }

    private static void equal(Token context, String expression, String expected, boolean trusted)
            throws ParserException {
        var actual = line(context, "[r: " + expression + "]", trusted);
        require(expected.equals(actual), expression + " returned " + actual + "; expected " + expected);
    }

    private static void rejects(Token context, String expression, boolean trusted, String diagnostic)
            throws ParserException {
        try {
            var actual = line(context, "[r: " + expression + "]", trusted);
            throw new AssertionError("Expected native rejection for " + expression + "; got " + actual);
        } catch (ParserException error) {
            require(diagnostic == null || error.getMessage().contains(diagnostic), error.getMessage());
        }
    }

    private static String line(Token context, String expression, boolean trusted) throws ParserException {
        var location = MacroLocationFactory.getInstance().createChatLocation();
        return MapTool.getParser().parseLine(context, expression,
                new MapToolMacroContext("getTokens acceptance", location, trusted));
    }
}
