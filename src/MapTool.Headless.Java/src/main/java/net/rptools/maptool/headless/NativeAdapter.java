// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.util.concurrent.Uninterruptibles;
import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.*;
import net.rptools.maptool.client.functions.exceptions.AbortFunctionException;
import net.rptools.maptool.client.functions.exceptions.ReturnFunctionException;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.parser.ParserException;

/** One native session with a line-delimited JSON control channel. */
public final class NativeAdapter {
    private static final Gson gson = new Gson();
    private static final Gson observerGson = new GsonBuilder().serializeNulls().create();
    private static PrintWriter protocol;
    private static volatile boolean ready;
    private static boolean executingNativeLine;
    private static NativeMutationIpc mutation;
    private static NativeRemoteSession remoteSession;
    private static volatile Map<String, Object> applicationStatus;
    static final NativeSelection selection = new NativeSelection();
    private static final BlockingQueue<String> requests = new LinkedBlockingQueue<>();

    public static void main(String[] args) {
        initializeProtocol();
        int exit = 1;
        try {
            var env = System.getenv();
            boolean application = args.length >= 2 && "--mode".equals(args[0]) && "application".equals(args[1]);
            boolean offline = !application && Configuration.offlineRequested(args, env);
            if (!offline && (env.containsKey(OfflineReviewedMacro.APPROVAL_ENV)
                    || env.containsKey(OfflineReviewedMacro.INVENTORY_APPROVAL_ENV)))
                throw new IllegalArgumentException("Offline macro approval requires offline mode");
            if (application) {
                Configuration.requireNoConnectionSettings(env);
                requireIsolatedLauncher();
                String profile = null;
                Path archive = null;
                if (args.length >= 4 && "--startup".equals(args[2])) {
                    profile = args[3];
                    int consumed = 2;
                    if ("campaign-archive".equals(profile) || "reviewed-campaign-archive".equals(profile)) {
                        if ("reviewed-campaign-archive".equals(profile)
                                && !"offline".equals(System.getProperty("isolated.mode")))
                            throw new IllegalArgumentException("Reviewed campaign startup requires explicit offline isolation");
                        if (args.length < 6 || !"--campaign".equals(args[4]))
                            throw new IllegalArgumentException("Campaign archive startup requires --campaign");
                        archive = Path.of(args[5]);
                        consumed = 4;
                    } else if (!"blank-campaign".equals(profile)) {
                        throw new IllegalArgumentException("Unknown application startup profile");
                    }
                    var applicationArgs = Arrays.copyOfRange(args, consumed, args.length);
                    System.arraycopy(args, 0, applicationArgs, 0, 2);
                    args = applicationArgs;
                }
                exit = runApplication(OfflineLibraryIpc.authorizeApplication(args, env), profile, archive);
            } else if (offline) {
                requireIsolatedLauncher();
                exit = runOffline(OfflineLibraryIpc.authorize(args, env));
            } else {
                exit = run(Configuration.load(args, env));
            }
        } catch (Exception | LinkageError error) {
            event("runtime_error", Map.of("reason", error.getClass().getSimpleName()));
        }
        System.exit(exit);
    }

    private static void initializeProtocol() {
        protocol = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        System.setOut(System.err);
    }

    // Isolated integration tests supply a restricted transport. The adapter lifecycle,
    // control stream, approval checks and production opt-in requirements are identical.
    static int launch(Configuration config, LocalPlayer player, Connection connection) throws Exception {
        initializeProtocol();
        return run(config, player, connection);
    }

    // Only a compiled isolated launcher can supply both the restricted client and its fixture.
    // There is deliberately no Configuration, environment or request switch for this profile.
    static int launch(Configuration config, Connection connection, NativeMutationIpc.Fixture fixture) throws Exception {
        if (config.mutationScope() != null || !"127.0.0.1".equals(config.host())
                || !Boolean.getBoolean("maptool.mcpObserver") || !(fixture instanceof MapToolClient client)
                || !config.username().equals(client.getPlayer().getName()))
            throw new IllegalArgumentException("Invalid isolated fixture");
        requireIsolatedLauncher();
        initializeProtocol();
        return runClient(config, connection, client, fixture);
    }

    private static synchronized void send(Object message) {
        protocol.println(gson.toJson(message));
    }

    private static synchronized void sendObserverStatus(Object message) {
        protocol.println(observerGson.toJson(message));
    }

    static void event(String name, Object data) {
        if (protocol != null) send(Map.of("event", name, "data", data, "version", 1));
    }

    static void heartbeat() {
        if (ready) event("heartbeat", Map.of("queued", true));
    }

    static void observeRemoteSession(MapToolClient client, net.rptools.maptool.server.proto.Message message) {
        if (remoteSession != null) remoteSession.observe(message);
    }

    static void remoteLibrariesAdvertised(List<NativeAddOns.Reference> references) {
        if (remoteSession != null) remoteSession.librariesAdvertised(references);
    }

    static void applicationSessionFailed(String code) {
        var status = applicationStatus;
        if (status == null) return;
        Runnable transition = () -> {
            if (applicationStatus != status) return;
            if (remoteSession != null) remoteSession.sessionFailed();
            if (!"ApplicationReady".equals(status.get("state"))) return;
            markApplicationUnavailable(status, code);
            event("connection_lost".equals(code) ? "connection_lost" : "runtime_error", Map.of("code", code));
        };
        if (EventQueue.isDispatchThread()) transition.run();
        else EventQueue.invokeLater(transition);
    }

    private static void markApplicationUnavailable(Map<String, Object> status, String code) {
        status.put("state", "ApplicationUnavailable");
        status.put("failureCode", code);
        status.put("connected", false);
        status.put("executionReady", false);
        status.put("connectionState", "connection_lost".equals(code) ? "Lost" : "Failed");
        status.remove("campaignState");
        status.remove("mapLoadState");
        status.remove("personalSessionState");
    }

    private static boolean applicationUsable(Map<String, Object> status) {
        return "ApplicationReady".equals(status.get("state")) && StageOne.failure.get() == null;
    }

    private static Map<String, Object> unavailableApplication(String id) {
        return Map.of("id", id, "success", false, "error",
                Map.of("code", "state_unavailable", "state", "ApplicationUnavailable"));
    }

    private static boolean chatAvailable(MapToolClient client) {
        return ready && StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null
                && client.getConnection().isAlive() && client.getState() == MapToolClient.State.Connected
                && client.getPlayer().isGM();
    }

    static boolean pathPreviewAvailable(MapToolClient client) {
        return ready && StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null
                && StageOne.campaignGeneration() > 0 && client.getCampaign() != null
                && client.getConnection().isAlive() && client.getState() == MapToolClient.State.Connected
                && client.getPlayer().isGM() && client.getPlayerList().stream().anyMatch(player ->
                        player.getName().equals(client.getPlayer().getName()) && player.isGM());
    }

    public static void chat(MapToolClient client, net.rptools.maptool.server.proto.TextMessageDto message) {
        if (chatAvailable(client))
            NativeChat.append(client.getCampaign(), client.getPlayer().getName(), message);
        else
            NativeChat.clear();
        if (ready && !Boolean.getBoolean("maptool.mcpObserver")) event("chat", Map.of("source", message.getSource(),
                "channel", message.getChannel(), "message", message.getMessage(),
                "target", message.hasTarget() ? message.getTarget().getValue() : ""));
    }

    public static void campaignUpdated(MapToolClient client) {
        if (ready) event("campaign_changed", campaign(client));
    }

    private static void readInput() {
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) requests.put(line);
        } catch (IOException | InterruptedException ignored) {
            // Losing the parent ends this session.
        } finally {
            StageOne.stopping.countDown();
            StageOne.campaignReady.countDown();
        }
    }

    private record OfflineLine(String value) {}

    private record OfflineRequest(String id, String operation, JsonObject parameters) {}

    private static int runApplication(OfflineLibraryIpc.Authorization authorization, String profile, Path archive)
            throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = NativeApplication.initialize();
             var input = profile != null ? null : new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            int windows = Window.getWindows().length;
            if (windows != 0 || MapTool.getFrame() != null || MapTool.getClient() != null || MapTool.getServer() != null)
                throw new IllegalStateException("Application mode requires a windowless runtime without a session");
            Map<String, Object> status = Map.of("mode", "application", "state", "ApplicationReady", "connected", false,
                    "executionReady", false, "windows", windows, "mapToolVersion", MapTool.getVersion());
            var personal = profile != null ? new BlankPersonalSession() : null;
            try (var libraries = new CampaignLibraryIpc(data, authorization)) {
                if (profile != null) {
                    var lines = new LinkedBlockingQueue<OfflineLine>(64);
                    Thread.ofPlatform().daemon().name("application-input").start(() -> readOffline(lines));
                    var installed = startPersonalCampaign(data, libraries, status, lines, personal, profile, archive);
                    if (installed == null) {
                        event("application_startup", startupStatus(status, profile, "Cancelled"));
                    } else {
                        serveApplication(() -> lines.take().value(), data, libraries,
                                new ConcurrentHashMap<>(installed), personal);
                    }
                } else {
                    serveApplication(input::readLine, data, libraries, new ConcurrentHashMap<>(status), null);
                }
                return 0;
            } finally {
                // The library drain can still need the campaign and local player. Release them last.
                EventQueue.invokeAndWait(() -> {
                    try {
                        if (personal != null) personal.close();
                        if (remoteSession != null) {
                            remoteSession.close();
                            MapTool.closeHeadlessRemoteClient();
                            remoteSession = null;
                        }
                        NativeRemoteAssets.close();
                    } finally {
                        if (MapTool.getCampaign() != null) MapTool.setCampaign(null, null);
                    }
                });
            }
        }
    }

    private static Map<String, Object> startBlankCampaign(Path data, CampaignLibraryIpc libraries,
            Map<String, Object> status, BlockingQueue<OfflineLine> lines, BlankPersonalSession personal) throws Exception {
        return startPersonalCampaign(data, libraries, status, lines, personal, "blank-campaign", null);
    }

    private static Map<String, Object> startPersonalCampaign(Path data, CampaignLibraryIpc libraries,
            Map<String, Object> status, BlockingQueue<OfflineLine> lines, BlankPersonalSession personal,
            String profile, Path archive) throws Exception {
        event("application_startup", startupStatus(status, profile, "Pending"));
        var creating = startupStatus(status, profile, "Creating");
        event("application_startup", creating);

        // The owner can still read status or shut down while native preparation or the EDT is busy.
        var stopping = new AtomicBoolean();
        var completed = new OfflineLine(null); // Identity distinguishes this wakeup from control EOF.
        var startup = new FutureTask<Map<String, Object>>(() -> {
            var next = OfflineBootstrap.createCampaign(data);
            var activation = blankStartupTurn(stopping, () -> {
                libraries.invalidate();
                var installed = BlankCampaignActivation.install(next);
                if (!stopping.get()) personal.start(next, installed.zone());
                return installed;
            });
            if (activation == null || stopping.get()) return null;

            personal.awaitRoster();
            blankStartupTurn(stopping, () -> {
                activation.activate();
                return null;
            });
            personal.awaitZone(false);
            if (stopping.get()) return null;
            activation.awaitImages(stopping::get);
            blankStartupTurn(stopping, () -> {
                activation.finish();
                return null;
            });
            personal.awaitZone(true);
            var initialized = blankStartupTurn(stopping, () -> {
                personal.verifyLoaded(activation.zone());
                return campaign(next);
            });
            if (archive == null || stopping.get()) return initialized;
            event("application_startup", startupStatus(status, profile, "Activating"));
            return "reviewed-campaign-archive".equals(profile)
                    ? CampaignArchiveStartup.activateReviewed(archive, personal, libraries, next.getId(), stopping)
                    : CampaignArchiveStartup.loadNative(archive, personal, libraries, next.getId(), stopping, true);
        }) {
            @Override
            protected void done() {
                if (!stopping.get()) Uninterruptibles.putUninterruptibly(lines, completed);
            }
        };
        Thread.ofPlatform().daemon().name("application-bootstrap").start(startup);
        try {
            while (true) {
                var line = lines.take();
                if (line == completed) {
                    var summary = startup.get();
                    if (archive == null) event("campaign_initialized", summary);
                    var installed = startupStatus(status, profile, "Installed");
                    installed.put("mapLoadState", "Loaded");
                    installed.put("personalSessionState", "Established");
                    return installed;
                }

                var request = line.value() == null ? null : parseOffline(line.value());
                if (line.value() == null || (request != null && request.operation().equals("shutdown"))) {
                    stopping.set(true);
                    if (request != null) acknowledgeApplicationShutdown(request.id());
                    event("application_startup", startupStatus(status, profile, "Stopping"));
                    return null;
                }
                if (request == null) continue;
                if (request.operation().equals("get_status")) {
                    send(Map.of("id", request.id(), "success", true, "result", creating));
                } else {
                    send(Map.of("id", request.id(), "success", false, "error",
                            Map.of("code", "state_unavailable", "message", "Startup campaign is not installed")));
                }
            }
        } catch (ExecutionException failure) {
            var failed = startupStatus(status, profile, "Failed");
            var cause = failure.getCause();
            String failureCode = "campaign_preparation_failed";
            if (cause instanceof CampaignArchiveStartup.Failure archiveFailure) {
                failureCode = archiveFailure.code;
            } else if (cause instanceof ExecutionException && cause.getCause() instanceof BlankPersonalSession.StartupFailure sessionFailure) {
                failureCode = sessionFailure.code;
            } else if (cause instanceof BlankPersonalSession.StartupFailure sessionFailure) {
                failureCode = sessionFailure.code;
            } else if (cause instanceof BlankCampaignActivation.LoadFailure
                    || (cause instanceof ExecutionException && cause.getCause() instanceof BlankCampaignActivation.LoadFailure)) {
                failureCode = "map_load_failed";
            } else if (cause instanceof ExecutionException) {
                failureCode = "campaign_installation_failed";
            }
            failed.put("failureCode", failureCode);
            event("application_startup", failed);
            throw failure;
        } catch (InterruptedException failure) {
            var failed = startupStatus(status, profile, "Failed");
            failed.put("failureCode", "startup_interrupted");
            event("application_startup", failed);
            throw failure;
        } finally {
            // A posted EDT turn cannot be cancelled by interrupting its waiter.
            stopping.set(true);
            personal.stopWaiting();
            awaitBlankCampaignSettlement(startup);
        }
    }

    static <T> T blankStartupTurn(AtomicBoolean stopping, Callable<T> action) throws ExecutionException {
        var turn = new FutureTask<>(() -> stopping.get() ? null : action.call());
        EventQueue.invokeLater(turn);
        return Uninterruptibles.getUninterruptibly(turn);
    }

    private static void awaitBlankCampaignSettlement(FutureTask<?> startup) {
        try {
            Uninterruptibles.getUninterruptibly(startup);
        } catch (ExecutionException failure) {
            // The completion path reports failure. This wait only protects resource ownership.
            var cause = failure.getCause();
            if (cause instanceof ExecutionException installation) cause = installation.getCause();
            if (cause instanceof BlankPersonalSession.StartupFailure sessionFailure) {
                System.err.println("Native personal session startup failed: " + sessionFailure.code);
                cause = sessionFailure.getCause();
            }
            if (cause instanceof CampaignArchiveStartup.Failure archiveFailure) {
                System.err.println("Native archive startup failed: " + archiveFailure.code);
                cause = archiveFailure.getCause();
            }
            if (cause != null)
                System.err.println("Native personal campaign startup failed: " + cause.getClass().getSimpleName());
        }
    }

    private static Map<String, Object> startupStatus(Map<String, Object> services, String profile, String campaignState) {
        var status = new LinkedHashMap<>(services);
        status.put("state", switch (campaignState) {
            case "Installed" -> "ApplicationReady";
            case "Failed", "Cancelled" -> "ApplicationFailed";
            default -> "ApplicationStarting";
        });
        status.put("startupProfile", profile);
        status.put("campaignState", campaignState);
        return status;
    }

    private static void serveApplication(Callable<String> readLine, Path data, CampaignLibraryIpc libraries,
            Map<String, Object> status, BlankPersonalSession personal) throws Exception {
        applicationStatus = status;
        try {
            EventQueue.invokeAndWait(() -> {
                if (!applicationUsable(status)) throw new IllegalStateException("Native application failed before readiness");
                event("ready", status);
            });
            for (String line; (line = readLine.call()) != null;) {
                var request = parseOffline(line);
                if (request == null) continue;
                if ("shutdown".equals(request.operation())) {
                    acknowledgeApplicationShutdown(request.id());
                    break;
                }
                if ("get_status".equals(request.operation())) {
                    EventQueue.invokeAndWait(() -> {
                        var failure = StageOne.sessionFailureCode.get();
                        if (failure != null) applicationSessionFailed(failure);
                        send(Map.of("id", request.id(), "success", true, "result", status));
                    });
                } else if (!applicationUsable(status)) {
                    send(unavailableApplication(request.id()));
                } else {
                    respondApplication(request, data, libraries, status, personal);
                }
            }
        } finally {
            applicationStatus = null;
        }
    }

    private static void acknowledgeApplicationShutdown(String id) {
        send(Map.of("id", id, "success", true, "result", Map.of("accepted", true)));
    }

    private static void respondApplication(OfflineRequest request, java.nio.file.Path data,
                                           CampaignLibraryIpc libraries, Map<String, Object> status,
                                           BlankPersonalSession personal) throws Exception {
        String id = request.id();
        if ("file_connect_to_server".equals(request.operation())) {
            respondFileConnect(request, libraries, status, personal);
            return;
        }
        if ("file_open_preflight".equals(request.operation())) {
            if (!request.parameters().isEmpty()) {
                send(offlineInvalidRequest(id));
                return;
            }
            EventQueue.invokeAndWait(() -> {
                var current = MapTool.getCampaign();
                if (personal == null || !"Established".equals(status.get("personalSessionState"))
                        || MapTool.getPlayer() == null || !MapTool.getPlayer().isGM() || current == null) {
                    send(Map.of("id", id, "success", false, "error", Map.of("code", "state_unavailable")));
                } else {
                    send(Map.of("id", id, "success", true, "result", Map.of(
                            "campaignId", current.getId().toString(), "name", current.getName(),
                            "dirty", MapTool.isCampaignDirty())));
                }
            });
            return;
        }
        if ("file_open".equals(request.operation())) {
            respondFileOpen(request, libraries, status, personal);
            return;
        }
        if ("file_new".equals(request.operation())) {
            respondFileNew(request, data, libraries, status, personal);
            return;
        }
        if ("create_campaign".equals(request.operation())) {
            var parameters = request.parameters();
            var expected = parameters.get("expectedCampaignId");
            if (parameters.size() > (expected == null ? 0 : 1)
                    || (expected != null && (!expected.isJsonPrimitive()
                    || !expected.getAsJsonPrimitive().isString()))) {
                send(offlineInvalidRequest(id));
                return;
            }
            var current = MapTool.getCampaign();
            if (current == null ? expected != null
                    : expected == null || !current.getId().toString().equals(expected.getAsString())) {
                send(Map.of("id", id, "success", false, "error", Map.of(
                        "code", "state_unavailable", "message", "Active campaign identity does not match")));
                return;
            }
            // Resource preparation can block on the image loader. Publish only the complete model on the EDT.
            final Campaign next;
            try {
                next = OfflineBootstrap.createCampaign(data);
            } catch (IOException | IllegalArgumentException failure) {
                send(Map.of("id", id, "success", false, "error", Map.of(
                        "code", "campaign_preparation_failed", "message", "Default campaign preparation failed")));
                return;
            }
            EventQueue.invokeAndWait(() -> {
                boolean replacing = MapTool.getCampaign() != null;
                if (libraries.registrationBusy()) {
                    send(Map.of("id", id, "success", false, "error", Map.of(
                            "code", "registration_in_progress", "message", "Native registration has not settled")));
                    return;
                }
                libraries.invalidate();
                if (personal != null && MapTool.isPersonalServer()) {
                    personal.close();
                    status.put("personalSessionState", "Ended");
                    status.remove("mapLoadState");
                }
                MapTool.setCampaign(next, null);
                var result = campaign(next);
                event(replacing ? "campaign_changed" : "campaign_initialized", result);
                send(Map.of("id", id, "success", true, "result", result));
            });
            return;
        }
        boolean nativeLine = "execute_native_line".equals(request.operation());
        var lineReply = new java.util.concurrent.atomic.AtomicReference<Map<?, ?>>();
        EventQueue.invokeAndWait(() -> {
            if (!applicationUsable(status)) {
                send(unavailableApplication(id));
                return;
            }
            var campaign = MapTool.getCampaign();
            Object result = null;
            try {
                if (CampaignLibraryIpc.handles(request.operation())) {
                    libraries.respond(id, request.operation(), request.parameters(), NativeAdapter::send);
                    return;
                }
                if (campaign != null) {
                    result = switch (request.operation()) {
                        case "get_campaign_info" -> campaign(campaign);
                        case "list_maps" -> listMaps(campaign);
                        case "list_tokens" -> listTokens(campaign, request.parameters());
                        case "get_current_map" -> selection.state();
                        case "get_tokens_function", "execute_native_line" -> {
                            if (libraries.registrationBusy()) yield null;
                            if (MapTool.getClient() == null || !MapTool.getClient().getConnection().isAlive())
                                yield null;
                            yield executeNativeLine(request);
                        }
                        case "list_macros", "inspect_macro", "list_functions", "inspect_function" -> {
                            if (libraries.registrationBusy()) yield null;
                            yield NativeMacroDiscovery.execute(request.operation(), campaign, selection.state(), request.parameters());
                        }
                        default -> null;
                    };
                }
            } catch (ParserException failure) {
                var error = Map.of("id", id, "success", false, "error", Map.of(
                        "code", "native_function_failed", "message",
                        Objects.toString(failure.getMessage(), failure.getClass().getSimpleName())));
                if (nativeLine) lineReply.set(error);
                else send(error);
                return;
            } catch (RuntimeException invalid) {
                var error = offlineInvalidRequest(id);
                if (nativeLine) lineReply.set(error);
                else send(error);
                return;
            }
            if (result == null) {
                send(Map.of("id", id, "success", false, "error", Map.of(
                        "code", "unsupported_operation", "message", "Operation unavailable in current application state")));
            } else {
                var response = Map.of("id", id, "success", true, "result", result);
                if (nativeLine) lineReply.set(response);
                else if ("list_tokens".equals(request.operation())) sendObserverStatus(response);
                else send(response);
            }
        });
        if (nativeLine && lineReply.get() != null) {
            // Keep the existing owner command outstanding, without blocking native EDT dispatch.
            var activation = selection.takeRegistrationLoad();
            if (activation != null) {
                try {
                    activation.get();
                } catch (ExecutionException failure) {
                    if (Boolean.TRUE.equals(lineReply.get().get("success"))) {
                        lineReply.set(Map.of("id", id, "success", false, "error", Map.of(
                                "code", "native_function_failed",
                                "message", "Native zone was registered locally but activation did not complete")));
                    }
                }
            }
            send(!applicationUsable(status)
                    ? Map.of("id", id, "success", false, "error", Map.of("code", "native_execution_uncertain"))
                    : lineReply.get());
        }
    }

    private static void respondFileNew(OfflineRequest request, Path data, CampaignLibraryIpc libraries,
                                       Map<String, Object> status, BlankPersonalSession personal) throws Exception {
        String id = request.id();
        var parameters = request.parameters();
        var expected = parameters.get("expectedCampaignId");
        if (parameters.size() != 1 || expected == null || !expected.isJsonPrimitive()
                || !expected.getAsJsonPrimitive().isString()) {
            send(offlineInvalidRequest(id));
            return;
        }
        var current = MapTool.getCampaign();
        if (personal == null || !"Established".equals(status.get("personalSessionState"))
                || MapTool.getPlayer() == null || !MapTool.getPlayer().isGM()
                || current == null || !current.getId().toString().equals(expected.getAsString())) {
            send(Map.of("id", id, "success", false, "error", Map.of(
                    "code", "state_unavailable", "message", "File New requires the current personal GM campaign")));
            return;
        }
        final Campaign next;
        try {
            // Keep native image and resource preparation off the EDT, as in blank startup.
            next = OfflineBootstrap.createCampaign(data);
        } catch (Exception failure) {
            send(Map.of("id", id, "success", false, "error", Map.of(
                    "code", "campaign_preparation_failed", "message", "Native basic campaign preparation failed")));
            return;
        }
        var turn = new FutureTask<>(() -> {
            if (!applicationUsable(status)) throw new IllegalStateException("Native application unavailable");
            var transition = personal.replaceCampaign(libraries, current.getId(), next, null);
            // Once locally installed, never leave the previous archive path attached,
            // including when a later server or player settlement fails.
            if (MapTool.getCampaign() == next) AppState.setCampaignFile(null);
            return transition;
        });
        EventQueue.invokeLater(turn);
        final CompletableFuture<Void> replacement;
        try {
            replacement = Uninterruptibles.getUninterruptibly(turn);
        } catch (ExecutionException failure) {
            send(Map.of("id", id, "success", false, "error", Map.of(
                    "code", "state_unavailable", "message", "Personal campaign replacement was not admitted")));
            return;
        }
        try {
            Uninterruptibles.getUninterruptibly(replacement);
            send(Map.of("id", id, "success", true, "result", campaign(MapTool.getClient())));
        } catch (ExecutionException failure) {
            send(Map.of("id", id, "success", false, "error", Map.of(
                    "code", "campaign_replacement_uncertain", "message", "Native campaign replacement did not settle")));
        }
    }

    private static void respondFileConnect(OfflineRequest request, CampaignLibraryIpc libraries,
                                           Map<String, Object> status, BlankPersonalSession personal) throws Exception {
        String id = request.id();
        var parameters = request.parameters();
        if (parameters.size() != 6 || !parameters.has("expectedCampaignId")
                || !parameters.has("expectedDirty") || !parameters.has("username")
                || !parameters.has("password") || !parameters.has("host") || !parameters.has("port")) {
            send(offlineInvalidRequest(id));
            return;
        }
        final String expected, username, password, host;
        final boolean dirty;
        final int port;
        try {
            expected = requireString(parameters, "expectedCampaignId");
            username = requireString(parameters, "username");
            password = requireString(parameters, "password");
            host = requireString(parameters, "host");
            var dirtyValue = parameters.get("expectedDirty").getAsJsonPrimitive();
            var portValue = parameters.get("port").getAsJsonPrimitive();
            if (!dirtyValue.isBoolean() || !portValue.isNumber()
                    || username.isBlank() || password.isEmpty() || host.isBlank())
                throw new IllegalArgumentException();
            dirty = dirtyValue.getAsBoolean();
            port = portValue.getAsInt();
            if (port < 1 || port > 65535) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            send(offlineInvalidRequest(id));
            return;
        }
        var current = MapTool.getCampaign();
        var preflight = new FutureTask<>(() -> !libraries.registrationBusy());
        EventQueue.invokeAndWait(preflight);
        if (personal == null || !"Established".equals(status.get("personalSessionState"))
                || remoteSession != null || MapTool.getServer() == null || !MapTool.isPersonalServer()
                || MapTool.getPlayer() == null || !MapTool.getPlayer().isGM()
                || current == null || !current.getId().toString().equals(expected)
                || MapTool.isCampaignDirty() != dirty || !preflight.get()) {
            send(Map.of("id", id, "success", false, "error", Map.of("code", "state_unavailable")));
            return;
        }
        status.put("state", "ApplicationConnecting");
        status.put("connectionState", "Connecting");
        status.put("connected", false);
        status.put("executionReady", false);
        event("connection_started", Map.of("state", "Connecting"));
        NativeRemoteSession remote = null;
        try {
            EventQueue.invokeAndWait(() -> {
                if (StageOne.failure.get() != null) throw new IllegalStateException("Native session unavailable");
                personal.close();
                status.remove("personalSessionState");
                status.remove("mapLoadState");
                libraries.invalidate();
                new net.rptools.maptool.model.campaign.CampaignManager().clearCampaignData();
                MapTool.setCampaign(new Campaign(), null);
            });
            var player = new LocalPlayer(username, password);
            var connection = ConnectionFactory.getInstance().createConnection(player.getName(),
                    new RemoteServerConfig.Socket(host, port));
            var client = new MapToolClient(player, connection);
            var session = new NativeRemoteSession(client, connection);
            remote = session;
            remoteSession = remote;
            client.getConnection().onCompleted(success -> {
                if (!success) session.authenticationFailed();
            });
            MapTool.initializeStageOne(client);
            client.start();
            // The existing connected-client timeout bounds a missing campaign or player-status reply.
            remote.settlement().get(60, TimeUnit.SECONDS);
            EventQueue.invokeAndWait(() -> {
                if (StageOne.failure.get() != null || MapTool.getClient() != client || !client.getConnection().isAlive()
                        || client.getState() != MapToolClient.State.Connected)
                    throw new IllegalStateException("Native remote connection changed before publication");
                status.put("state", "ApplicationReady");
                status.put("connectionState", "Established");
                status.put("connected", true);
                status.put("role", "GM");
                status.put("username", username);
                status.put("campaignState", "Installed");
                status.put("mapLoadState", "Loaded");
                event("connection_established", Map.of("role", "GM", "username", username));
                event("campaign_changed", campaign(client));
                send(Map.of("id", id, "success", true, "result", Map.of(
                        "id", client.getCampaign().getId().toString(),
                        "name", client.getCampaign().getName(), "username", username, "role", "GM")));
            });
        } catch (Exception | LinkageError failure) {
            String code = remote != null && remote.librarySettlementPendingOrFailed()
                    && StageOne.failure.get() == null ? "remote_library_failed"
                    : "native_state_failed".equals(StageOne.sessionFailureCode.get())
                            ? "native_state_failed" : "connection_failed";
            if (remote != null) remote.sessionFailed();
            markApplicationUnavailable(status, code);
            event("connection_failed", Map.of("code", code));
            send(Map.of("id", id, "success", false, "error", Map.of(
                    "code", code, "message", "Native connection or settlement failed")));
        }
    }

    private static void respondFileOpen(OfflineRequest request, CampaignLibraryIpc libraries,
                                        Map<String, Object> status, BlankPersonalSession personal) {
        String id = request.id();
        var parameters = request.parameters();
        if (parameters.size() != 3 || !parameters.has("expectedCampaignId")
                || !parameters.has("path") || !parameters.has("expectedDirty")) {
            send(offlineInvalidRequest(id));
            return;
        }
        final String expected;
        final Path source;
        final boolean expectedDirty;
        try {
            expected = requireString(parameters, "expectedCampaignId");
            source = Path.of(requireString(parameters, "path"));
            expectedDirty = parameters.get("expectedDirty").getAsBoolean();
            if (!source.isAbsolute() || !parameters.get("expectedDirty").getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            send(offlineInvalidRequest(id));
            return;
        }
        var current = MapTool.getCampaign();
        if (personal == null || !"Established".equals(status.get("personalSessionState"))
                || MapTool.getPlayer() == null || !MapTool.getPlayer().isGM() || current == null
                || !current.getId().toString().equals(expected)
                || MapTool.isCampaignDirty() != expectedDirty) {
            send(Map.of("id", id, "success", false, "error", Map.of("code", "state_unavailable")));
            return;
        }
        try {
            send(Map.of("id", id, "success", true, "result",
                    CampaignArchiveStartup.open(source, personal, libraries, current.getId())));
        } catch (CampaignArchiveStartup.Failure failure) {
            String code = failure.replacementStarted ? "campaign_replacement_uncertain" : failure.code;
            send(Map.of("id", id, "success", false, "error", Map.of("code", code)));
        }
    }

    private static Map<String, String> executeNativeLine(OfflineRequest request) throws ParserException {
        var parameters = request.parameters();
        String line;
        if ("get_tokens_function".equals(request.operation())) {
            if (!parameters.isEmpty()) throw new IllegalArgumentException("Expected no arguments");
            line = "[r: getTokens()]";
        } else {
            if (parameters.size() != 2)
                throw new IllegalArgumentException("Expected mode and text");
            var input = requireString(parameters, "text");
            line = switch (requireString(parameters, "mode")) {
                case "expression" -> "[r: " + input + "]";
                case "line" -> input;
                default -> throw new IllegalArgumentException("Unknown execution mode");
            };
        }
        // Use the same windowless identity lookup as native personal-session dispatch.
        // parseLine creates the typed-chat frame and owns resolver initialization and cleanup.
        var zone = NativeContext.currentZone();
        var token = NativeContext.headlessImpersonatedToken(zone);
        executingNativeLine = "execute_native_line".equals(request.operation());
        try {
            return Map.of("value", MapTool.getParser().parseLine(token, line));
        } catch (AbortFunctionException | ReturnFunctionException stopped) {
            // The desktop command boundary also ends silently on an uncaught abort or return.
            return Map.of("value", "");
        } finally {
            executingNativeLine = false;
        }
    }

    static boolean isExecutingNativeLine() {
        return EventQueue.isDispatchThread() && executingNativeLine;
    }

    private static int runOffline(OfflineLibraryIpc.Authorization authorization) throws Exception {
        var data = OfflineBootstrap.requireEmptyDataDirectory();
        try (var logging = OfflineBootstrap.initialize()) {
            var bootstrap = new FutureTask<>(() -> OfflineBootstrap.createCampaign(data));
            Thread.ofPlatform().daemon().name("offline-bootstrap").start(bootstrap);
            final Campaign campaign;
            try {
                campaign = bootstrap.get(30, TimeUnit.SECONDS);
            } catch (TimeoutException | InterruptedException failure) {
                bootstrap.cancel(true);
                throw failure;
            }
            EventQueue.invokeAndWait(() -> {
                if (Window.getWindows().length != 0) throw new IllegalStateException("Offline runtime opened a window");
                event("campaign_initialized", campaign(campaign));
                event("ready", offlineStatus());
            });

            var lines = new LinkedBlockingQueue<OfflineLine>(64);
            var nativeRequests = new java.util.concurrent.Semaphore(64);
            Thread.ofPlatform().daemon().name("offline-input").start(() -> readOffline(lines));
            var libraries = new OfflineLibraryIpc(authorization, campaign, data);
            try (libraries) {
                while (!libraries.requiresExit()) {
                    var input = lines.poll(100, TimeUnit.MILLISECONDS);
                    if (input == null) continue;
                    if (input.value() == null) break;
                    var request = parseOffline(input.value());
                    if (request == null) continue;
                    if (request.operation().equals("shutdown")) {
                        libraries.stop();
                        send(Map.of("id", request.id(), "success", true, "result", Map.of("accepted", true)));
                        break;
                    }
                    if (Set.of("get_library_status", "get_status", "get_reviewed_macro_status",
                            "execute_reviewed_macro").contains(request.operation())) {
                        respondOffline(campaign, libraries, request);
                    } else if (libraries.activatingOrActive()) {
                        if (!nativeRequests.tryAcquire()) {
                            send(Map.of("id", request.id(), "success", false, "error",
                                    Map.of("code", "state_unavailable", "message", "Native request queue is full")));
                            continue;
                        }
                        EventQueue.invokeLater(() -> {
                            try {
                                respondOffline(campaign, libraries, request);
                            } finally {
                                nativeRequests.release();
                            }
                        });
                    } else {
                        EventQueue.invokeAndWait(() -> respondOffline(campaign, libraries, request));
                    }
                }
            }
            var disposal = libraries.disposalStatus();
            if (disposal != null) event("library_disposal", disposal);
            return libraries.requiresExit() ? 1 : 0;
        }
    }

    private static void readOffline(BlockingQueue<OfflineLine> lines) {
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            try {
                for (String line; (line = input.readLine()) != null;) lines.put(new OfflineLine(line));
            } finally {
                lines.put(new OfflineLine(null));
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            // An unavailable stdin is equivalent to EOF for the offline owner.
        }
    }

    private static Map<String, Object> offlineStatus() {
        return Map.of("mode", "offline", "state", "OfflineReady", "connected", false,
                "synchronizing", false, "executionReady", false, "windows", Window.getWindows().length);
    }

    private static OfflineRequest parseOffline(String line) {
        String id = "";
        try {
            var request = JsonParser.parseString(line).getAsJsonObject();
            id = requireString(request, "id");
            if (id.isBlank()) throw new IllegalArgumentException("Request ID required");
            var operation = requireString(request, "operation");
            var parameters = request.getAsJsonObject("parameters");
            if (parameters == null) throw new IllegalArgumentException("Parameters required");
            return new OfflineRequest(id, operation, parameters);
        } catch (RuntimeException error) {
            send(offlineInvalidRequest(id));
            return null;
        }
    }

    private static Map<String, Object> offlineInvalidRequest(String id) {
        return Map.of("id", id, "success", false, "error", Map.of("code", "invalid_request",
                "message", "Invalid or unsupported request"));
    }

    private static void respondOffline(Campaign campaign, OfflineLibraryIpc libraries, OfflineRequest request) {
        if (libraries.closed()) return;
        String id = request.id();
        String operation = request.operation();
        try {
            if (OfflineLibraryIpc.handles(operation)) {
                libraries.respond(id, operation, request.parameters(),
                        response -> libraries.sendIfOpen(() -> send(response)));
                return;
            }
            Object result = switch (operation) {
                case "get_status" -> offlineStatus();
                case "get_campaign_info" -> campaign(campaign);
                case "list_maps" -> listMaps(campaign);
                case "list_tokens" -> listTokens(campaign, request.parameters());
                case "list_macros", "inspect_macro", "list_functions", "inspect_function" ->
                        NativeMacroDiscovery.execute(operation, campaign,
                                Map.of("mapId", "", "tokenIds", List.of()), request.parameters());
                default -> null;
            };
            if (result == null) {
                libraries.sendIfOpen(() -> send(Map.of("id", id, "success", false, "error", Map.of(
                        "code", "unsupported_operation", "message", "Operation unavailable in offline mode"))));
                return;
            }
            var response = Map.of("id", id, "success", true, "result", result);
            libraries.sendIfOpen(() -> {
                if (operation.equals("list_tokens")) sendObserverStatus(response);
                else send(response);
            });
        } catch (RuntimeException error) {
            libraries.sendIfOpen(() -> send(offlineInvalidRequest(id)));
        }
    }

    static int run(Configuration config) throws Exception {
        requireIsolatedLauncher();
        config.requireMutationMode();
        try (var logging = NativeApplication.initialize()) {
            var player = new LocalPlayer(config.username(), System.getenv("MAPTOOL_GM_PASSWORD"));
            var connection = ConnectionFactory.getInstance().createConnection(player.getName(),
                    new RemoteServerConfig.Socket(config.host(), config.port()));
            return run(config, player, connection);
        }
    }

    private static void requireIsolatedLauncher() {
        if (!GraphicsEnvironment.isHeadless() || !Boolean.getBoolean("maptool.stageOne")
                || System.getProperty("MAPTOOL_DATADIR") == null)
            throw new IllegalArgumentException("Use isolated launcher");
    }

    private static int run(Configuration config, LocalPlayer player, Connection connection) throws Exception {
        requireIsolatedLauncher();
        config.requireMutationMode();
        if (!config.username().equals(player.getName()))
            throw new IllegalArgumentException("Invalid native player");
        return runClient(config, connection, new MapToolClient(player, connection), null);
    }

    private static int runClient(Configuration config, Connection connection, MapToolClient client,
                                 NativeMutationIpc.Fixture fixture) throws Exception {
        MapTool.initializeStageOne(client);
        var hook = new Thread(client::close, "adapter-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        var reader = new Thread(NativeAdapter::readInput, "adapter-input");
        reader.setDaemon(true);
        reader.start();
        try {
            client.start();
            if (!StageOne.campaignReady.await(config.timeoutSeconds(), TimeUnit.SECONDS))
                StageOne.fail("Campaign initialization timeout");
            if (StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null) {
                EventQueue.invokeAndWait(() -> {
                    if (!client.getPlayer().isGM() || !client.getConnection().isAlive()
                            || client.getState() != MapToolClient.State.Connected
                            || Window.getWindows().length != 0
                            || client.getPlayerList().stream().noneMatch(p ->
                                p.getName().equals(config.username()) && p.isGM())) {
                        StageOne.fail("Native GM readiness verification failed");
                        return;
                    }
                    NativeChat.clear();
                    ready = true;
                    mutation = fixture == null ? NativeMutationIpc.activate(client, config)
                            : NativeMutationIpc.activateFixture(client, fixture);
                    event("connection_established", status(client));
                    event("campaign_initialized", campaign(client));
                    event("ready", status(client));
                });
            }
            while (StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null) {
                if (!connection.isAlive()) {
                    StageOne.fail("Unexpected server disconnect");
                    break;
                }
                String line = requests.poll(200, TimeUnit.MILLISECONDS);
                if (line != null) EventQueue.invokeAndWait(() -> respond(client, line));
            }
            if (StageOne.failure.get() != null) {
                if (!connection.isAlive()) event("connection_lost", Map.of("connected", false));
                event("runtime_error", Map.of("reason", StageOne.failure.get()));
                return 1;
            }
            return 0;
        } finally {
            ready = false;
            StageOne.stopping.countDown();
            EventQueue.invokeAndWait(() -> {
                if (mutation != null) mutation.close();
                NativePathPreview.close();
                NativeLibraryAssets.close();
                NativeGameData.clear();
                NativeActivity.clear();
                NativeChat.clear();
            });
            try {
                try {
                    NativePathPreview.awaitCleanup();
                    // Drain the preview's EDT completion before announcing disconnection.
                    EventQueue.invokeAndWait(() -> {});
                } finally {
                    NativeLibraryAssets.awaitVerificationCleanup();
                }
            } finally {
                client.close();
            }
            Runtime.getRuntime().removeShutdownHook(hook);
            event("disconnected", Map.of("transportAlive", client.getConnection().isAlive()));
        }
    }

    static void observeMutationScope() {
        if (mutation != null) mutation.observeScope();
    }

    static Map<String, Object> status(MapToolClient client) {
        return Map.of("connected", client.getConnection().isAlive() && StageOne.failure.get() == null,
                "role", client.getPlayer().isGM() ? "GM" : "PLAYER",
                "state", client.getState().name(), "windows", Window.getWindows().length,
                "synchronizing", NativeEvents.synchronizing(),
                "passiveRuntimeReady", StageOne.passiveRuntimeReady(),
                "executionReady", false,
                "gameDataStatus", NativeGameData.status());
    }

    static Map<String, Object> campaign(MapToolClient client) {
        return campaign(client.getCampaign());
    }

    private static Map<String, Object> campaign(Campaign campaign) {
        return Map.of("id", campaign.getId().toString(), "name", Objects.toString(campaign.getName(), ""),
                "mapCount", campaign.getZones().size(),
                "landingMapId", Objects.toString(campaign.getLandingMapId(), ""));
    }

    private static List<Map<String, Object>> listMaps(Campaign campaign) {
        return campaign.getZones().stream()
                .map(z -> Map.<String, Object>of("id", z.getId().toString(), "name", z.getName(),
                        "tokenCount", z.getAllTokens().size(), "visible", z.isVisible(),
                        "playerAlias", Objects.toString(z.getPlayerAlias(), ""),
                        "hasFog", z.hasFog(), "vision", z.getVisionType().name(),
                        "gridSize", z.getGrid().getSize())).toList();
    }

    private static List<Map<String, Object>> listTokens(Campaign campaign, JsonObject parameters) {
        return queryMap(campaign, parameters).getAllTokens().stream().map(t -> {
            var result = tokenSummary(t);
            result.put("id", t.getId().toString());
            return result;
        }).toList();
    }

    private static Map<String, Object> observerStatus(MapToolClient client) {
        var result = new LinkedHashMap<>(status(client));
        result.remove("windows");
        boolean available = Boolean.TRUE.equals(result.get("connected"))
                && !Boolean.TRUE.equals(result.get("synchronizing")) && client.getCampaign() != null;
        result.put("campaign", available ? campaign(client) : null);
        return result;
    }

    private static Map<String, Object> encounter(MapToolClient client, JsonObject parameters) {
        var campaign = client.getCampaign();
        var mapId = parameters.getAsJsonPrimitive("mapId");
        if (mapId == null || !mapId.isString()) throw new IllegalArgumentException("Map ID required");
        var zone = campaign.getZones().stream()
                .filter(z -> z.getId().toString().equals(mapId.getAsString())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown map"));
        var list = zone.getInitiativeList();
        int current = list.getCurrent();
        if (current < -1 || current >= list.getSize())
            throw new IllegalStateException("Invalid current initiative index");
        var entries = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < list.getSize(); index++) {
            var entry = list.getTokenInitiative(index);
            var token = zone.getToken(entry.getId());
            if (token == null) throw new IllegalStateException("Unresolved initiative token");
            entries.add(Map.of("index", index, "tokenId", entry.getId().toString(),
                    "name", token.getName(), "holding", entry.isHolding(),
                    "state", Objects.toString(entry.getState(), "")));
        }
        return Map.of("campaignId", campaign.getId().toString(), "mapId", zone.getId().toString(),
                "mapName", zone.getName(), "round", list.getRound(), "current", current, "entries", entries,
                "activityCursor", NativeActivity.cursor(campaign, zone));
    }

    static String requireString(JsonObject parameters, String key) {
        var value = parameters.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Invalid " + key);
        return value.getAsString();
    }

    private static Zone queryMap(Campaign campaign, JsonObject parameters) {
        String mapId = requireString(parameters, "mapId");
        var zone = campaign.getZone(GUID.valueOf(mapId));
        if (zone == null || !zone.getId().toString().equals(mapId))
            throw new IllegalArgumentException("Unknown map");
        return zone;
    }

    private static String tokenType(Token token) {
        // MapTool 1.18.9's getType() writes NPC back for an unsupported stored value.
        // Read the pinned native field without triggering that normalization or serializing
        // unrelated token data. An unavailable or unrecognized value stays unknown.
        try {
            var field = Token.class.getDeclaredField("tokenType");
            if (!field.trySetAccessible()) return null;
            var raw = field.get(token);
            if (Token.Type.PC.name().equals(raw)) return Token.Type.PC.name();
            if (Token.Type.NPC.name().equals(raw)) return Token.Type.NPC.name();
        } catch (ReflectiveOperationException | SecurityException ignored) {
            // The classification is optional metadata if the pinned field is inaccessible.
        }
        return null;
    }

    private static Map<String, Object> tokenSummary(Token token) {
        var result = new LinkedHashMap<String, Object>(Map.of("name", token.getName(),
                "x", token.getX(), "y", token.getY(), "visible", token.isVisible(),
                "layer", token.getLayer().name()));
        result.put("tokenType", tokenType(token));
        return result;
    }

    private static Map<String, Object> tokenDetails(Token token, JsonObject parameters) {
        var requested = new LinkedHashSet<String>();
        if (parameters.has("properties")) {
            var values = parameters.get("properties");
            if (!values.isJsonArray() || values.getAsJsonArray().size() > 32)
                throw new IllegalArgumentException("Invalid property names");
            for (var value : values.getAsJsonArray()) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                        || value.getAsString().isBlank() || !requested.add(value.getAsString()))
                    throw new IllegalArgumentException("Invalid or duplicate property name");
            }
        }
        // The native token map is case-insensitive. Use the stored spellings to support
        // exact name lookup, then use the same raw string conversion as Token.toDto().
        var names = new HashSet<>(token.getPropertyNamesRaw());
        var properties = new LinkedHashMap<String, String>();
        var missing = new ArrayList<String>();
        for (String name : requested) {
            if (names.contains(name)) properties.put(name, Objects.toString(token.getProperty(name), ""));
            else missing.add(name);
        }
        var result = tokenSummary(token);
        result.put("propertyNames", names.stream().sorted().toList());
        result.put("properties", properties);
        result.put("missingProperties", missing);
        return result;
    }

    static Object execute(MapToolClient client, String operation, JsonObject parameters) {
        if (StageOne.failure.get() != null) throw new IllegalStateException("Native session invalid");
        if (NativeEvents.synchronizing() && !Set.of("get_status", "get_observer_status", "get_runtime_info",
                "cancel_movement_path", "shutdown").contains(operation))
            throw new IllegalStateException("Map reconciliation pending");
        return switch (operation) {
            case "list_macros", "inspect_macro", "list_functions", "inspect_function" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeMacroDiscovery.execute(operation, client.getCampaign(), selection.state(), parameters);
            }
            case "list_add_on_libraries" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeAddOns.list();
            }
            case "get_add_on_archive" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.request(parameters, client.getServerCommand()::getAsset);
            }
            case "inspect_add_on_script" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.inspect(parameters);
            }
            case "cancel_add_on_archive" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.cancel(parameters);
            }
            case "cancel_movement_path" -> NativePathPreview.cancel(parameters);
            case "get_current_map", "set_current_map", "get_selected_tokens", "select_tokens", "clear_selection" -> selection.execute(client, operation, parameters);
            case "get_status" -> status(client);
            case "get_observer_status" -> observerStatus(client);
            case "get_encounter" -> encounter(client, parameters);
            case "get_map_geometry" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                yield NativeSpatial.mapGeometry(campaign, queryMap(campaign, parameters));
            }
            case "get_distance", "find_tokens_in_area" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield operation.equals("get_distance") ? NativeDistances.distance(client, campaign, zone, parameters)
                        : NativeDistances.findTokens(client, campaign, zone, parameters);
            }
            case "check_movement_segment" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeTopology.checkSegment(client, campaign, zone, parameters);
            }
            case "get_vision_context" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeVision.context(client, campaign, zone, parameters);
            }
            case "get_recent_activity" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeActivity.recent(campaign, zone, parameters);
            }
            case "get_recent_chat" -> {
                if (!chatAvailable(client)) {
                    NativeChat.clear();
                    throw new IllegalStateException("GM chat history unavailable");
                }
                yield NativeChat.recent(client.getCampaign(), client.getPlayer().getName(), parameters);
            }
            case "get_campaign_info" -> campaign(client);
            case "get_runtime_info" -> Map.of("mapToolVersion", MapTool.getVersion().toString(),
                    "adapterVersion", 1, "javaVersion", System.getProperty("java.version"));
            case "list_maps" -> listMaps(client.getCampaign());
            case "list_tokens" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield listTokens(client.getCampaign(), parameters);
            }
            case "get_token_details", "list_token_macros", "inspect_token_macro", "get_token_footprint" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                String tokenId = requireString(parameters, "tokenId");
                var token = zone.getToken(GUID.valueOf(tokenId));
                if (token == null || !token.getId().toString().equals(tokenId))
                    throw new IllegalArgumentException("Unknown token");
                if (operation.equals("get_token_footprint"))
                    yield NativeSpatial.tokenFootprint(campaign, zone, token);
                var result = new LinkedHashMap<String, Object>();
                result.put("campaignId", campaign.getId().toString());
                result.put("mapId", zone.getId().toString());
                result.put("tokenId", tokenId);
                switch (operation) {
                    case "get_token_details" -> result.putAll(tokenDetails(token, parameters));
                    case "list_token_macros" -> result.put("macros", NativeMacros.listToken(token));
                    case "inspect_token_macro" -> result.putAll(NativeMacros.inspectToken(token, parameters));
                }
                yield result;
            }
            case "get_token" -> {
                var zone = client.getCampaign().getZone(net.rptools.maptool.model.GUID.valueOf(parameters.get("mapId").getAsString()));
                var token = zone.getToken(net.rptools.maptool.model.GUID.valueOf(parameters.get("tokenId").getAsString()));
                yield Map.of("id", token.getId().toString(), "name", token.getName(), "x", token.getX(), "y", token.getY(),
                        "visible", token.isVisible(), "layer", token.getLayer().name(), "properties", token.toDto().getPropertiesMap());
            }
            case "get_initiative" -> {
                var zone = client.getCampaign().getZone(net.rptools.maptool.model.GUID.valueOf(parameters.get("mapId").getAsString()));
                var list = zone.getInitiativeList();
                yield Map.of("round", list.getRound(), "current", list.getCurrent(),
                        "entries", java.util.stream.IntStream.range(0, list.getSize()).mapToObj(i -> {
                            var entry = list.getTokenInitiative(i);
                            return Map.of("tokenId", entry.getId().toString(), "holding", entry.isHolding(),
                                    "state", Objects.toString(entry.getState(), ""));
                        }).toList());
            }
            case "shutdown" -> Map.of("accepted", true);
            default -> throw new IllegalArgumentException("Unknown operation");
        };
    }

    static void respond(MapToolClient client, String line) {
        String id = "";
        try {
            var request = JsonParser.parseString(line).getAsJsonObject();
            if (!request.get("id").getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            id = request.get("id").getAsString();
            if (NativePathPreview.hasRequest(id)) return;
            if (!request.get("operation").getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            String operation = request.get("operation").getAsString();
            if (id.isBlank()) throw new IllegalArgumentException();
            var parameters = request.getAsJsonObject("parameters");
            if (parameters == null) throw new IllegalArgumentException();
            if (NativeMutationIpc.handles(operation)) {
                if (mutation == null) throw new IllegalStateException("Mutation unavailable");
                final String responseId = id;
                mutation.respond(operation, parameters, result -> sendObserverStatus(
                        Map.of("id", responseId, "success", true, "result", result)));
                return;
            }
            if (operation.equals("preview_movement_path")) {
                NativePathPreview.start(client, id, parameters, NativeAdapter::sendObserverStatus);
                return;
            }
            if (operation.equals("get_reachable_cells")) {
                NativePathPreview.startReachability(client, id, parameters, NativeAdapter::sendObserverStatus);
                return;
            }
            if (Set.of("get_encounter", "get_recent_activity", "list_maps", "list_tokens", "get_token_details",
                    "list_token_macros", "inspect_token_macro", "get_map_geometry", "get_token_footprint",
                    "get_distance", "find_tokens_in_area", "check_movement_segment", "get_vision_context").contains(operation)
                    && !client.getConnection().isAlive())
                throw new IllegalStateException("Native transport unavailable");
            Object result = execute(client, operation, parameters);
            var response = Map.of("id", id, "success", true, "result", result);
            if (Set.of("get_observer_status", "get_map_geometry", "get_token_footprint",
                    "get_distance", "find_tokens_in_area", "check_movement_segment", "get_vision_context",
                    "list_tokens", "get_token_details").contains(operation))
                sendObserverStatus(response);
            else send(response);
            if (operation.equals("shutdown")) {
                NativeChat.clear();
                StageOne.stopping.countDown();
            }
        } catch (IllegalStateException error) {
            send(Map.of("id", id, "success", false,
                    "error", Map.of("code", "state_unavailable", "message", "Native campaign state unavailable")));
        } catch (RuntimeException error) {
            send(Map.of("id", id, "success", false,
                    "error", Map.of("code", "invalid_request", "message", "Invalid or unsupported request")));
        }
    }
}
