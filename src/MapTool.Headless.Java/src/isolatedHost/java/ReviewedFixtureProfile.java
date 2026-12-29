// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Set;

/** Reviewed classpath data for archive preflight. No campaign can supply this resource. */
record ReviewedFixtureProfile(String campaignSha256, String namespace, String version,
                              String assetKey, String librarySha256, Set<String> events,
                              Set<String> legacyEvents, boolean needsInit) {
    static ReviewedFixtureProfile load(String id) throws IOException {
        if (!id.matches("[a-z0-9][a-z0-9-]{0,63}")) throw new IOException("Invalid fixture profile ID");
        try (var input = ReviewedFixtureProfile.class.getResourceAsStream("/fixture-profiles/" + id + ".profile")) {
            if (input == null) throw new IOException("Unknown fixture profile");
            return parse(input);
        }
    }

    static ReviewedFixtureProfile parse(InputStream input) throws IOException {
        var values = new HashMap<String, String>();
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        for (String line; (line = reader.readLine()) != null;) {
            int separator = line.indexOf('=');
            if (separator < 1 || values.putIfAbsent(line.substring(0, separator),
                    line.substring(separator + 1)) != null) throw new IOException("Malformed fixture profile");
        }
        if (!values.keySet().equals(Set.of("schema", "operation", "campaignSha256", "namespace", "version",
                "assetKey", "librarySha256", "events", "legacyEvents", "needsInit"))
                || !"1".equals(values.get("schema")) || !"offline-preflight".equals(values.get("operation"))
                || !values.get("campaignSha256").matches("[0-9a-f]{64}")
                || !values.get("librarySha256").matches("[0-9a-f]{64}")
                || !values.get("assetKey").matches("[0-9a-f]{32}")
                || !values.get("namespace").matches("[a-zA-Z0-9]+(?:\\.[a-zA-Z0-9]+)+")
                || !values.get("version").matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                || !Set.of("true", "false").contains(values.get("needsInit"))) {
            throw new IOException("Malformed fixture profile");
        }
        return new ReviewedFixtureProfile(values.get("campaignSha256"), values.get("namespace"),
                values.get("version"), values.get("assetKey"), values.get("librarySha256"),
                callbacks(values.get("events")), callbacks(values.get("legacyEvents")),
                Boolean.parseBoolean(values.get("needsInit")));
    }

    private static Set<String> callbacks(String value) throws IOException {
        if (value.isEmpty()) return Set.of();
        if (!value.matches("[a-zA-Z][a-zA-Z0-9]*(?:,[a-zA-Z][a-zA-Z0-9]*)*"))
            throw new IOException("Malformed fixture callbacks");
        try {
            return Set.of(value.split(","));
        } catch (IllegalArgumentException error) {
            throw new IOException("Duplicate fixture callbacks");
        }
    }
}
