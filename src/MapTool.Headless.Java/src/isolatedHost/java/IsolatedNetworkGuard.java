// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.FilePermission;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetPermission;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketPermission;
import java.nio.file.Path;
import java.security.Permission;

/**
 * Session filesystem and process protections with optional test network isolation.
 * Application networking follows native MapTool policy. The isolated host overlay
 * binds explicitly to 127.0.0.1. This guard does not confine arbitrary native code.
 */
@SuppressWarnings("removal")
public final class IsolatedNetworkGuard extends SecurityManager {
    private final String mode = System.getProperty("isolated.mode", "");
    private final Path root = Path.of(System.getProperty("isolated.root")).normalize();
    private final int clientPort;
    private boolean clientArmed;
    private Thread connecting;
    private boolean clientConnectChecked;
    private boolean abortClientConnectionForTest;
    private boolean bound;
    private volatile boolean gameplayIoBlocked;
    private volatile ArchiveAttempt archiveAttempt;
    private boolean archivePublished;
    private final java.util.concurrent.atomic.AtomicInteger gameplayDenied = new java.util.concurrent.atomic.AtomicInteger();

    static AutoCloseable blockGameplayIo() {
        requireMode("offline");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        if (guard.gameplayIoBlocked) throw new IllegalStateException("Gameplay I/O guard already active");
        guard.gameplayIoBlocked = true;
        return () -> guard.gameplayIoBlocked = false;
    }

    static int gameplayDenials() {
        return ((IsolatedNetworkGuard) System.getSecurityManager()).gameplayDenied.get();
    }

    private void denyGameplayIo(String reason) {
        if (gameplayIoBlocked) {
            gameplayDenied.incrementAndGet();
            throw new SecurityException(reason);
        }
    }
    private final java.util.concurrent.atomic.AtomicInteger offlineNetworkChecks = new java.util.concurrent.atomic.AtomicInteger();
    private final boolean traceOfflineNetwork = Boolean.getBoolean("isolated.traceFirstNetworkCheck");
    private final boolean traceProtectedWrites = Boolean.getBoolean("isolated.traceProtectedWrites");
    private final java.util.concurrent.atomic.AtomicReference<NetworkObservation> firstOfflineNetwork =
            new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicInteger offlineProtectedWrites = new java.util.concurrent.atomic.AtomicInteger();

    static int offlineNetworkChecks() {
        requireMode("offline");
        return ((IsolatedNetworkGuard) System.getSecurityManager()).offlineNetworkChecks.get();
    }

    static int offlineProtectedWrites() {
        requireMode("offline");
        return ((IsolatedNetworkGuard) System.getSecurityManager()).offlineProtectedWrites.get();
    }

    private record NetworkObservation(String operation, String target, int port, String actions,
                                      boolean permitted, StackTraceElement[] stack) {}

    static void reportFirstOfflineNetworkCheck(java.io.PrintStream output) {
        requireMode("offline");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        var observation = guard.firstOfflineNetwork.get();
        if (observation == null) return;
        output.printf("NETWORK_CHECK count=%d operation=%s target=%s port=%d actions=%s decision=%s%n",
                guard.offlineNetworkChecks.get(), observation.operation(), observation.target(), observation.port(),
                observation.actions(), observation.permitted() ? "permitted" : "denied");
        for (var frame : observation.stack()) {
            output.printf("  at %s.%s:%d%n", frame.getClassName(), frame.getMethodName(), frame.getLineNumber());
        }
    }

    private enum ProtectedWriteCategory { NONLITERAL, OUTSIDE_SESSION, CAMPAIGN_FILE }

    private record ProtectedWrite(String actions, String target, StackTraceElement[] stack) {}

    private final java.util.concurrent.atomic.AtomicReferenceArray<ProtectedWrite> firstProtectedWrites =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(ProtectedWriteCategory.values().length);

    static void reportProtectedWrites(java.io.PrintStream output) {
        requireMode("offline");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        for (var category : ProtectedWriteCategory.values()) {
            var observation = guard.firstProtectedWrites.get(category.ordinal());
            if (observation == null) continue;
            output.printf("PROTECTED_WRITE category=%s actions=%s target=%s decision=denied%n",
                    category, observation.actions(), observation.target());
            for (var frame : observation.stack()) {
                output.printf("  at %s.%s:%d%n", frame.getClassName(), frame.getMethodName(), frame.getLineNumber());
            }
        }
    }

    private void countProtectedWrite(ProtectedWriteCategory category, String actions, String name, Path path) {
        if (!"offline".equals(mode)) return;
        offlineProtectedWrites.incrementAndGet();
        if (!traceProtectedWrites || firstProtectedWrites.get(category.ordinal()) != null) return;
        String target = "<redacted>";
        if (path == null) {
            if ("<<ALL FILES>>".equals(name)) target = name;
            var temporary = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
            if (temporary.startsWith(root) && (temporary + java.io.File.separator + "*").equals(name)) {
                target = "<session>/" + root.relativize(temporary) + "/*";
            }
        } else {
            var javaHome = Path.of(System.getProperty("java.home"));
            var systemRoot = System.getenv("SystemRoot");
            if (path.startsWith(root)) target = "<session>/" + root.relativize(path);
            else if (path.startsWith(javaHome)) target = "<java.home>/" + javaHome.relativize(path);
            else if (systemRoot != null && path.startsWith(Path.of(systemRoot))) {
                target = "<system-root>/" + Path.of(systemRoot).relativize(path);
            } else if (path.getParent() != null && path.getParent().equals(root.getParent())) {
                target = "<session-parent>/" + path.getFileName();
            } else if (path.getFileName() != null && path.getFileName().toString().matches("(?i)(fonts|temp|tmp|\\.maptool(?:-rp)?|fontconfig[^\\\\/]*)")) {
                target = "<external>/" + path.getFileName();
            }
        }
        var stack = new Throwable().getStackTrace();
        firstProtectedWrites.compareAndSet(category.ordinal(), null,
                new ProtectedWrite(actions, target, java.util.Arrays.copyOfRange(stack, 1, Math.min(17, stack.length))));
    }

    private void countOfflineNetworkCheck(String operation, String host, int port, String actions, boolean permitted) {
        if (!"offline".equals(mode)) return;
        if (offlineNetworkChecks.incrementAndGet() == 1 && traceOfflineNetwork) {
            String target = host == null ? "none" : "127.0.0.1".equals(host) ? "ipv4-loopback" : "redacted";
            var stack = new Throwable().getStackTrace();
            firstOfflineNetwork.set(new NetworkObservation(operation, target, port, actions, permitted,
                    java.util.Arrays.copyOfRange(stack, 1, Math.min(17, stack.length))));
        }
    }
    private Thread binding;

    private static final class ClientSocketPath {
        private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
        private static final Class<?> SOCKS_SOCKET_IMPL = Class.forName(Socket.class.getModule(), "java.net.SocksSocketImpl");
    }

    public IsolatedNetworkGuard() {
        if (Runtime.version().feature() != 21
                || !(applicationNetworking() || mode.equals("offline") || mode.equals("host") || mode.equals("client"))
                || !root.isAbsolute() || root.getParent() == null
                || !root.equals(Path.of("").toAbsolutePath().normalize())) {
            throw new SecurityException("Invalid isolated runtime");
        }
        String port = System.getProperty("isolated.port");
        if ("client".equals(mode)) {
            if (ClientSocketPath.SOCKS_SOCKET_IMPL == null) throw new SecurityException("Unsupported isolated socket runtime");
            if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535) {
                throw new SecurityException("Isolated client port required");
            }
            clientPort = Integer.parseInt(port);
            // The JDK's SOCKS implementation can dial a selected proxy after checking only the
            // original destination. Force direct connections and suppress system proxy discovery
            // before ProxySelector initializes and this guard is installed.
            System.setProperty("java.net.useSystemProxies", "false");
            ProxySelector.setDefault(null);
        } else {
            if (port != null) throw new SecurityException("Unexpected isolated client port");
            clientPort = -1;
        }
    }

    private boolean applicationNetworking() {
        return "application".equals(mode);
    }

    public static void requireMode(String expected) {
        if (!(System.getSecurityManager() instanceof IsolatedNetworkGuard guard)
                || !guard.mode.equals(expected)) {
            throw new SecurityException("Isolated JVM guard required");
        }
    }

    /** Test-only scope for the one owner-approved HM-04.3 destination. */
    static ArchiveAttempt beginArchiveSave(boolean failZipCreation) throws java.io.IOException {
        requireMode("offline");
        return ((IsolatedNetworkGuard) System.getSecurityManager()).beginApprovedSave(failZipCreation);
    }

    private synchronized ArchiveAttempt beginApprovedSave(boolean failZipCreation) throws java.io.IOException {
        Path approved = Path.of("F:\\GitHub\\Headless MapTool\\artifacts\\hm04-3-save-validation"
                + "\\session\\output\\hm04-3-validation.cmpgn");
        if (archiveAttempt != null || !root.toString().equals(approved.getParent().getParent().toString())) {
            throw new SecurityException("Expected the approved disposable save session");
        }
        var attempt = new ArchiveAttempt(this, approved, root.resolve("data/tmp"), failZipCreation);
        attempt.checkLocations();
        if (java.nio.file.Files.exists(approved, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new java.nio.file.FileAlreadyExistsException(approved.toString());
        }
        if (archivePublished) throw new SecurityException("Archive publication already completed");
        archiveAttempt = attempt;
        return attempt;
    }

    static void moveToNewFile(Path stage, Path destination) throws java.io.IOException {
        // On Windows ATOMIC_MOVE uses replacement semantics. Use neither option.
        java.nio.file.Files.move(stage, destination);
    }

    static final class ArchiveAttempt implements AutoCloseable {
        private final IsolatedNetworkGuard guard;
        private final Path approved;
        private final Path staging;
        private final boolean failZipCreation;
        private final Thread worker = Thread.currentThread();
        private String stageId;
        private boolean publishing;
        private boolean usedPublicationCheck;

        private ArchiveAttempt(IsolatedNetworkGuard guard, Path approved, Path staging, boolean failZipCreation) {
            this.guard = guard;
            this.approved = approved;
            this.staging = staging;
            this.failZipCreation = failZipCreation;
        }

        private void checkLocations() throws java.io.IOException {
            if (!staging.toString().equals(staging.toRealPath().toString())
                    || !approved.getParent().toString().equals(approved.getParent().toRealPath().toString())
                    || !java.nio.file.Files.getFileStore(staging)
                            .equals(java.nio.file.Files.getFileStore(approved.getParent()))) {
                throw new SecurityException("Archive staging and output must use canonical same-volume directories");
            }
        }

        void publish(Path stage) throws java.io.IOException {
            checkLocations();
            if (Thread.currentThread() != worker || guard.archiveAttempt != this || stageId == null
                    || usedPublicationCheck || !stage.toString().equals(staging.resolve(stageId + ".pak").toString())
                    || !stage.toString().equals(stage.toRealPath().toString())
                    || !java.nio.file.Files.isRegularFile(stage, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new SecurityException("Expected this worker's closed native stage");
            }
            publishing = true;
            try {
                moveToNewFile(stage, approved);
                guard.archivePublished = true;
            } finally {
                publishing = false;
            }
        }

        private boolean permits(FilePermission file, Path target) {
            if (!file.getName().equals(target.toString())) return false;
            if (target.toString().equals(approved.toString())) {
                if (!publishing || usedPublicationCheck || !file.getActions().equals("write")) return false;
                usedPublicationCheck = true;
                return true;
            }
            if (!target.startsWith(staging) || target.equals(staging)) return false;
            var relative = staging.relativize(target);
            String entry = relative.getName(0).toString();
            if (stageId == null && relative.getNameCount() == 1 && entry.matches("[0-9A-F]{32}\\.tmp")
                    && file.getActions().equals("write")
                    && !java.nio.file.Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                stageId = entry.substring(0, 32);
            }
            if (stageId == null) return false;
            boolean zip = entry.equals(stageId + ".pak") && relative.getNameCount() == 1;
            if (!entry.equals(stageId + ".tmp") && !zip) return false;
            if (zip && failZipCreation && !publishing) return false;
            for (Path current = target; current != null && current.startsWith(staging); current = current.getParent()) {
                if (!java.nio.file.Files.exists(current, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    if (!current.toString().equals(current.toRealPath().toString())) return false;
                } catch (java.io.IOException failure) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public void close() {
            if (Thread.currentThread() != worker || guard.archiveAttempt != this)
                throw new IllegalStateException("Archive grant belongs to the save worker");
            guard.archiveAttempt = null;
        }
    }

    @Override public void checkPermission(Permission permission) {
        if (permission instanceof SocketPermission socket) {
            if (applicationNetworking()) return;
            countOfflineNetworkCheck("checkPermission(SocketPermission)", socket.getName(), -1, socket.getActions(), false);
            denyGameplayIo("Gameplay network I/O denied");
            throw new SecurityException("Network access denied");
        }
        if (permission instanceof RuntimePermission && permission.getName().equals("setSecurityManager")) {
            throw new SecurityException("Guard replacement denied");
        }
        if ("client".equals(mode) && permission instanceof NetPermission && permission.getName().equals("setProxySelector")) {
            throw new SecurityException("Proxy selector replacement denied");
        }
        if (permission instanceof java.nio.file.LinkPermission) {
            throw new SecurityException("Links denied");
        }
        if (permission instanceof FilePermission file) {
            String actions = file.getActions();
            if (actions.contains("execute")) denyGameplayIo("Gameplay process launch denied");
            if (actions.contains("execute")) throw new SecurityException("Process launch denied");
            if (actions.contains("write") || actions.contains("delete")) {
                denyGameplayIo("Gameplay file persistence denied");
                Path target;
                try {
                    target = Path.of(file.getName()).toAbsolutePath().normalize();
                } catch (java.nio.file.InvalidPathException invalid) {
                    // Libraries may query wildcard Java FilePermissions, including <<ALL FILES>>.
                    countProtectedWrite(ProtectedWriteCategory.NONLITERAL, actions, file.getName(), null);
                    throw new SecurityException("Nonliteral file permission denied");
                }
                var attempt = archiveAttempt;
                if (attempt != null && attempt.worker == Thread.currentThread()) {
                    if (attempt.permits(file, target)) return;
                    countProtectedWrite(ProtectedWriteCategory.CAMPAIGN_FILE, actions, file.getName(), target);
                    throw new SecurityException("Archive worker write outside the approved stage or publication");
                }
                if (!target.startsWith(root) || target.toString().toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".cmpgn")) {
                    countProtectedWrite(target.startsWith(root) ? ProtectedWriteCategory.CAMPAIGN_FILE
                            : ProtectedWriteCategory.OUTSIDE_SESSION, actions, file.getName(), target);
                    throw new SecurityException("Protected write");
                }
            }
        }
    }

    @Override public void checkPermission(Permission permission, Object context) {
        checkPermission(permission);
    }

    @Override public void checkSetFactory() {
        // Keep the default Socket implementation that performs the nested check. Other
        // factories, including MapTool's native URL handlers, retain their existing policy.
        if ("client".equals(mode) && ClientSocketPath.STACK.getCallerClass() == Socket.class) {
            throw new SecurityException("Socket factory replacement denied");
        }
        super.checkSetFactory();
    }

    public static ServerSocket openHostSocket() throws IOException {
        requireMode("host");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.bound) throw new SecurityException("Additional listener denied");
            guard.bound = true;
            guard.binding = Thread.currentThread();
            try {
                return new ServerSocket(0, 50, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            } finally {
                guard.binding = null;
            }
        }
    }

    @Override public synchronized void checkListen(int port) {
        if (applicationNetworking()) return;
        countOfflineNetworkCheck("checkListen", null, port, "listen", false);
        denyGameplayIo("Gameplay network I/O denied");
        if (binding != Thread.currentThread() || port != 0) throw new SecurityException("Listener denied");
    }

    @Override public void checkAccept(String host, int port) {
        if (applicationNetworking()) return;
        countOfflineNetworkCheck("checkAccept", host, port, "accept", false);
        denyGameplayIo("Gameplay network I/O denied");
        if (!mode.equals("host") || !host.equals("127.0.0.1")) {
            throw new SecurityException("Non-local peer denied");
        }
    }

    /** Permit one synchronous native SocketConnection.open on the supervisor's loopback endpoint. */
    public static void allowClientConnection() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.clientArmed) throw new SecurityException("Additional client connection denied");
            if (ProxySelector.getDefault() != null) throw new SecurityException("Direct client connection required");
            guard.clientArmed = true;
            guard.connecting = Thread.currentThread();
        }
    }

    /** Additional one-way restriction for the offline check-sequence test. */
    static void abortClientConnectionAfterChecksForTest() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.clientArmed) throw new SecurityException("Client connection already armed");
            guard.abortClientConnectionForTest = true;
        }
    }

    static final class PreConnectTestAbort extends SecurityException {
        PreConnectTestAbort() { super("Offline pre-connect stop"); }
    }

    public static void closeClientAccess() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            guard.connecting = null;
        }
    }

    @Override public synchronized void checkConnect(String host, int port) {
        if (applicationNetworking()) return;
        countOfflineNetworkCheck("checkConnect", host, port, port == -1 ? "resolve" : "connect",
                "127.0.0.1".equals(host) && port == -1 && !gameplayIoBlocked);
        denyGameplayIo("Gameplay network I/O denied");
        // A numeric loopback address may be resolved locally for bind/getLocalAddress.
        if (!"127.0.0.1".equals(host)) throw new SecurityException("Egress denied");
        if (port == -1) return;
        if (connecting != Thread.currentThread() || port != clientPort) throw new SecurityException("Egress denied");

        // Java 21's Socket(String,int) checks once in Socket.connect and once in the
        // adjacent SocksSocketImpl.connect. A second outer check or another socket API
        // must not spend the grant. Match the actual JDK classes and overloads in order.
        var frames = ClientSocketPath.STACK.walk(stack -> stack.skip(1).limit(5).toList());
        int start = clientConnectChecked ? 1 : 0;
        if (frames.size() < start + 4
                || (clientConnectChecked && !matches(frames.get(0), ClientSocketPath.SOCKS_SOCKET_IMPL, "connect", "(Ljava/net/SocketAddress;I)V"))
                || !matches(frames.get(start), Socket.class, "connect", "(Ljava/net/SocketAddress;I)V")
                || !matches(frames.get(start + 1), Socket.class, "connect", "(Ljava/net/SocketAddress;)V")
                || !matches(frames.get(start + 2), Socket.class, "<init>", "(Ljava/net/SocketAddress;Ljava/net/SocketAddress;Z)V")
                || !matches(frames.get(start + 3), Socket.class, "<init>", "(Ljava/lang/String;I)V")) {
            throw new SecurityException("Egress denied");
        }
        if (clientConnectChecked) {
            connecting = null;
            if (abortClientConnectionForTest) throw new PreConnectTestAbort();
        } else {
            clientConnectChecked = true;
        }
    }

    private static boolean matches(StackWalker.StackFrame frame, Class<?> type, String method, String descriptor) {
        return frame.getDeclaringClass() == type && frame.getMethodName().equals(method)
                && frame.getDescriptor().equals(descriptor);
    }

    @Override public void checkConnect(String host, int port, Object context) {
        checkConnect(host, port);
    }
}
