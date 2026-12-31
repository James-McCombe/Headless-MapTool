// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.*;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.macro.MacroLocation;
import net.rptools.maptool.client.ui.htmlframe.HTMLContent;
import net.rptools.maptool.client.ui.htmlframe.HTMLOverlayPanel;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.parser.ParserException;

/** Observations of native presentation requests within an authorized callback. */
public final class NativePresentation {
    private NativePresentation() {}

    /** Repaint the active desktop map after native state changes. */
    public static void refreshCurrentMap() {
        if (!NativeContext.headless()) MapTool.getFrame().refresh();
    }

    /** Return the native overlay panel when a desktop presentation exists. */
    public static HTMLOverlayPanel desktopOverlayPanel() {
        return NativeContext.headless() ? null : MapTool.getFrame().getOverlayPanel();
    }

    record Observation(String kind, Map<String, Object> details, boolean blocksReadiness) {}

    public sealed interface Options permits FrameOptions, OverlayOptions {
        Object value();
    }

    public record FrameOptions(String title, String tabTitle, int width, int height,
                               boolean temporary, boolean scrollReset, Object value) implements Options {}

    public record OverlayOptions(int zOrder, boolean locked, String value) implements Options {}

    record Rule(String phase, String macro, String name, OverlayOptions overlay, FrameOptions frame) {
        Rule(String phase, String macro, String name) { this(phase, macro, name, null, null); }
        Rule(String phase, String macro, String name, OverlayOptions overlay) {
            this(phase, macro, name, overlay, null);
        }
    }

    record Captured(String operation, String type, boolean html5, int sequence, UUID sessionId,
                    String campaignId, String zoneId, String library, String libraryVersion, String macro,
                    String macroLocation, String tokenId, String phase, String name,
                    Options options, String html) {}

    /** Belongs to one activation; consumers receive immutable snapshots. */
    static final class Capture {
        private static final int MAX_RULES = 8;
        private static final int MAX_HTML_CHARS = 256 * 1024;
        private static final int MAX_OPTION_CHARS = 4096;

        private final UUID sessionId = UUID.randomUUID();
        private final Set<Rule> remaining;
        private final List<Captured> records = new ArrayList<>();

        Capture(Set<Rule> rules) {
            if (rules.isEmpty() || rules.size() > MAX_RULES
                    || rules.stream().anyMatch(rule -> rule.name().length() > MAX_OPTION_CHARS))
                throw new IllegalArgumentException("Invalid offline presentation rules");
            remaining = new HashSet<>(rules);
        }

        synchronized void show(String campaignId, String zoneId, OfflineLibraryPreparation.Identity library,
                               String phase, String name, Options options, HTMLContent content,
                               MapToolMacroContext macro, Token token) throws ParserException {
            var overlay = options instanceof OverlayOptions value ? value : null;
            var source = macro.getSource();
            var legacy = new Rule(phase, macro.getName(), name, overlay);
            var exact = options instanceof FrameOptions frame
                    ? new Rule(phase, macro.getName(), name, null, frame) : legacy;
            var rule = remaining.contains(exact) ? exact : legacy;
            if (source.getSource() != MacroLocation.MacroSource.library
                    || !library.namespace().equalsIgnoreCase(source.getLocation())
                    || !remaining.contains(rule))
                throw new ParserException("Unapproved or repeated offline presentation");
            String html = content.getHtmlString();
            if (html == null || html.length() > MAX_HTML_CHARS
                    || Objects.toString(options.value(), "").length() > MAX_OPTION_CHARS
                    || (options instanceof FrameOptions frame
                        && (frame.title().length() > MAX_OPTION_CHARS || frame.tabTitle().length() > MAX_OPTION_CHARS)))
                throw new ParserException("Offline presentation exceeds capture bounds");
            remaining.remove(rule);
            records.add(new Captured("show", overlay == null ? "frame" : "overlay", true,
                    records.size() + 1, sessionId, campaignId, zoneId, library.namespace(), library.version(), macro.getName(),
                    source.getCallableLocation(), token == null ? null : token.getId().toString(),
                    phase, name, options, html));
        }

        synchronized boolean allRequiredShown() { return remaining.isEmpty(); }

        synchronized List<Captured> snapshot() { return List.copyOf(records); }

        synchronized void clear() {
            records.clear();
            remaining.clear();
        }
    }

    private static final ThreadLocal<Scope> active = new ThreadLocal<>();

    public static final class Scope implements AutoCloseable {
        private final AddOnLibrary library;
        private final List<Observation> observations;
        private final String phase;

        Scope(AddOnLibrary library, List<Observation> observations, String phase) {
            if (active.get() != null) throw new IllegalStateException("Nested presentation scope");
            this.library = library;
            this.observations = observations;
            this.phase = phase;
            active.set(this);
        }

        @Override public void close() { active.remove(); }
    }

    private static void record(String kind, Map<String, Object> details, boolean blocksReadiness) {
        var scope = active.get();
        if (scope != null) {
            var context = new LinkedHashMap<>(details);
            context.put("phase", scope.phase);
            context.put("sequence", scope.observations.size() + 1);
            context.put("generation", StageOne.campaignGeneration());
            context.put("selection", NativeAdapter.selection.state());
            scope.observations.add(new Observation(kind, Map.copyOf(context), blocksReadiness));
        } else NativeAdapter.event("presentation", new Observation(kind, Map.copyOf(details), blocksReadiness));
    }

    public static void message(String title, int type, List<String> messages) {
        record("message", Map.of("title", title, "type", type, "messages", messages),
                type == javax.swing.JOptionPane.ERROR_MESSAGE);
    }

    public static void chat(TextMessage message) {
        record("chat", Map.of("channel", message.getChannel(),
                "source", Objects.toString(message.getSource(), ""),
                "target", Objects.toString(message.getTarget(), ""),
                "message", Objects.toString(message.getMessage(), "")), false);
    }

    public static ParserException unsupported(String operation, List<?> arguments) {
        record("unsupported", Map.of("operation", operation, "arguments", List.copyOf(arguments)), true);
        return new ParserException("Unsupported headless interaction: " + operation);
    }

    public static void html(String name, String kind, boolean html5, String properties,
                            String title, boolean input, HTMLContent content, Options options,
                            MapToolMacroContext macro, Token token) throws ParserException {
        var activation = OfflineLibraryActivation.callbackSession();
        if (activation != null) {
            activation.capturePresentation(name, kind, html5, input, content, options, macro, token);
            return;
        }
        var scope = active.get();
        if (scope == null) throw unsupported("HTML presentation outside controlled callback", List.of(name));
        var details = new LinkedHashMap<String, Object>();
        details.put("name", name);
        details.put("kind", kind);
        details.put("html5", html5);
        details.put("properties", properties == null ? "" : properties);
        details.put("title", title);
        details.put("input", input);
        if (options != null) details.put("options", options);
        if (macro != null) {
            details.put("macro", macro.getName());
            details.put("macroLocation", macro.getSource().getCallableLocation());
        }
        if (token != null) details.put("tokenId", token.getId().toString());
        String html = content.getHtmlString();
        if (content.isUrl()) {
            var url = content.getUrl();
            details.put("url", url.toExternalForm());
            String baseUri = url.toExternalForm().replaceFirst("\\?.*", "");
            details.put("baseUri", baseUri.substring(0, baseUri.lastIndexOf('/') + 1));
            try {
                // Resolve only the authorized, prepared add-on's own resources.
                if (!"lib".equalsIgnoreCase(url.getProtocol())
                        || !scope.library.getNamespace().join().equalsIgnoreCase(url.getHost()))
                    throw unsupported("HTML resource outside authorized library", List.of(url.toExternalForm()));
                html = scope.library.readAsString(url).join();
            } catch (java.io.IOException | java.util.concurrent.CompletionException error) {
                throw new ParserException(error);
            }
        }
        if (html == null) throw unsupported("Non-text HTML content", List.of(name));
        details.put("html", html);
        var document = org.jsoup.Jsoup.parse(html);
        // A captured static request is complete as presentation evidence only.
        // Forms, links and scripts can require later native callbacks or a browser.
        boolean pending = input || !document.select("form, script, a[href], meta[http-equiv]").isEmpty()
                || document.getAllElements().stream().anyMatch(element -> element.attributes().asList().stream()
                        .anyMatch(attribute -> attribute.getKey().toLowerCase(Locale.ROOT).startsWith("on")));
        details.put("pendingInteraction", pending);
        record("html", details, pending);
    }
}
