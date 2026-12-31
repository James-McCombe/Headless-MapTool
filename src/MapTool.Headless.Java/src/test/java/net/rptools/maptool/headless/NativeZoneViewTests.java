// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.List;
import net.rptools.maptool.client.ui.zone.ZoneView;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.SetVisionTypeMsg;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.TopologyTypeDto;
import net.rptools.maptool.server.proto.UpdateCampaignMsg;
import net.rptools.maptool.server.proto.UpdateMaskTopologyMsg;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeZoneViewTests {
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
                verifyIncomingUpdates(fixture);
            }
            System.out.println("PASS native ZoneView calculations");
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
        for (var map : List.of(zone, other)) {
            map.setVisible(true);
            map.setHasFog(true);
            map.setVisionType(Zone.VisionType.DAY);
            map.setUnitsPerCell(5);
            map.getGrid().setSize(50);
        }
        var properties = client.getCampaign().getCampaignProperties();
        var lights = new CategorizedLights();
        var strong = light("Strong", 80);
        var weak = light("Weak", 40);
        var dark = light("Dark", -80);
        for (var source : List.of(strong, weak, dark)) lights.addToCategory("Fixture", source);
        properties.setLightSources(lights);
        var sights = new Sights();
        sights.add(new SightType("Long", 50, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
        sights.add(new SightType("Short", 5, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
        properties.setSightTypes(sights);
        client.getCampaign().replaceCampaignProperties(properties);

        var viewer = token(zone, "Viewer", 0, "Long", NativeGameplayFixture.PLAYER);
        var second = token(zone, "Second", 250, "Short", "other-player");
        var target = token(zone, "Target", 50, null, null);
        token(zone, "Far", 250, null, null);
        var emitter = token(other, "Emitter", 0, null, null);
        var remoteViewer = token(other, "Remote viewer", 0, "Short", "other-player");
        emitter.addLightSource(weak.getId());
        emitter.addLightSource(strong.getId());
        var shadow = token(other, "Shadow", 0, null, null);
        shadow.setVisible(false);
        shadow.addLightSource(dark.getId());
        other.setVisionType(Zone.VisionType.NIGHT);

        zone.getExposedArea().add(new Area(new Rectangle(245, 0, 70, 50)));
        viewer.setExposedAreaGUID(new GUID());
        zone.setExposedAreaMetaData(viewer.getExposedAreaGUID(),
                new ExposedAreaMetaData(new Area(new Rectangle(245, 0, 70, 50))));
        var wall = new Area(new Rectangle(150, -1000, 10, 2000));
        zone.updateMaskTopology(wall, false, Zone.TopologyType.WALL_VBL);
        var before = client.getCampaign().toDto();

        value(viewer, "[r: isVisible(75,25)]", "1", false);
        value(viewer, "[r: isVisible(275,25)]", "0", false);
        value(null, "[r: isVisible(75,25,'Viewer')]", "1", true);
        value(null, "[r: isVisible(75,25,'Second')]", "0", true);
        var samples = JsonParser.parseString(line(viewer, "[r: canSeeToken('Target')]", true)).getAsJsonArray();
        require(samples.asList().stream().map(e -> e.getAsString()).toList()
                .equals(List.of("TOP_LEFT", "BOTTOM_LEFT", "TOP_RIGHT", "BOTTOM_RIGHT", "CENTER")),
                "native target samples and order");
        value(viewer, "[r: canSeeToken('Far','Viewer')]", "[]", true);
        value(null, "[r: getIllumination(25,25,'Fixture decoy map')]", "-80", true);
        value(null, "[r: getIllumination(25,25,'Fixture decoy map',json.null)]", "-80", true);
        value(null, "[r: getIllumination(25,25,'Fixture decoy map','[]')]", "-80", true);
        value(null, "[r: getIllumination(25,25,'Fixture decoy map','[\"Emitter\"]')]", "-80", true);
        require(NativeContext.currentZone() == zone, "explicit inactive map leaves active map alone");
        require(before.equals(client.getCampaign().toDto()), "calculations preserve serialized campaign");

        var view = NativeContext.calculationView(zone, "isVisible");
        var perspective = NativeContext.playerView(zone);
        require(view.getVisibleArea(viewer, perspective) == view.getVisibleArea(viewer, perspective),
                "native caches are reused within the calculation object");
        require(view != NativeContext.calculationView(zone, "isVisible"), "no cross-read cache");
        try {
            new MapToolEventBus().getMainEventBus().unregister(view);
            throw new AssertionError("calculation view was registered");
        } catch (IllegalArgumentException expected) {
            // The shared bus does not own the calculation view.
        }
        var eventView = new ZoneView(zone);
        try {
            require(eventView.getVisibleArea(viewer, perspective).contains(75, 25)
                    && !eventView.getVisibleArea(viewer, perspective).contains(275, 25),
                    "same native geometry through the renderer's constructor");
        } finally {
            new MapToolEventBus().getMainEventBus().unregister(eventView);
        }

        client.getPlayer().setRole(Player.Role.PLAYER);
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setUseIndividualViews(true);
        policy.setUseIndividualFOW(true);
        client.setServerPolicy(policy);
        require(NativeContext.playerView(zone).getTokens().equals(List.of(viewer)), "first Player sources");
        value(null, "[r: getIllumination(25,25,'Fixture decoy map')]", "80", true);
        value(viewer, "[r: isVisible(75,25)]", "1", false);
        var player = client.getPlayer();
        player.setName("other-player");
        require(NativeContext.playerView(zone).getTokens().equals(List.of(second)), "second Player sources");
        value(second, "[r: isVisible(75,25)]", "0", false);
        target.setVisibleOnlyToOwner(true);
        value(viewer, "[r: canSeeToken('Target')]", "[]", true);
        target.setVisibleOnlyToOwner(false);
        other.setVisible(false);
        rejects(() -> line(null, "[r: getIllumination(25,25,'Fixture decoy map')]", true));
        rejects(() -> line(null, "[r: isVisible(75,25,'Viewer')]", false));
        require(rejection(() -> line(null, "[r: canSeeToken('Emitter','Emitter','Fixture decoy map')]", true))
                .equals(rejection(() -> line(null, "[r: canSeeToken('Missing','Missing','Fixture decoy map')]", true))),
                "hidden map rejection does not disclose whether the tokens exist");
        rejects(() -> line(null, "[r: getIllumination(25,25)]", false));

        // Fixture-only model changes between native reads expose stale view caches.
        player.setRole(Player.Role.GM);
        zone.updateMaskTopology(wall, true, Zone.TopologyType.WALL_VBL);
        value(viewer, "[r: isVisible(275,25)]", "1", false);
        zone.setVisionType(Zone.VisionType.NIGHT);
        value(viewer, "[r: isVisible(75,25)]", "0", false);
        other.removeTokens(List.of(shadow.getId()));
        value(null, "[r: getIllumination(25,25,'Fixture decoy map')]", "80", true);
        var remoteSamples = JsonParser.parseString(line(null,
                "[r: canSeeToken('Emitter','Remote viewer','Fixture decoy map')]", true)).getAsJsonArray();
        require(remoteSamples.size() == 5 && NativeContext.currentZone() == zone,
                "positive explicit inactive-map sight does not switch the current map");
        NativeContext.switchMap(other);
        value(remoteViewer, "[r: isVisible(25,25)]", "1", false);
        value(null, "[r: getIllumination(25,25)]", "80", true);
        rejects(() -> line(viewer, "[r: isVisible(75,25)]", true));
    }

    private static void verifyIncomingUpdates(NativeGameplayFixture fixture) throws Exception {
        var zone = fixture.zone();
        var other = fixture.decoy();
        var client = MapTool.getClient();
        String farSight = "[r: canSeeToken('Far','Viewer','" + zone.getName() + "')]";
        String lumens = "[r: getIllumination(25,25,'Fixture decoy map')]";
        var wall = new Area(new Rectangle(150, -1000, 10, 2000));
        checkRead(() -> value(null, farSight, "[]", true));

        update(Message.newBuilder().setSetVisionTypeMsg(SetVisionTypeMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setVision(ZoneDto.VisionTypeDto.DAY)).build(),
                () -> require(line(null, farSight, true).contains("CENTER"), "inactive map DAY received"));

        // The native listener used by the desktop sees the same model topology changes.
        var observed = new ZoneView[1];
        var source = zone.getTokenByName("Viewer");
        try {
            checkRead(() -> {
                observed[0] = new ZoneView(zone);
                require(observed[0].getVisibleArea(source, NativeContext.playerView(zone)).contains(275, 25),
                        "registered view primed before topology event");
            });
            update(topology(zone, wall, false), () -> {
                require(NativeContext.currentZone() == other, "VBL message preserves active map");
                value(null, farSight, "[]", true);
                require(!observed[0].getVisibleArea(source, NativeContext.playerView(zone)).contains(275, 25),
                        "native topology event invalidates registered view");
            });
            update(topology(zone, wall, true), () -> {
                require(line(null, farSight, true).contains("CENTER"), "fresh inactive sight after wall removal");
                require(observed[0].getVisibleArea(source, NativeContext.playerView(zone)).contains(275, 25),
                        "registered view updated after wall removal");
            });
        } finally {
            if (observed[0] != null)
                EventQueue.invokeAndWait(() -> new MapToolEventBus().getMainEventBus().unregister(observed[0]));
        }

        update(sightType(zone, source, "Short"), () -> value(null, farSight, "[]", true));
        update(sightType(zone, source, "Long"),
                () -> require(line(null, farSight, true).contains("CENTER"), "sight range refreshed"));

        checkRead(() -> {
            NativeContext.switchMap(zone);
            value(null, lumens, "80", true);
        });
        var properties = client.getCampaign().getCampaignProperties();
        var weaker = new CategorizedLights();
        for (var sourceLight : properties.getLightSources().getCategory("Fixture").orElseThrow().lights()) {
            if ("Weak".equals(sourceLight.getName())) weaker.addToCategory("Fixture", sourceLight);
        }
        properties.setLightSources(weaker);
        update(Message.newBuilder().setUpdateCampaignMsg(UpdateCampaignMsg.newBuilder()
                .setProperties(properties.toDto())).build(), () -> value(null, lumens, "40", true));
        var replacement = new CategorizedLights();
        for (var sourceLight : weaker.getCategory("Fixture").orElseThrow().lights()) {
            replacement.addToCategory("Fixture",
                    LightSource.createRegular("Weak", sourceLight.getId(), LightSource.Type.NORMAL, false, true,
                            List.of(new Light(ShapeType.CIRCLE, 0, 20, 0, 0, null, 120, false, false))));
        }
        properties.setLightSources(replacement);
        update(Message.newBuilder().setUpdateCampaignMsg(UpdateCampaignMsg.newBuilder()
                .setProperties(properties.toDto())).build(), () -> value(null, lumens, "120", true));
        properties.setLightSources(new CategorizedLights());
        update(Message.newBuilder().setUpdateCampaignMsg(UpdateCampaignMsg.newBuilder()
                .setProperties(properties.toDto())).build(), () -> value(null, lumens, "0", true));
        System.out.println("PASS native vision mode, topology events and campaign light replacement");
    }

    private static Message sightType(Zone zone, Token token, String sight) {
        return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setTokenGuid(token.getId().toString())
                .setProperty(TokenUpdateDto.setSightType)
                .addValues(TokenPropertyValueDto.newBuilder().setStringValue(sight))).build();
    }

    private static Message topology(Zone zone, Area area, boolean erase) {
        return Message.newBuilder().setUpdateMaskTopologyMsg(UpdateMaskTopologyMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setArea(Mapper.map(area)).setErase(erase)
                .setType(TopologyTypeDto.WALL_VBL)).build();
    }

    private static void update(Message message, ReadCheck check) throws Exception {
        NativeEvents.enqueue(MapTool.getClient(), message);
        checkRead(() -> {
            require(StageOne.failure.get() == null, "native update applied");
            check.verify();
        });
    }

    private interface ReadCheck {
        void verify() throws ParserException;
    }

    private static void checkRead(ReadCheck check) throws Exception {
        EventQueue.invokeAndWait(() -> {
            try {
                check.verify();
            } catch (ParserException error) {
                throw new AssertionError(error);
            }
        });
    }

    private static Token token(Zone zone, String name, int x, String sight, String owner) {
        var token = new Token();
        token.setName(name);
        token.setX(x);
        token.setSnapToGrid(true);
        token.setVisible(true);
        token.setType(Token.Type.PC);
        token.setHasSight(sight != null);
        if (sight != null) token.setSightType(sight);
        if (owner != null) token.addOwner(owner);
        zone.putToken(token);
        return token;
    }

    private static LightSource light(String name, int lumens) {
        return LightSource.createRegular(name, new GUID(), LightSource.Type.NORMAL, false, true,
                List.of(new Light(ShapeType.CIRCLE, 0, 20, 0, 0, null, lumens, false, false)));
    }

    private static void value(Token token, String macro, String expected, boolean trusted) throws ParserException {
        var result = line(token, macro, trusted);
        require(result.equals(expected), macro + " expected " + expected + ", actual " + result);
    }

    private interface NativeRead {
        String run() throws ParserException;
    }

    private static void rejects(NativeRead read) {
        rejection(read);
    }

    private static String rejection(NativeRead read) {
        try {
            read.run();
            throw new AssertionError("Expected a native parser error");
        } catch (ParserException expected) {
            return expected.getMessage();
        }
    }

    private static String line(Token token, String expression, boolean trusted) throws ParserException {
        var location = MacroLocationFactory.getInstance().createChatLocation();
        return MapTool.getParser().parseLine(token, expression, new MapToolMacroContext("fog fixture", location, trusted));
    }
}
