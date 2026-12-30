// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.parser.ParserException;

/** Reviewed native macro-button effects. The campaign remains the only macro store. */
final class OfflineMacroTables {
    record Rule(boolean gm, String createPhase, JsonObject definition, String updatePhase, JsonObject update) {
        Rule {
            Objects.requireNonNull(createPhase);
            Objects.requireNonNull(updatePhase);
            definition = definition.deepCopy();
            update = update.deepCopy();
        }
    }

    record Observation(String phase, boolean gm, boolean update, MacroButtonPropertiesDto button) {}

    private final OfflineLibraryActivation owner;
    private final List<Rule> rules;
    private final Consumer<Observation> observe;
    private final Map<Rule, MacroButtonProperties> created = new HashMap<>();
    private final Set<Rule> updated = new HashSet<>();

    OfflineMacroTables(OfflineLibraryActivation owner, List<Rule> rules, Consumer<Observation> observe) {
        this.owner = owner;
        this.rules = List.copyOf(rules);
        this.observe = observe;
    }

    Consumer<MacroButtonProperties> authorizeCreate(boolean gm, JsonObject definition) throws ParserException {
        String phase = owner.snapshot().phase();
        var rule = rules.stream().filter(r -> r.gm() == gm && r.createPhase().equals(phase)
                && exact(r.definition(), definition)).findFirst().orElse(null);
        if (rule == null || created.containsKey(rule))
            throw owner.denyMacroTableEffect("Unapproved or repeated offline macro creation");
        created.put(rule, null);
        return button -> {
            created.put(rule, button);
            publish(phase, gm, false, button);
        };
    }

    Runnable authorizeUpdate(boolean gm, MacroButtonProperties target, JsonObject properties) throws ParserException {
        String phase = owner.snapshot().phase();
        if (target == null) throw owner.denyMacroTableEffect("Offline macro update has no native target");

        var requested = properties.deepCopy();
        for (String key : properties.keySet()) {
            if (!key.equalsIgnoreCase("index")) continue;
            var supplied = properties.get(key);
            try {
                if (!supplied.isJsonPrimitive() || Integer.parseInt(supplied.getAsString()) != target.getIndex())
                    throw owner.denyMacroTableEffect("Offline macro update cannot reassign its index");
            } catch (NumberFormatException failure) {
                throw owner.denyMacroTableEffect("Offline macro update has an invalid index");
            }
            requested.remove(key);
        }

        var rule = rules.stream().filter(r -> r.gm() == gm && r.updatePhase().equals(phase)
                && created.get(r) == target && exact(r.update(), requested)).findFirst().orElse(null);
        if (rule == null || !updated.add(rule))
            throw owner.denyMacroTableEffect("Unapproved or repeated offline macro update");
        return () -> publish(phase, gm, true, target);
    }

    boolean allRequiredApplied() {
        return created.size() == rules.size() && !created.containsValue(null) && updated.size() == rules.size();
    }

    private static boolean exact(JsonObject expected, JsonObject actual) {
        return expected.keySet().equals(actual.keySet()) && expected.entrySet().stream()
                .allMatch(entry -> entry.getValue().toString().equals(actual.get(entry.getKey()).toString()));
    }

    private void publish(String phase, boolean gm, boolean update, MacroButtonProperties button) {
        if (observe != null) observe.accept(new Observation(phase, gm, update, button.toDto()));
    }
}
