// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.MapToolConnection;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.proto.AddOnLibraryDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player.Role;
import net.rptools.maptool.server.proto.AssetChunkDto;
import net.rptools.maptool.server.proto.AssetTransferHeaderDto;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.Message;

/** Exercises native preparation and outbound encoding with a socket-free transport. */
public final class ConnectedNamespaceSetupTests {
    private static final String NS = "ca.pz2e";
    private static final String ASSET = "5df93c52ce671e878631834e08521f2e";
    private static final String SHA = "F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86";

    public static void main(String[] args) {
        int exit = 1;
        try {
            run(Path.of(args[0]), args[1]);
            System.out.println("PASS connected namespace setup, socket-free: " + args[1]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            System.exit(exit);
        }
    }

    private static void run(Path archive, String scenario) throws Exception {
        require(List.of("setup", "replaced", "disconnected", "first-write", "image-dict").contains(scenario), "Unknown test scenario");
        boolean imageDictionary = scenario.equals("image-dict");
        boolean firstWrite = imageDictionary || scenario.equals("first-write");
        boolean validSetup = firstWrite || scenario.equals("setup");
        var messages = new ArrayList<Message>();
        var alive = new AtomicBoolean(true);
        var wire = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "isAlive" -> alive.get();
                    case "getId" -> "namespace-fixture";
                    case "sendMessage" -> {
                        for (var arg : args) if (arg instanceof byte[] bytes) messages.add(Message.parseFrom(bytes));
                        yield null;
                    }
                    case "open", "addMessageHandler", "addDisconnectHandler", "addActivityListener" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var player = new LocalPlayer("namespace-fixture", Role.GM, "fixture");
        var connection = new MapToolConnection(wire, player, null);
        connection.start();
        var client = new MapToolClient(player, wire) {
            @Override public MapToolConnection getConnection() { return connection; }
            @Override public State getState() { return alive.get() ? State.Connected : State.Closed; }
        };
        MapTool.initializeStageOne(client);
        var campaign = client.getCampaign();
        var id = campaign.getId().toString();
        var query = new JsonObject();
        query.addProperty("namespace", NS);
        query.addProperty("assetKey", ASSET);
        var entry = AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(ASSET)
                .setDetails(AddOnLibraryDto.newBuilder().setNamespace(NS).setVersion("0.16.1"));
        var advertisement = AddOnLibraryListDto.newBuilder().addLibraries(entry).build();
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setAddOnLibraryListDto(advertisement)
                .setGameDataDto(DataStoreDto.newBuilder().setDataStoreType("default")).build());
        NativeAddOns.receiveHandshake(advertisement);
        var bytes = Files.readAllBytes(archive);
        onEdt(() -> {
            StageOne.campaignReceived();
            client.getPlayer().setRole(Role.GM);
            require(NativeGameData.status().equals("ready"), "Passive data status: " + NativeGameData.status());
            require(MapTool.getClient() == client && !MapTool.isHostingServer(), "Native client context differs");
            require(client.getPlayer().isGM() && client.getConnection().isAlive(), "Synthetic GM transport unavailable");
            require(client.getCampaign() == campaign, "Campaign identity changed");
            var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
            store.createNamespace("addon:", "unrelated.fixture").join();
            store.setStringProperty("addon:", "unrelated.fixture", "sentinel", "preserve").join();
            NativeLibraryAssets.request(query, key -> require(ASSET.equals(key.toString()), "Wrong archive request"));
            NativeLibraryAssets.header(AssetTransferHeaderDto.newBuilder()
                    .setId(ASSET).setName("fixture.mtlib").setSize(bytes.length).build());
            NativeLibraryAssets.chunk(AssetChunkDto.newBuilder().setId(ASSET)
                    .setData(ByteString.copyFrom(bytes)).build());
            return null;
        });
        try {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(65);
            while (!onEdt(() -> {
                try { NativeLibraryAssets.prepared(query); return true; }
                catch (IllegalArgumentException pending) { return false; }
            })) {
                require(System.nanoTime() < deadline, "Archive preparation timed out");
                Thread.sleep(50);
            }
            var prepared = onEdt(() -> NativeLibraryAssets.prepared(query));
            var before = onEdt(campaign::toDto);
            onEdt(() -> {
                rejects(() -> NativeLibraryAssets.setupNamespace(query, "wrong campaign", SHA));
                rejects(() -> NativeLibraryAssets.setupNamespace(query, id, "wrong digest"));
                if (scenario.equals("replaced")) {
                    client.setCampaign(new Campaign());
                    StageOne.campaignReceived();
                } else if (scenario.equals("disconnected")) alive.set(false);
                if (!validSetup) rejects(() -> NativeLibraryAssets.setupNamespace(query, id, SHA));
                return null;
            });
            if (validSetup) {
                var result = onEdt(() -> NativeLibraryAssets.setupNamespace(query, id, SHA,
                        firstWrite ? new ConnectedNamespaceSetup.FirstWrite("gameSystem", "pf2e",
                                imageDictionary ? "image_dict" : null) : null))
                        .get(55, TimeUnit.SECONDS);
                if (result.failure() != null) throw new IllegalStateException("Native setup failed", result.failure());
                require(result.namespaceCommandCompleted() && result.markerCommandCompleted(), "Native setup phases incomplete");
                onEdt(() -> {
                    var registry = new LibraryManager();
                    require(registry.getLibrary(NS).orElse(null) == prepared, "Prepared object identity changed");
                    require(campaign.toDto().equals(before), "Campaign changed");
                    require(JSScriptEngine.hasAddOnContext("addon:" + NS) == firstWrite, "Unexpected script context");
                    rejects(() -> NativeLibraryAssets.setupNamespace(query, id, SHA));
                    return null;
                });
                require(messages.size() == (imageDictionary ? 4 : firstWrite ? 3 : 2) && messages.getFirst().hasUpdateDataNamespaceMsg()
                        && messages.get(1).hasUpdateDataMsg(), "Unexpected native notification sequence: "
                        + messages.stream().map(message -> message.hasUpdateDataMsg()
                                ? message.getUpdateDataMsg().getValue().getName()
                                : message.getMessageTypeCase().name()).toList());
                var ns = messages.getFirst().getUpdateDataNamespaceMsg().getData();
                var flag = messages.get(1).getUpdateDataMsg();
                require(ns.getType().equals("addon:") && ns.getNamespace().equals(NS)
                        && ns.getValuesCount() == 0, "Wrong native namespace notification");
                require(flag.getType().equals("addon:") && flag.getNamespace().equals(NS)
                        && flag.getValue().getName().equals("internal:needsInit")
                        && flag.getValue().hasBooleanValue() && flag.getValue().getBooleanValue(), "Wrong native Boolean notification");
                if (firstWrite) {
                    require(result.callbackEntered() && result.writeCompleted() && result.resolverRestored()
                            && result.linkedEvaluations() == 172, "First callback evidence differs");
                    var property = messages.get(2).getUpdateDataMsg();
                    require(property.getType().equals("addon:") && property.getNamespace().equals(NS)
                            && property.getValue().getName().equals("gameSystem")
                            && property.getValue().hasStringValue() && property.getValue().getStringValue().equals("pf2e"),
                            "Wrong native first property notification");
                }
                if (imageDictionary) {
                    var property = messages.getLast().getUpdateDataMsg();
                    var value = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                            .getProperty("addon:", NS, "image_dict").join();
                    require(property.getValue().getName().equals("image_dict") && property.getValue().hasJsonValue()
                            && value.getDataType() == net.rptools.maptool.model.gamedata.data.DataType.JSON_OBJECT
                            && value.asJsonObject().size() == 83 && value.asJsonObject().equals(
                                    com.google.gson.JsonParser.parseString(property.getValue().getJsonValue())),
                            "Native JSON object or encoded notification differs");
                }
            } else {
                require(messages.isEmpty(), "Rejected setup emitted a native notification");
                require(!new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                        .hasPropertyNamespace("addon:", NS).get(5, TimeUnit.SECONDS), "Rejected setup created state");
            }
            require("preserve".equals(new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                    .getProperty("addon:", "unrelated.fixture", "sentinel").join().asString()),
                    "Unrelated datastore property changed");
        } finally {
            onEdt(() -> {
                NativeLibraryAssets.close();
                require(!new LibraryManager().addOnLibraryExists(NS), "Owned registration survived cleanup");
                require(!JSScriptEngine.hasAddOnContext("addon:" + NS), "Owned add-on context survived cleanup");
                return null;
            });
            NativeLibraryAssets.awaitVerificationCleanup();
        }
    }
    private static void rejects(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException | IllegalStateException expected) { return; }
        throw new AssertionError("Invalid setup admitted");
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static void require(boolean condition, String details) {
        if (!condition) throw new AssertionError(details);
    }
}
