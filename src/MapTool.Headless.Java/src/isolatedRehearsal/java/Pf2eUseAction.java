// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import com.google.protobuf.StringValue;
import java.io.FilePermission;
import java.util.ArrayList;
import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.MapToolVariableResolver;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;

/** Framework assertions for the reviewed save. They do not authorize the individual writes. */
@SuppressWarnings("removal")
final class Pf2eUseAction {
    private static final String BUTTON_BODY = "[h: js.ca.pz2e.generic_use_action(currentToken())]";
    private static final TokenDto.State ON = TokenDto.State.newBuilder().setBoolValue(true).build();

    private Pf2eUseAction() {}

    static void verify(NativeFixtureClient client, NativeExecution.Authorization initialization) {
        var campaign = client.getCampaign();
        var encounter = NativeContext.zoneByName("Drann Quays");
        var characters = NativeContext.zoneByName("Player Characters");
        var token = find(encounter, "TammyTest02");
        var linked = find(characters, "Lib:TammyTest02");
        require(token.getId().toString().equals("481D2320D121409881E6EB8605A03455")
                && linked.getId().toString().equals("E290BF9C844B46DC90A18B12E0C5A200")
                && linked.getId().toString().equals(token.getProperty("myID"))
                && JsonParser.parseString(linked.getProperty("pcTokens").toString()).getAsJsonArray().size() == 1
                && JsonParser.parseString(linked.getProperty("pcTokens").toString()).getAsJsonArray().get(0)
                        .getAsString().equals(token.getId().toString())
                && client.getPlayer().isGM(), "Fixture character link or ownership differs");
        var matches = token.getMacroPropertiesMap(false).values().stream()
                .filter(button -> "Use Action".equals(button.getLabel())).toList();
        require(matches.size() == 1, "Use Action button missing or ambiguous");
        var button = matches.getFirst();
        require(button.getIndex() == 5 && button.getAutoExecute() && !button.getAllowPlayerEdits()
                && !button.getIncludeLabel() && "Token".equals(button.getSaveLocation())
                && BUTTON_BODY.equals(button.getCommand()), "Stored Use Action definition differs");

        NativeContext.switchMap(encounter);
        var initiative = encounter.getInitiativeList().toDto().toBuilder();
        String id = token.getId().toString();
        var entry = TokenInitiativeDto.newBuilder().setTokenId(id).setState(StringValue.of("20"));
        int index = -1;
        for (int i = 0; i < initiative.getTokensCount(); i++) {
            if (id.equals(initiative.getTokens(i).getTokenId())) {
                require(index < 0, "Duplicate fixture initiative");
                index = i;
            }
        }
        if (index < 0) initiative.addTokens(entry);
        else initiative.setTokens(index, initiative.getTokens(index).toBuilder().setState(StringValue.of("20")));
        encounter.setInitiativeList(InitiativeList.fromDto(initiative.build()));

        var scope = OfflineGameplayScope.open(client, initialization);
        try (scope; var io = IsolatedNetworkGuard.blockGameplayIo()) {
            var guard = System.getSecurityManager();
            expectDenied(() -> guard.checkPermission(new FilePermission("campaign/test-save.cmpgn", "write")));
            expectDenied(() -> guard.checkPermission(new FilePermission("test-export.zip", "write")));
            expectDenied(() -> guard.checkPermission(new FilePermission("../test-export.zip", "write")));
            expectDenied(() -> guard.checkConnect("127.0.0.1", 9));
            int denials = IsolatedNetworkGuard.gameplayDenials();

            NativeTokenDeltas.apply(token, Token.Update.setProperty, "actionsLeft", "3");
            for (var target : List.of(token, linked)) {
                for (int i = 1; i <= 5; i++)
                    NativeTokenDeltas.apply(target, Token.Update.setState, "ActionsLeft_" + i, i == 3);
                for (var state : List.of("Reaction", "MAP_1", "MAP_2", "MAP_3"))
                    NativeTokenDeltas.apply(target, Token.Update.setState, state, false);
            }
            require("3".equals(token.getProperty("actionsLeft"))
                    && Boolean.TRUE.equals(token.getState("ActionsLeft_3"))
                    && Boolean.TRUE.equals(linked.getState("ActionsLeft_3"))
                    && "0".equals(token.getProperty("reactionsLeft"))
                    && "0".equals(token.getProperty("attacksThisRound")), "Use Action setup failed");
            var baseline = campaign.toDto();
            var expected = expected(baseline, token, linked);
            var observations = new ArrayList<NativePresentation.Observation>();
            var loc = MacroLocationFactory.getInstance().createTokenLocation(button.getLabel(), token);
            var context = new MapToolMacroContext(button.getLabel(), loc, !button.getAllowPlayerEdits(), button.getIndex());
            try (var presentation = new NativePresentation.Scope(initialization.library(), observations, "offline Use Action")) {
                String output = MapTool.getParser().parseLine(
                        new MapToolVariableResolver(token), token, button.getCommand(), context);
                require(output.isBlank(), "Unexpected macro output");
            }
            scope.requireCurrent();
            require(observations.isEmpty() && IsolatedNetworkGuard.gameplayDenials() == denials,
                    "Unexpected presentation or external effect");
            require(expected.equals(campaign.toDto()), "Use Action campaign preservation mismatch");

            // An unrelated token can be written through the same scope. Verify the
            // exact preservation predicate detects it, then discard this model.
            var unrelated = encounter.getAllTokens().stream()
                    .filter(candidate -> candidate != token && candidate != linked).findFirst().orElseThrow();
            NativeTokenDeltas.apply(unrelated, Token.Update.setProperty, "regressionNegativeControl", "changed");
            require("changed".equals(unrelated.getProperty("regressionNegativeControl"))
                    && !expected.equals(campaign.toDto()), "Preservation negative control failed");
        } catch (Exception failure) {
            throw new IllegalStateException("Use Action verification failed", failure);
        }
        try {
            scope.requireCurrent();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new IllegalStateException("Closed gameplay scope was accepted");
    }

    private static CampaignDto expected(CampaignDto baseline, Token token, Token linked) {
        var expected = baseline.toBuilder();
        int found = 0;
        for (int map = 0; map < baseline.getZonesCount(); map++) {
            var zone = expected.getZonesBuilder(map);
            for (int index = 0; index < zone.getTokensCount(); index++) {
                var original = zone.getTokens(index);
                boolean actor = original.getId().equals(token.getId().toString());
                if (!actor && !original.getId().equals(linked.getId().toString())) continue;
                found++;
                var wanted = original.toBuilder().removeState("ActionsLeft_3").putState("ActionsLeft_2", ON);
                if (actor) {
                    var key = original.getPropertiesMap().keySet().stream()
                            .filter("actionsLeft"::equalsIgnoreCase).findFirst().orElseThrow();
                    wanted.putProperties(key, "2");
                }
                zone.setTokens(index, wanted);
            }
        }
        require(found == 2, "Missing or ambiguous expected DTO targets");
        return expected.build();
    }

    private static Token find(Zone zone, String name) {
        require(zone != null, "Fixture map missing");
        var matches = zone.getAllTokens().stream().filter(token -> name.equals(token.getName())).toList();
        require(matches.size() == 1, "Fixture token missing or ambiguous");
        return matches.getFirst();
    }

    private static void expectDenied(Runnable attempt) {
        try {
            attempt.run();
        } catch (SecurityException expected) {
            return;
        }
        throw new IllegalStateException("Gameplay external operation was allowed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
