// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.io.FilePermission;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.simple.connection.DirectConnection;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.client.ui.startserverdialog.StartServerDialogPreferences;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

final class NativeFogSessionTests {
    private final LinkedBlockingQueue<Message> received = new LinkedBlockingQueue<>();
    private final AtomicReference<DirectConnection.Pair> connection = new AtomicReference<>();
    private final AtomicReference<Throwable> edtFailure = new AtomicReference<>();
    private Zone zone;
    private Token alpha;
    private Token beta;
    private Token spare;

    public static void main(String[] args) {
        int exit = 1;
        var fixture = new NativeFogSessionTests();
        try {
            try {
                fixture.run();
            } finally {
                EventQueue.invokeAndWait(MapTool::closeHeadlessPersonalServer);
            }
            require(MapTool.getClient() == null && MapTool.getServer() == null
                    && !fixture.connection.get().clientSide().isAlive(), "owned session shut down");
            fixture.requireCleanEdt();
            System.out.println("PASS native fog client, server, serialized restoration and copy");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private void run() throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        require(IsolatedPreferencesFactory.isActive(), "isolated preferences");
        turn(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread, failure) ->
                    edtFailure.compareAndSet(null, failure));
            var prefs = new StartServerDialogPreferences();
            require(!prefs.getUseStrictTokenOwnership() && !prefs.getPlayersCanRevealVision()
                    && !prefs.getGmRevealsVisionForUnownedTokens() && !prefs.isAutoRevealOnMovement()
                    && !prefs.getUseIndividualViews() && !prefs.getUseIndividualFOW(),
                    "fresh dialog exposure defaults");
            require(!AppPreferences.autoRevealVisionOnGMMovement.get()
                    && ZoneFactory.createZone().getVisionType() == Zone.VisionType.OFF,
                    "fresh native map and personal movement defaults");
            MapTool.initializeHeadlessApplication();
            var campaign = new Campaign();
            zone = new Zone();
            zone.setName("Fog fixture");
            zone.setGrid(new SquareGrid());
            zone.getGrid().setSize(50);
            zone.setUnitsPerCell(5);
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            zone.setVisionType(Zone.VisionType.DAY);
            zone.setHasFog(true);
            zone.setVisible(true);
            campaign.putZone(zone);
            MapTool.installDetachedStartupCampaign(campaign);
            var props = campaign.getCampaignProperties();
            var sights = new Sights();
            sights.add(new SightType("Fixture circle", 10, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
            props.setSightTypes(sights);
            campaign.replaceCampaignProperties(props);
            MapTool.startHeadlessPersonalServer(campaign, connection::set);
            var defaults = MapTool.getServerPolicy();
            require(!defaults.useStrictTokenManagement() && !defaults.getPlayersCanRevealVision()
                    && !defaults.getGmRevealsVisionForUnownedTokens() && !defaults.isAutoRevealOnMovement()
                    && !defaults.isUseIndividualViews() && !defaults.isUseIndividualFOW()
                    && defaults.toDto().equals(MapTool.getServer().getPolicy().toDto()),
                    "personal client and server policy defaults");
            NativeAdapter.selection.reconcile(MapTool.getClient());
            NativeContext.switchMap(zone);
            connection.get().serverSide().addMessageHandler((id, bytes) -> {
                try {
                    received.add(Message.parseFrom(bytes));
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
        });
        turn(() -> {
            alpha = token("Alpha", 0, "first-player", Token.Type.PC);
            beta = token("Beta", 600, "second-player", Token.Type.PC);
            spare = token("Spare", 1200, "third-player", Token.Type.NPC);
            zone.getExposedArea().add(area(1850));
            MapTool.serverCommand().setFoW(zone.getId(), area(1850), java.util.Set.of());
            seed(alpha, 1600);
            seed(beta, 1650);
            seed(spare, 1700);
        });
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.SET_FOW_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        turn(this::identicalHistory);
        turn(() -> execute("[h: exposeFOW('Fog fixture','Alpha')]"));
        await(Message.MessageTypeCase.EXPOSE_FOW_MSG);
        turn(() -> {
            identicalHistory();
            require(history(zone, alpha).contains(25, 25) && history(zone, alpha).contains(1605, 5),
                    "append keeps earlier exploration");
            require(!history(zone, beta).contains(25, 25) && history(zone, beta).contains(1655, 5),
                    "other player's exposure unchanged");
        });

        turn(() -> execute("[h: exposePCOnlyArea()]"));
        await(Message.MessageTypeCase.CLEAR_EXPOSED_AREA_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.EXPOSE_FOW_MSG);
        await(Message.MessageTypeCase.EXPOSE_FOW_MSG);
        turn(() -> {
            identicalHistory();
            require(zone.getExposedArea().isEmpty(), "PC-only resets shared history first");
            require(!zone.getExposedAreaMetaData().containsKey(alpha.getId()), "no stray token-ID metadata");
            require(!history(zone, alpha).contains(1605, 5) && history(zone, alpha).contains(25, 25),
                    "PC reset clears and replaces the correct exposure key");
            require(history(zone, beta).contains(625, 25) && !history(zone, beta).contains(1655, 5),
                    "second PC history replaced independently");
            require(history(zone, spare).contains(1705, 5), "NPC history preserved by PC-only reset");
            zone.getExposedArea().add(area(1850));
            var restored = Zone.fromDto(ZoneDto.parseFrom(zone.toDto().toByteArray()));
            require(restored.getId().equals(zone.getId())
                    && restored.getExposedArea().equals(zone.getExposedArea())
                    && sameExposure(restored, zone), "native serialized global and individual histories");
            var copy = new Zone(zone, false);
            var copiedAlpha = copy.resolveToken("Alpha");
            var copiedBeta = copy.resolveToken("Beta");
            require(!copy.getId().equals(zone.getId())
                    && copy.getExposedArea().equals(zone.getExposedArea())
                    && !copiedAlpha.getExposedAreaGUID().equals(alpha.getExposedAreaGUID())
                    && history(copy, copiedAlpha).equals(history(zone, alpha))
                    && history(copy, copiedBeta).equals(history(zone, beta)), "native map copy remaps both histories");
            copy.clearExposedArea(false);
            require(history(zone, alpha).contains(25, 25) && zone.getExposedArea().contains(1855, 5),
                    "copy has no shared mutable history");
            execute("[h: restoreFoW()]");
        });
        await(Message.MessageTypeCase.CLEAR_EXPOSED_AREA_MSG);
        turn(() -> {
            identicalHistory();
            require(zone.getExposedArea().isEmpty() && zone.getExposedAreaMetaData().isEmpty(),
                    "restore clears both history types");
        });
        System.out.println("PASS isolated map, personal policy and dialog defaults");
        verifyMovementLockCommand();
        policyMatrix();
        verifyArchiveGuard();
    }

    private void policyMatrix() throws Exception {
        var owned = new AtomicReference<Token>();
        var unowned = new AtomicReference<Token>();
        turn(() -> {
            owned.set(token("Policy owned", 0, MapTool.getPlayer().getName(), Token.Type.PC));
            unowned.set(token("Policy unowned", 900, null, Token.Type.NPC));
            zone.getExposedArea().add(area(1900));
            MapTool.serverCommand().setFoW(zone.getId(), area(1900), java.util.Set.of());
            seed(owned.get(), 2000);
            seed(beta, 2100);
        });
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.PUT_TOKEN_MSG);
        await(Message.MessageTypeCase.SET_FOW_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);
        await(Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG);

        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setUseIndividualFOW(true);
        exchangePolicy(policy);
        turn(() -> execute("[h: exposeFOW('Fog fixture','Policy unowned')]"));
        await(Message.MessageTypeCase.EXPOSE_FOW_MSG);
        turn(() -> {
            identicalHistory();
            require(history(zone, unowned.get()).contains(925, 25), "GM explicit unowned NPC reveal");
            MapTool.getPlayer().setRole(Player.Role.PLAYER);
            try {
                rejectExposure("Policy owned");
            } finally {
                MapTool.getPlayer().setRole(Player.Role.GM);
            }
            require(!history(zone, owned.get()).contains(25, 25), "disabled Player reveal unchanged");
        });

        policy.setPlayersCanRevealVision(true);
        policy.setAutoRevealOnMovement(true);
        policy.setGmRevealsVisionForUnownedTokens(true);
        policy.setUseIndividualViews(true);
        exchangePolicy(policy);
        turn(() -> {
            MapTool.getPlayer().setRole(Player.Role.PLAYER);
            try {
                rejectExposure("Policy unowned");
                rejectExposure("Beta");
                execute("[h: exposeFOW('Fog fixture','Policy owned')]");
            } finally {
                MapTool.getPlayer().setRole(Player.Role.GM);
            }
        });
        await(Message.MessageTypeCase.EXPOSE_FOW_MSG);
        turn(() -> {
            identicalHistory();
            require(history(zone, owned.get()).contains(25, 25)
                    && history(zone, owned.get()).contains(2005, 5)
                    && history(zone, beta).equals(area(2100)),
                    "Player reveal adds to owned history and preserves other histories");
        });
        var beforeMove = new AtomicReference<ZoneDto>();
        turn(() -> {
            beforeMove.set(zone.toDto());
            executeConsoleExpression("moveToken(9,0,0,'Policy owned')");
        });
        var move = await(Message.MessageTypeCase.UPDATE_TOKEN_PROPERTY_MSG).getUpdateTokenPropertyMsg();
        require(move.getZoneGuid().equals(zone.getId().toString())
                && move.getTokenGuid().equals(owned.get().getId().toString())
                && move.getProperty().name().equals(Token.Update.setXY.name()),
                "native move addresses the fixture zone and token with setXY");
        turn(() -> {
            var server = MapTool.getServer().getCampaign().getZone(zone.getId());
            require(zone.getToken(owned.get().getId()).getX() == 450
                    && server.getToken(owned.get().getId()).getX() == 450, "native grid-coordinate move settled");
            identicalHistory();
            require(zone.toDto().getExposedAreaMetaMap().equals(beforeMove.get().getExposedAreaMetaMap())
                    && zone.toDto().getExposedArea().equals(beforeMove.get().getExposedArea()),
                    "coordinate move retains both history types with auto reveal enabled");
        });
        require(received.isEmpty(), "only expected native packets, no duplicate exposure");
        System.out.println("PASS native policy handler and client receive, GM/Player explicit exposure and direct move");
    }

    private void verifyMovementLockCommand() throws Exception {
        turn(() -> executeConsoleExpression("setMoveLock(1)"));
        await(Message.MessageTypeCase.SET_SERVER_POLICY_MSG);
        turn(() -> {
            requireCleanEdt();
            require(MapTool.getServerPolicy().isMovementLocked()
                    && MapTool.getServer().getPolicy().isMovementLocked(), "native movement lock settled");
        });
        System.out.println("PASS native setMoveLock applies on both sides");
    }

    private void exchangePolicy(ServerPolicy policy) throws Exception {
        turn(() -> MapTool.serverCommand().setServerPolicy(policy));
        var sent = await(Message.MessageTypeCase.SET_SERVER_POLICY_MSG);
        require(sent.getSetServerPolicyMsg().getPolicy().equals(policy.toDto()), "native policy message");
        turn(() -> {
            requireCleanEdt();
            require(MapTool.getServer().getPolicy().toDto().equals(policy.toDto()), "server applied policy");
        });
        // The native broadcast excludes the sender. Feed the encoded message to the existing
        // receive boundary to model the client side of a broadcast in this single-client fixture.
        NativeEvents.enqueue(MapTool.getClient(), Message.parseFrom(sent.toByteArray()));
        turn(() -> require(MapTool.getServerPolicy().toDto().equals(policy.toDto()),
                "client applied inbound native policy"));
    }

    private void requireCleanEdt() {
        var failure = edtFailure.get();
        if (failure != null) throw new AssertionError("uncaught native EDT exception", failure);
    }

    private static void executeConsoleExpression(String expression) throws Exception {
        // Invoke the production command boundary on the EDT, including its scoped token updates.
        var requestType = Class.forName(NativeAdapter.class.getName() + "$OfflineRequest");
        var constructor = requestType.getDeclaredConstructor(String.class, String.class, JsonObject.class);
        constructor.setAccessible(true);
        var execute = NativeAdapter.class.getDeclaredMethod("executeNativeLine", requestType);
        execute.setAccessible(true);
        var parameters = new JsonObject();
        parameters.addProperty("mode", "expression");
        parameters.addProperty("text", expression);
        execute.invoke(null, constructor.newInstance("fog policy", "execute_native_line", parameters));
    }

    private static void rejectExposure(String token) throws Exception {
        try {
            execute("[h: exposeFOW('Fog fixture','" + token + "')]");
        } catch (ParserException denied) {
            require(denied.getMessage().contains("exposeFOW")
                    && denied.getMessage().toLowerCase(java.util.Locale.ROOT).contains("permission"),
                    "native exposeFOW permission rejection: " + denied.getMessage());
            return;
        }
        throw new AssertionError("expected native exposure rejection for " + token);
    }

    @SuppressWarnings("removal")
    private static void verifyArchiveGuard() {
        var target = Path.of(System.getProperty("isolated.root"), "fog-policy.cmpgn");
        try {
            System.getSecurityManager().checkPermission(new FilePermission(target.toString(), "write"));
        } catch (SecurityException denied) {
            require("Protected write".equals(denied.getMessage()), "archive guard rejection");
            System.out.println("PASS disposable campaign archive permission denied before write");
            return;
        }
        throw new AssertionError("expected .cmpgn write to be protected");
    }

    private Token token(String name, int x, String owner, Token.Type type) {
        var token = new Token();
        token.setName(name);
        token.setType(type);
        token.setVisible(true);
        token.setSnapToGrid(true);
        token.setX(x);
        if (owner != null) token.addOwner(owner);
        token.setHasSight(true);
        token.setSightType("Fixture circle");
        token.setExposedAreaGUID(new GUID());
        MapTool.serverCommand().putToken(zone.getId(), token);
        return token;
    }

    private void seed(Token token, int x) {
        var meta = new ExposedAreaMetaData(area(x));
        var exposureId = token.getExposedAreaGUID();
        zone.setExposedAreaMetaData(exposureId, meta);
        MapTool.serverCommand().updateExposedAreaMeta(zone.getId(), exposureId, meta);
    }

    private void identicalHistory() {
        var server = MapTool.getServer().getCampaign().getZone(zone.getId());
        require(server != zone && server.getExposedArea().equals(zone.getExposedArea())
                && sameExposure(server, zone), "separate server and client models agree");
    }

    private static boolean sameExposure(Zone lhs, Zone rhs) {
        return lhs.toDto().getExposedAreaMetaMap().equals(rhs.toDto().getExposedAreaMetaMap());
    }

    private static Area history(Zone zone, Token token) {
        return zone.getExposedAreaMetaData().get(token.getExposedAreaGUID()).getExposedAreaHistory();
    }

    private static Area area(int x) {
        return new Area(new Rectangle(x, 0, 10, 10));
    }

    private static void execute(String line) throws Exception {
        var location = MacroLocationFactory.getInstance().createChatLocation();
        MapTool.getParser().parseLine(null, line, new MapToolMacroContext("fog session fixture", location, true));
    }

    private Message await(Message.MessageTypeCase type) throws Exception {
        var next = received.poll(10, TimeUnit.SECONDS);
        require(next != null && next.getMessageTypeCase() == type, "expected native send " + type + ", got " + next);
        return next;
    }

    private interface CheckedTurn {
        void run() throws Exception;
    }

    private static void turn(CheckedTurn action) throws Exception {
        EventQueue.invokeAndWait(() -> {
            try {
                action.run();
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
    }
}
