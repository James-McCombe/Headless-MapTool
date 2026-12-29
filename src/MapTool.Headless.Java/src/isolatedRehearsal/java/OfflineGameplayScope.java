// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;

/** Local gameplay writes for one reviewed, disposable session. Only staged tests call this hook. */
final class OfflineGameplayScope implements AutoCloseable {
    private static volatile OfflineGameplayScope active;
    private final NativeFixtureClient client;
    private final Campaign campaign;
    private final long generation;
    private boolean failed;
    private boolean writing;

    private OfflineGameplayScope(NativeFixtureClient client) {
        this.client = client;
        this.campaign = client.getCampaign();
        this.generation = StageOne.campaignGeneration();
    }

    static OfflineGameplayScope open(NativeFixtureClient client, NativeExecution.Authorization initialization) {
        NativeExecution.requirePrerequisites(initialization);
        if (active != null || NativeExecution.state(initialization) != NativeExecution.State.READY
                || NativeExecution.executionReady(initialization) || NativeExecution.activeCallbackInitialization() != null
                || client.getClass() != NativeFixtureClient.class)
            throw new IllegalStateException("Gameplay requires a settled offline initialization");
        var scope = new OfflineGameplayScope(client);
        active = scope;
        try {
            scope.requireCurrent();
            return scope;
        } catch (RuntimeException | Error failure) {
            active = null;
            throw failure;
        }
    }

    static boolean applyIfActive(Token token, Token.Update update, String name, Object value) {
        var scope = active;
        if (scope == null) return false;
        scope.write(token, update, name, value);
        return true;
    }

    void requireCurrent() {
        IsolatedNetworkGuard.requireMode("offline");
        if (active != this || failed || !EventQueue.isDispatchThread() || !NativeContext.headless()
                || Thread.currentThread().isInterrupted() || !StageOne.passiveRuntimeReady()
                || StageOne.stopping.getCount() == 0 || NativeEvents.synchronizing()
                || MapTool.getServer() != null || MapTool.getClient() != client || client.getConnection().isAlive()
                || MapTool.getCampaign() != campaign || client.getCampaign() != campaign || campaign == null
                || generation <= 0 || StageOne.campaignGeneration() != generation
                || StageOne.failure.get() != null || !client.attempts().isEmpty())
            throw new IllegalStateException("Offline gameplay scope is stale or unavailable");
    }

    private void write(Token token, Token.Update update, String name, Object value) {
        try {
            requireCurrent();
            if (writing || token == null || name == null || name.isBlank()
                    || !(update == Token.Update.setProperty && value instanceof String
                         || update == Token.Update.setState && value instanceof Boolean))
                throw new IllegalStateException("Unsupported offline gameplay delta");
            writing = true;
            var zones = campaign.getZones().stream().filter(zone -> zone.getToken(token.getId()) != null).toList();
            if (zones.size() != 1 || zones.getFirst().getToken(token.getId()) != token)
                throw new IllegalStateException("Detached or ambiguous offline token");
            var argument = TokenPropertyValueDto.newBuilder();
            if (value instanceof String text) argument.setStringValue(text);
            else argument.setBoolValue((Boolean) value);
            token.updateProperty(zones.getFirst(), update, List.of(
                    TokenPropertyValueDto.newBuilder().setStringValue(name).build(), argument.build()));
            requireCurrent();
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        } finally {
            writing = false;
        }
    }

    @Override public void close() {
        if (active != this || !EventQueue.isDispatchThread() || writing)
            throw new IllegalStateException("Invalid offline gameplay scope close");
        active = null;
    }
}
