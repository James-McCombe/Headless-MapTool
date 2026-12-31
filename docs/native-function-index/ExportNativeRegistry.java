/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 * Inspect the pinned production JAR without evaluating an expression.
 */
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.*;
import net.rptools.maptool.client.MapToolExpressionParser;
import net.rptools.dicelib.expression.ExpressionParser;
import net.rptools.parser.Parser;
import net.rptools.parser.function.AbstractFunction;
import net.rptools.parser.function.Function;

class ExportNativeRegistry {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    public static void main(String[] args) {
        Parser defaults = new Parser();
        Parser dice = new ExpressionParser().getParser();
        Parser actual = new MapToolExpressionParser().getParser();
        List<Function> mapTool = MapToolExpressionParser.getMacroFunctions();
        var registrations = new ArrayList<Map<String, Object>>();
        // Keep declaration order within each registration. Baseline collections
        // expose an object once per active lookup key.
        emit("parser_default", defaults.getFunctions(), defaults, actual, registrations);
        emit("dicelib", dice.getFunctions().stream()
                .filter(f -> !containsImplementation(defaults, f)).toList(), dice, actual, registrations);
        emit("maptool", mapTool, null, actual, registrations);
        long resolved = registrations.stream().flatMap(r -> ((List<?>) r.get("effective")).stream())
                .map(name -> name.toString().toLowerCase(Locale.ROOT)).distinct().count();
        if (resolved != actual.getFunctions().size()) {
            throw new IllegalStateException("Incomplete effective parser registry");
        }
        System.out.println(JSON.toJson(Map.of("registrations", registrations, "lookupKeys", resolved)));
    }

    private static boolean containsImplementation(Parser parser, Function candidate) {
        return Arrays.stream(candidate.getAliases())
                .map(parser::getFunction)
                .anyMatch(f -> f != null && f.getClass() == candidate.getClass()
                        && Arrays.equals(f.getAliases(), candidate.getAliases()));
    }

    private static void emit(String mechanism, Collection<Function> functions, Parser registered, Parser actual,
                             List<Map<String, Object>> output) {
        Set<Function> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        functions.stream().filter(seen::add)
                .sorted(Comparator.comparing(f -> String.join("\u0000", f.getAliases())))
                .forEach(f -> {
                    List<String> aliases = List.of(f.getAliases());
                    var row = new LinkedHashMap<String, Object>();
                    row.put("mechanism", mechanism);
                    row.put("class", f.getClass().getName());
                    row.put("aliases", aliases);
                    row.put("effective", aliases.stream().filter(name -> {
                        Function winner = actual.getFunction(name);
                        return registered == null ? winner == f
                                : registered.getFunction(name) == f && winner != null
                                  && winner.getClass() == f.getClass()
                                  && Arrays.equals(winner.getAliases(), f.getAliases());
                    }).toList());
                    row.put("min", f instanceof AbstractFunction a ? a.getMinimumParameterCount() : null);
                    row.put("max", f instanceof AbstractFunction a ? a.getMaximumParameterCount() : null);
                    row.put("deterministic", f instanceof AbstractFunction a ? a.isDeterministic() : null);
                    output.add(row);
                });
    }
}
