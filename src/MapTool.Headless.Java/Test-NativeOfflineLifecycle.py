# SPDX-License-Identifier: AGPL-3.0-or-later
"""Focused IPC checks against separately compiled production classes on pinned Java 21."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
from queue import Queue
import re
import secrets
import subprocess
import tempfile
import time
from threading import Thread
import zipfile


MAIN = "net.rptools.maptool.headless.OfflineLifecycleMonitor"
STANDALONE_SHA = "23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9"
GRASS_SHA = "e305a00823f88464cf284b47575b55f01346218773f97a80e2b1827b28daeb46"
LIBRARY_SHA = "7DAF9302401D02C50DB07EA5954570E043DDB7CECE0595F103C93DFF3981747A"
LIBRARY_ASSET = "7e082385d9de6358d65128705e39244b"
LIBRARY_NAMESPACE = "org.headless.preparation"
MONITOR = """
package net.rptools.maptool.headless;

public final class OfflineLifecycleMonitor {
    private static final class RegistrationQueue extends java.awt.EventQueue {
        boolean arm;
        private java.awt.AWTEvent held;
        private java.awt.AWTEvent releaseAt;
        int releaseAfter = 1;
        private ResourceDrainProbe resourceDrain;
        private java.awt.AWTEvent closeAt;

        @Override public synchronized void postEvent(java.awt.AWTEvent event) {
            if (arm && java.awt.EventQueue.isDispatchThread() && event instanceof java.awt.event.InvocationEvent) {
                arm = false;
                held = event;
                NativeAdapter.event("test_registration_held", java.util.Map.of());
                return;
            }
            if (held != null || resourceDrain != null) {
                var caller = StackWalker.getInstance().walk(frames -> frames.filter(frame ->
                        (frame.getClassName().equals(NativeAdapter.class.getName())
                            && frame.getMethodName().equals("respondApplication"))
                        || (frame.getClassName().equals(CampaignLibraryIpc.class.getName())
                            && frame.getMethodName().equals("close")))
                        .map(StackWalker.StackFrame::getMethodName).findFirst().orElse(""));
                if (resourceDrain != null && "close".equals(caller)) closeAt = event;
                if (held != null && ("close".equals(caller) || ("respondApplication".equals(caller) && --releaseAfter == 0)))
                    releaseAt = event;
            }
            super.postEvent(event);
        }

        @Override protected void dispatchEvent(java.awt.AWTEvent event) {
            if (closeAt == event && "resource-blocked-edt".equals(System.getProperty("headless.test.registration"))) {
                NativeAdapter.event("test_shutdown_edt_blocked", java.util.Map.of());
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            super.dispatchEvent(event);
            boolean closeTurn;
            synchronized (this) {
                closeTurn = closeAt == event;
                if (closeTurn) closeAt = null;
                if (releaseAt == event) {
                    var pending = held;
                    held = null;
                    releaseAt = null;
                    releaseAfter = 1;
                    super.postEvent(pending);
                }
            }
            if (resourceDrain != null) resourceDrain.afterDispatch(closeTurn);
        }
    }

    /** Gates only the first native lookup of the reviewed callback resource. */
    private static final class ResourceDrainProbe {
        private final String namespace;
        private final net.rptools.lib.MD5Key resource;
        private final net.rptools.lib.MD5Key archive;
        private final boolean hold;
        private final boolean fail;
        private final boolean deadline;
        private final boolean reconnect;
        private final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.atomic.AtomicBoolean firstRead = new java.util.concurrent.atomic.AtomicBoolean();
        private java.util.function.Function<net.rptools.lib.MD5Key, net.rptools.maptool.model.Asset> lookup;
        private net.rptools.maptool.model.gamedata.DataStore store;
        private net.rptools.maptool.model.Campaign campaign;
        private net.rptools.maptool.model.library.addon.AddOnLibrary library;
        private net.rptools.maptool.client.MapToolVariableResolver resolver;
        private org.graalvm.polyglot.Context context;
        private boolean armed;
        private volatile boolean draining;
        private volatile boolean resourceSettled;
        private volatile boolean ownerReleased;
        private boolean campaignReleased;

        ResourceDrainProbe(String mode, String namespace) {
            this.namespace = namespace;
            resource = new net.rptools.lib.MD5Key(System.getProperty("headless.test.resourceKey"));
            archive = new net.rptools.lib.MD5Key(System.getProperty("headless.test.scopedAsset"));
            hold = !"resource-completed".equals(mode) && !"resource-settlement".equals(mode);
            fail = "resource-failure".equals(mode);
            deadline = mode.startsWith("resource-deadline-");
            reconnect = "resource-reconnect".equals(mode);
        }

        @SuppressWarnings("unchecked")
        private void installLookup() throws ReflectiveOperationException {
            var library = new net.rptools.maptool.model.library.LibraryManager().getLibrary(namespace).orElse(null);
            if (!(library instanceof net.rptools.maptool.model.library.addon.AddOnLibrary addOn)) return;
            this.library = addOn;
            resolver = RegistrationProbe.bridge().getVariableResolver();
            store = DetachedLibraryRegistration.store(addOn);
            if (store == null) throw new IllegalStateException("Resource probe requires the detached store");
            campaign = net.rptools.maptool.client.MapTool.getCampaign();
            var lookupField = addOn.getClass().getDeclaredField("assetLookup");
            lookupField.setAccessible(true);
            lookup = (java.util.function.Function<net.rptools.lib.MD5Key, net.rptools.maptool.model.Asset>)
                    lookupField.get(addOn);
            lookupField.set(addOn, (java.util.function.Function<net.rptools.lib.MD5Key, net.rptools.maptool.model.Asset>)
                    this::lookupResource);
        }

        private net.rptools.maptool.model.Asset lookupResource(net.rptools.lib.MD5Key key) {
            if (!resource.equals(key)) return lookup.apply(key);
            boolean edt = java.awt.EventQueue.isDispatchThread();
            if (!edt && firstRead.compareAndSet(false, true)) {
                boolean nativeRead = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().equals(net.rptools.maptool.model.library.addon.AddOnLibrary.class.getName())
                        && frame.getMethodName().startsWith("lambda$readFile")));
                System.err.printf("RESOURCE_LOOKUP native=%b edt=%b draining=%b%n", nativeRead, edt, draining);
                if (hold) {
                    NativeAdapter.event("test_native_resource_held", java.util.Map.of());
                    try {
                        if (reconnect) {
                            awaitReconnectRelease();
                        } else if (deadline) {
                            release.await();
                            observeAfterDeadline();
                        } else if (!release.await(8, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Guarded native resource gate timed out");
                        }
                    } catch (java.io.IOException | java.lang.reflect.InvocationTargetException failure) {
                        throw new IllegalStateException(failure);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }
                try {
                    if (fail) {
                        System.err.printf("RESOURCE_LOOKUP_FAILED draining=%b%n", draining);
                        throw new IllegalStateException("reviewed-resource-load-failure");
                    }
                    return lookup.apply(key);
                } finally {
                    resourceSettled = true;
                }
            }
            System.err.printf("RESOURCE_ACCESS edt=%b draining=%b scope=%b disposed=%b%n",
                    edt, draining, DetachedLibraryRegistration.inLinkedCallback(), ownerReleased);
            return lookup.apply(key);
        }

        private void awaitReconnectRelease() throws java.io.IOException, InterruptedException {
            var directory = java.nio.file.Path.of(".").toAbsolutePath().normalize();
            try (var watcher = directory.getFileSystem().newWatchService()) {
                directory.register(watcher, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
                java.nio.file.Files.writeString(directory.resolve("lookup-held"), "native resource");
                while (!java.nio.file.Files.exists(directory.resolve("release-lookup"))) {
                    if (!watcher.take().reset()) throw new java.io.IOException("Resource gate invalidated");
                }
            }
        }

        private void observeAfterDeadline() throws java.io.IOException, InterruptedException,
                java.lang.reflect.InvocationTargetException {
            // The supervisor sends these bytes only after IPC admission has closed.
            if (System.in.read() != 'p') throw new IllegalStateException("Missing deadline probe command");
            java.awt.EventQueue.invokeAndWait(() -> {
                var manager = new net.rptools.maptool.model.library.LibraryManager();
                NativeAdapter.event("test_deadline_ownership", java.util.Map.of(
                        "campaign", net.rptools.maptool.client.MapTool.getCampaign() == campaign,
                        "library", manager.getLibrary(namespace).orElse(null) == library
                                && DetachedLibraryRegistration.owns(library),
                        "context", net.rptools.maptool.client.script.javascript.JSScriptEngine
                                .ownsAddOnContext("addon:" + namespace, context)
                                && !RegistrationProbe.contextClosed(context),
                        "resolver", resolver != null && RegistrationProbe.bridge().getVariableResolver() == resolver,
                        "store", DetachedLibraryRegistration.store(library) == store
                                && store.hasPropertyNamespace("addon:", namespace).join(),
                        "assets", lookup.apply(archive) != null && lookup.apply(resource) != null,
                        "pending", draining && !resourceSettled && !ownerReleased,
                        "networkChecks", IsolatedNetworkGuard.offlineNetworkChecks(),
                        "protectedWrites", IsolatedNetworkGuard.offlineProtectedWrites()));
            });
            if (System.in.read() != 'r') throw new IllegalStateException("Missing deadline release command");
        }

        void afterDispatch(boolean closeTurn) {
            if (!armed) return;
            try {
                if (lookup == null) installLookup();
                if (store == null) return;
                if (context == null) context = RegistrationProbe.registeredContext("addon:" + namespace);
                if (closeTurn && !draining) {
                    draining = true;
                    System.err.printf(
                            "RESOURCE_DRAIN pending=%b contextOwned=%b campaignOwned=%b storeOwned=%b noFixtureWrite=%b%n",
                            firstRead.get() && !resourceSettled, context != null && !RegistrationProbe.contextClosed(context),
                            net.rptools.maptool.client.MapTool.getCampaign() == campaign,
                            store.hasPropertyNamespace("addon:", namespace).join(),
                            store.getProperty("addon:", namespace, "jsFirst").join().isUndefined());
                    release.countDown();
                }
                if (!ownerReleased && context != null && RegistrationProbe.contextClosed(context)
                        && !store.hasPropertyNamespace("addon:", namespace).join()
                        && lookup.apply(archive) == null && lookup.apply(resource) == null) {
                    ownerReleased = true;
                    System.err.printf("RESOURCE_OWNER_RELEASED campaignOwned=%b resourceSettled=%b%n",
                            net.rptools.maptool.client.MapTool.getCampaign() == campaign, resourceSettled);
                }
                if (ownerReleased && !campaignReleased && net.rptools.maptool.client.MapTool.getCampaign() == null) {
                    campaignReleased = true;
                    System.err.println("RESOURCE_CAMPAIGN_RELEASED");
                }
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot observe owned native resource", error);
            }
        }

        void removed() {
            var first = store.getProperty("addon:", namespace, "jsFirst").join();
            var init = store.getProperty("addon:", namespace, "mtsInit").join();
            var flag = store.getProperty("addon:", namespace, "internal:needsInit").join();
            System.err.printf("RESOURCE_REMOVED draining=%b needsInit=%b first=%s init=%s gcClosed=%b%n",
                    draining, flag.asBoolean(), first.isUndefined() ? "undefined" : first.asLong(),
                    init.isUndefined() ? "undefined" : init.asLong(), RegistrationProbe.contextClosed(context));
        }

        void finish() {
            long workers = Thread.getAllStackTraces().keySet().stream().filter(thread ->
                    thread.isAlive() && thread.getName().equals("campaign-library-worker")).count();
            System.err.printf("RESOURCE_EXIT settled=%b ownerReleased=%b campaignReleased=%b workers=%d%n",
                    resourceSettled, ownerReleased, campaignReleased, workers);
            if (Boolean.getBoolean("headless.test.supervisorEvidence")) {
                try {
                    java.nio.file.Files.writeString(java.nio.file.Path.of("native-exit.txt"),
                            String.format("settled=%b ownerReleased=%b campaignReleased=%b workers=%d network=%d writes=%d",
                                    resourceSettled, ownerReleased, campaignReleased, workers,
                                    IsolatedNetworkGuard.offlineNetworkChecks(), IsolatedNetworkGuard.offlineProtectedWrites()));
                } catch (java.io.IOException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }

    public static final class RegistrationProbe {
        private final String namespace = System.getProperty("headless.test.registrationNamespace",
                "org.headless.registration");
        private final String context = "addon:" + namespace;
        private final String mode;
        private final RegistrationQueue queue;
        private net.rptools.maptool.client.MapToolVariableResolver sentinel;
        private org.graalvm.polyglot.Context collision;
        private net.rptools.maptool.model.gamedata.DataStore priorStore;
        private net.rptools.maptool.model.library.addon.AddOnLibrary priorLibrary;
        private org.graalvm.polyglot.Context priorContext;
        private int registrations;
        private boolean failPartialOnce = true;

        RegistrationProbe(String mode, RegistrationQueue queue) {
            this.mode = mode;
            this.queue = queue;
            if (mode.startsWith("resource-"))
                queue.resourceDrain = new ResourceDrainProbe(mode, namespace);
        }

        @com.google.common.eventbus.Subscribe
        public void zone(net.rptools.maptool.model.zones.ZoneAdded event) throws Exception {
            if (sentinel == null) {
                sentinel = new net.rptools.maptool.client.MapToolVariableResolver(null);
                if (observeJavaScriptIsolation()) sentinel.setVariable("next", "original");
                bridge().bindLinkedResolver(sentinel);
                if (queue.resourceDrain != null) queue.resourceDrain.armed = true;
                if (partialInitProbe()) installPartialInitPredicate();
            } else if (!"repeat-hold".equals(mode) && !"first-js-failure".equals(mode)
                    && !partialInitProbe()) {
                return;
            }
            var store = new net.rptools.maptool.model.gamedata.DataStoreManager().getDefaultDataStoreForRemoteUpdate();
            if (!store.hasPropertyNamespace("fixture", "unrelated").join()) {
                store.createNamespace("fixture", "unrelated").join();
                if ("partial-first-init".equals(mode))
                    store.setLongProperty("fixture", "unrelated", "sentinel", 149).join();
            }
            if ("collision".equals(mode))
                collision = net.rptools.maptool.client.script.javascript.JSScriptEngine
                        .registerContext(context, true, true).context();
        }

        @com.google.common.eventbus.Subscribe
        public void added(net.rptools.maptool.model.library.AddOnsAddedEvent event)
                throws ReflectiveOperationException, net.rptools.parser.ParserException {
            var manager = new net.rptools.maptool.model.library.LibraryManager();
            var library = (net.rptools.maptool.model.library.addon.AddOnLibrary)
                    manager.getLibrary(namespace).orElseThrow();
            reportRetiredStore();
            var store = DetachedLibraryRegistration.store(library);
            if ("repeat-hold".equals(mode) || partialInitProbe()) {
                if (priorContext != null)
                    System.err.printf("REPLACED librarySame=%b storeSame=%b oldContextClosed=%b%n",
                            priorLibrary == library, priorStore == store, contextClosed(priorContext));
                priorContext = registeredContext(context);
                priorLibrary = library;
            }
            priorStore = store;
            var flag = store.getProperty("addon:", namespace, "internal:needsInit").join();
            System.err.printf("REGISTRATION native=%b context=%b resolver=%b flagCleared=%b%n",
                    manager.addOnLibraryExists(namespace),
                    net.rptools.maptool.client.script.javascript.JSScriptEngine.hasAddOnContext(context),
                    bridge().getVariableResolver() == sentinel, !flag.isUndefined() && !flag.asBoolean());
            reportJavaScriptIsolation();
            registrations++;
            if ("hold".equals(mode) || "resource-settlement".equals(mode)
                    || ("repeat-hold".equals(mode) && registrations == 2)) queue.arm = true;
        }

        @com.google.common.eventbus.Subscribe
        public void removed(net.rptools.maptool.model.library.AddOnsRemovedEvent event)
                throws ReflectiveOperationException, net.rptools.parser.ParserException {
            var store = new net.rptools.maptool.model.gamedata.DataStoreManager().getDefaultDataStoreForRemoteUpdate();
            System.err.printf("DISPOSAL context=%b resolver=%b unrelated=%b%n",
                    net.rptools.maptool.client.script.javascript.JSScriptEngine.hasAddOnContext(context),
                    bridge().getVariableResolver() == sentinel,
                    store.hasPropertyNamespace("fixture", "unrelated").join());
            reportJavaScriptIsolation();
            if (queue.resourceDrain != null) queue.resourceDrain.removed();
            if ("partial-first-init".equals(mode))
                System.err.printf("PARTIAL_FIRST_ISOLATION unrelatedSentinel=%d%n",
                        store.getProperty("fixture", "unrelated", "sentinel").join().asLong());
            if ("first-js-failure".equals(mode) || (partialInitProbe() && registrations == 0))
                inspectFailedRegistration();
        }

        private void inspectFailedRegistration() throws ReflectiveOperationException {
            if (priorContext != null)
                System.err.printf("FAILED_RETIRED contextClosed=%b%n", contextClosed(priorContext));
            reportRetiredStore();
            var active = DetachedLibraryRegistration.class.getDeclaredField("active");
            var contextField = DetachedLibraryRegistration.class.getDeclaredField("context");
            var storeField = DetachedLibraryRegistration.class.getDeclaredField("store");
            active.setAccessible(true);
            contextField.setAccessible(true);
            storeField.setAccessible(true);
            var owner = active.get(null);
            priorContext = (org.graalvm.polyglot.Context) contextField.get(owner);
            priorStore = (net.rptools.maptool.model.gamedata.DataStore) storeField.get(owner);
        }

        private boolean partialInitProbe() {
            return "partial-init".equals(mode) || "partial-first-init".equals(mode);
        }

        private void installPartialInitPredicate() {
            boolean firstFailure = "partial-first-init".equals(mode);
            String function = firstFailure ? "headlessTestAllowFirstInit" : "headlessTestAllowFinalInit";
            String handler = firstFailure ? "first" : "init";
            var parser = net.rptools.maptool.client.MapToolLineParser.expressionParser.getParser();
            parser.addFunction(new net.rptools.parser.function.AbstractFunction(0, 0, false, function) {
                @Override public Object childEvaluate(net.rptools.parser.Parser parser,
                        net.rptools.parser.VariableResolver resolver, String name, java.util.List<Object> args)
                        throws net.rptools.parser.ParserException {
                    var current = net.rptools.maptool.client.MapTool.getParser().getContext();
                    if (!DetachedLibraryRegistration.inLinkedCallback() || current == null
                            || !handler.equals(current.getSource().getName())
                            || !namespace.equals(current.getSource().getLocation()))
                        throw new net.rptools.parser.ParserException("Unexpected guarded partial-init predicate caller");
                    if (!failPartialOnce) return java.math.BigDecimal.ONE;
                    failPartialOnce = false;
                    priorLibrary = (net.rptools.maptool.model.library.addon.AddOnLibrary)
                            new net.rptools.maptool.model.library.LibraryManager().getLibrary(namespace).orElseThrow();
                    var store = DetachedLibraryRegistration.store(priorLibrary);
                    var firstJs = store.getProperty("addon:", namespace, "jsFirst").join();
                    var firstMts = store.getProperty("addon:", namespace, "mtsFirst").join();
                    var initJs = store.getProperty("addon:", namespace, "jsInit").join();
                    var flag = store.getProperty("addon:", namespace, "internal:needsInit").join();
                    if (firstFailure) {
                        var initMts = store.getProperty("addon:", namespace, "mtsInit").join();
                        System.err.printf(
                                "PARTIAL_FIRST_BEFORE_ASSERT jsFirst=%d mtsFirstAbsent=%b jsInitAbsent=%b "
                                + "mtsInitAbsent=%b needsInit=%b edt=%b%n",
                                firstJs.asLong(), firstMts.isUndefined(), initJs.isUndefined(),
                                initMts.isUndefined(), flag.asBoolean(), java.awt.EventQueue.isDispatchThread());
                    } else {
                        System.err.printf("PARTIAL_BEFORE_ASSERT jsFirst=%d mtsFirst=%d jsInit=%d needsInit=%b%n",
                                firstJs.asLong(), firstMts.asLong(), initJs.asLong(), flag.asBoolean());
                    }
                    queue.releaseAfter = firstFailure ? 5 : 2;
                    queue.arm = true;
                    return java.math.BigDecimal.ZERO;
                }
            });
        }

        private boolean observeJavaScriptIsolation() {
            return "org.headless.jsinit".equals(namespace) || "org.headless.jsfirstinit".equals(namespace)
                    || "org.headless.jspartialinit".equals(namespace)
                    || "org.headless.jspartialfirstinit".equals(namespace);
        }

        private void reportJavaScriptIsolation() throws net.rptools.parser.ParserException {
            if (observeJavaScriptIsolation())
                System.err.printf("JS_ISOLATION generalContext=%b resolverLeaked=%b%n",
                        net.rptools.maptool.client.script.javascript.JSScriptEngine.hasContext(context),
                        !"original".equals(sentinel.getVariable("next")));
        }

        private void reportRetiredStore() {
            if (priorStore != null)
                System.err.printf("RETIRED namespace=%b%n", priorStore.hasPropertyNamespace("addon:", namespace).join());
        }

        private static org.graalvm.polyglot.Context registeredContext(String name) throws ReflectiveOperationException {
            var contexts = net.rptools.maptool.client.script.javascript.JSScriptEngine.class
                    .getDeclaredField("addOnContexts");
            contexts.setAccessible(true);
            var registered = (net.rptools.maptool.client.script.javascript.JSContext)
                    ((java.util.Map<?, ?>) contexts.get(null)).get(name);
            return registered == null ? null : registered.context();
        }

        private static boolean contextClosed(org.graalvm.polyglot.Context context) {
            try {
                context.getBindings("js");
                return false;
            } catch (IllegalStateException closed) {
                return true;
            }
        }

        void finish() {
            reportRetiredStore();
            if (queue.resourceDrain != null) queue.resourceDrain.finish();
            if (priorContext != null)
                System.err.printf("FINAL contextClosed=%b%n", contextClosed(priorContext));
            if (collision != null) {
                System.err.printf("COLLISION originalContext=%b%n",
                        net.rptools.maptool.client.script.javascript.JSScriptEngine.hasContext(context));
                collision.close();
            }
        }

        private static net.rptools.maptool.client.functions.MacroJavaScriptBridge bridge() {
            return net.rptools.maptool.client.functions.MacroJavaScriptBridge.getInstance();
        }
    }
    /** Guarded, test-only scheduling and native parser fault injection. */
    private static final class MacroTestQueue extends java.awt.EventQueue {
        private final boolean cancel;
        private volatile java.awt.AWTEvent target;

        MacroTestQueue(boolean cancel) { this.cancel = cancel; }

        private static boolean postedBy(Class<?> type, String method) {
            return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().equals(type.getName()) && frame.getMethodName().equals(method)));
        }

        @Override public void postEvent(java.awt.AWTEvent event) {
            if (postedBy(OfflineReviewedMacro.class, "schedule")) {
                target = event;
                if (cancel) {
                    System.err.println("TEST reviewed dispatch held before EDT admission");
                    return;
                }
            }
            if (cancel && target != null && postedBy(OfflineLibraryActivation.class, "dispose")) {
                super.postEvent(target);
                target = null;
                System.err.println("TEST reviewed dispatch released after shutdown revocation");
            }
            super.postEvent(event);
        }

        @Override protected void dispatchEvent(java.awt.AWTEvent event) {
            if (cancel || event != target) {
                super.dispatchEvent(event);
                return;
            }
            target = null;
            try {
                var parser = net.rptools.maptool.client.MapTool.getParser();
                var limit = parser.getClass().getDeclaredField("maxRecursionDepth");
                limit.setAccessible(true);
                int prior = limit.getInt(parser);
                limit.setInt(parser, -1);
                try {
                    super.dispatchEvent(event);
                } finally {
                    limit.setInt(parser, prior);
                }
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Native recursion guard fault setup failed", failure);
            }
        }
    }

    private static final class PreparationQueue extends java.awt.EventQueue {
        private int preparationPosts;
        private volatile java.awt.AWTEvent held;
        private net.rptools.maptool.model.Campaign campaign;

        @Override public void postEvent(java.awt.AWTEvent event) {
            if (Thread.currentThread().getName().equals("campaign-library-worker")
                    && ++preparationPosts == 3) {
                // This is OfflineLibraryPreparation's final EDT publication, after verified native import.
                campaign = net.rptools.maptool.client.MapTool.getCampaign();
                held = event;
                NativeAdapter.event("test_preparation_held", java.util.Map.of());
                return;
            }
            super.postEvent(event);
        }

        @Override protected void dispatchEvent(java.awt.AWTEvent event) {
            super.dispatchEvent(event);
            var pending = held;
            if (pending != null && net.rptools.maptool.client.MapTool.getCampaign() != campaign) {
                held = null;
                campaign = null;
                super.postEvent(pending);
            }
        }
    }

    /** Limits fault injection and synchronization to the automatic startup's EDT turn. */
    private static final class BlankStartupProbe extends java.awt.EventQueue {
        private final String mode;
        private final Thread owner = Thread.currentThread();
        private java.awt.AWTEvent install;
        private java.awt.AWTEvent roster;
        private boolean armed = true;
        private boolean rosterArmed = true;
        private net.rptools.maptool.client.MapToolClient client;
        private net.rptools.maptool.server.MapToolServer server;

        BlankStartupProbe(String mode) { this.mode = mode; }

        @Override public synchronized void postEvent(java.awt.AWTEvent event) {
            if (armed && "application-bootstrap".equals(Thread.currentThread().getName())) {
                armed = false;
                install = event;
            }
            if (rosterArmed && "DirectConnection.ReceiveThread".equals(Thread.currentThread().getName())) {
                rosterArmed = false;
                roster = event;
            }
            super.postEvent(event);
        }

        @Override protected void dispatchEvent(java.awt.AWTEvent event) {
            boolean startupTurn;
            boolean rosterTurn;
            synchronized (this) {
                startupTurn = install == event;
                if (startupTurn) install = null;
                rosterTurn = roster == event;
                if (rosterTurn) roster = null;
            }
            if (rosterTurn) {
                client = net.rptools.maptool.client.MapTool.getClient();
                server = net.rptools.maptool.client.MapTool.getServer();
                if (mode.startsWith("hold-roster")) holdStartup("test_blank_roster_held");
                if ("hold-roster-abrupt".equals(mode)) Runtime.getRuntime().halt(17);
                if ("disconnect".equals(mode)) client.getConnection().close();
                if ("roster-failure".equals(mode) || "hold-roster-failure".equals(mode)) rejectRoster();
            }
            if (startupTurn && ("hold".equals(mode) || "interrupt".equals(mode)))
                holdStartup("test_blank_install_held");
            if (startupTurn && "installation-failure".equals(mode)) {
                try {
                    var field = NativeSelection.class.getDeclaredField("models");
                    field.setAccessible(true);
                    field.set(NativeAdapter.selection,
                            new java.util.IdentityHashMap<net.rptools.maptool.model.Zone, Object>() {
                        private boolean first = true;

                        @Override public void clear() {
                            if (first) {
                                first = false;
                                if (net.rptools.maptool.client.MapTool.getCampaign() == null)
                                    throw new AssertionError("Expected partially installed native campaign");
                                System.err.println("TEST blank install fault after native campaign assignment");
                                throw new IllegalStateException("fixture install failure");
                            }
                            super.clear();
                        }
                    });
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }
            super.dispatchEvent(event);
        }

        private void rejectRoster() {
            try {
                var list = net.rptools.maptool.client.MapToolClient.class.getDeclaredField("playerList");
                list.setAccessible(true);
                list.set(client, new java.util.ArrayList<net.rptools.maptool.model.player.Player>() {
                    @Override public boolean add(net.rptools.maptool.model.player.Player player) {
                        throw new IllegalStateException("fixture rejected roster application");
                    }
                });
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }

        void reportDisposal() {
            boolean closed = client == null || (client.getState() == net.rptools.maptool.client.MapToolClient.State.Closed
                    && !client.getConnection().isAlive());
            boolean stopped = server == null || server.getState() == net.rptools.maptool.server.MapToolServer.State.Stopped;
            System.err.printf("PERSONAL clientReleased=%b serverReleased=%b directClosed=%b referencesCleared=%b%n",
                    closed, stopped, client == null || !client.getConnection().isAlive(),
                    net.rptools.maptool.client.MapTool.getClient() == null
                            && net.rptools.maptool.client.MapTool.getServer() == null);
        }

        private void holdStartup(String event) {
            var root = java.nio.file.Path.of(System.getProperty("isolated.root"));
            try (var watcher = root.getFileSystem().newWatchService()) {
                root.register(watcher, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
                NativeAdapter.event(event, java.util.Map.of());
                if ("interrupt".equals(mode)) owner.interrupt();
                while (!java.nio.file.Files.exists(root.resolve("release-startup"))) {
                    var key = watcher.poll(15, java.util.concurrent.TimeUnit.SECONDS);
                    if (key == null) throw new IllegalStateException("Startup fixture did not release native work");
                    key.pollEvents();
                    key.reset();
                }
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }

        void afterAssetProvisioning(net.rptools.lib.MD5Key key) {
            if ("factory-failure".equals(mode)) {
                net.rptools.maptool.client.AppPreferences.defaultGridType.set("fixture-invalid-grid");
                System.err.println("TEST installed invalid grid preference for native blank factory");
            } else {
                holdStartup("test_blank_preparation_held");
            }
        }

        @com.google.common.eventbus.Subscribe
        public void zoneAdded(net.rptools.maptool.model.zones.ZoneAdded event) {
            var zone = event.zone();
            var paint = (net.rptools.maptool.model.drawing.DrawableTexturePaint) zone.getBackgroundPaint();
            NativeAdapter.event("test_blank_native_map", java.util.Map.of(
                    "zoneId", zone.getId().toString(), "assetKey", paint.getAssetId().toString(),
                    "initiativeCount", zone.getInitiativeList().getSize(), "edt", isDispatchThread(),
                    "nativeSelection", NativeContext.currentZone() == zone, "windows", java.awt.Window.getWindows().length));
        }

        @com.google.common.eventbus.Subscribe
        public void tokensAdded(net.rptools.maptool.model.zones.TokensAdded event) {
            NativeAdapter.event("test_blank_tokens_added", java.util.Map.of(
                    "zoneId", event.zone().getId().toString(), "tokenCount", event.tokens().size()));
            if ("server-construction-failure".equals(mode)) {
                // Fail the native copy while keeping the installed model disposable.
                net.rptools.maptool.client.MapTool.getCampaign().setGmMacroButtonPropertiesArray(
                        new java.util.ArrayList<net.rptools.maptool.model.MacroButtonProperties>() {
                    @Override public Object[] toArray() {
                        throw new IllegalStateException("fixture rejected server campaign copy");
                    }
                });
            }
            if ("replacement".equals(mode) && client != null) {
                // Deliver a native frame from the retired client after the new model is installed.
                NativeEvents.enqueue(client, net.rptools.maptool.server.proto.Message.newBuilder()
                        .setPlayerConnectedMsg(net.rptools.maptool.server.proto.PlayerConnectedMsg.newBuilder()
                                .setPlayer(client.getPlayer().toDto()))
                        .build());
            }
        }

        @com.google.common.eventbus.Subscribe
        public void playerStatus(net.rptools.maptool.client.events.PlayerStatusChanged event) {
            var active = net.rptools.maptool.client.MapTool.getPlayer();
            if (event.player() != active) return;
            var current = net.rptools.maptool.client.MapTool.getClient();
            var localServer = net.rptools.maptool.client.MapTool.getServer();
            var rosterPlayer = current.getPlayerList().getFirst();
            NativeAdapter.event("test_blank_player_zone", java.util.Map.of(
                    "zoneId", active.getZoneId().toString(), "loaded", active.getLoaded(),
                    "rosterMatches", active.getZoneId().equals(rosterPlayer.getZoneId())
                            && active.getLoaded() == rosterPlayer.getLoaded() && rosterPlayer.isGM(),
                    "nativeAdoption", localServer.isPlayerConnected(active.getName())
                            && localServer.getPlayerDatabase() instanceof
                                    net.rptools.maptool.model.player.PersonalServerPlayerDatabase database
                            && database.getPlayer() == active,
                    "personalPort", localServer.getPort(),
                    "commandAvailable", net.rptools.maptool.client.MapTool.serverCommand() != null
                            && net.rptools.maptool.client.MapTool.getParser() != null
                            && !net.rptools.maptool.client.macro.MacroManager.getRegisteredMacros().isEmpty(),
                    "sharedCampaignId", current.getCampaign().getId().equals(localServer.getCampaign().getId()),
                    "serverZoneExists", localServer.getCampaign().getZone(active.getZoneId()) != null,
                    "connected", current.getConnection().isAlive()
                            && current.getState() == net.rptools.maptool.client.MapToolClient.State.Connected));
        }

        @com.google.common.eventbus.Subscribe
        public void zoneLoading(net.rptools.maptool.client.events.ZoneLoading event) {
            reportZone("test_blank_zone_loading", event.zone());
        }

        @com.google.common.eventbus.Subscribe
        public void zoneActivated(net.rptools.maptool.client.events.ZoneActivated event) throws ReflectiveOperationException {
            var zone = event.zone();
            reportZone("test_blank_zone_activated", zone);
            if ("missing-map-asset".equals(mode)) {
                zone.setMapAsset(new net.rptools.lib.MD5Key("112233445566778899aabbccddeeff00"));
            } else if ("hold-map-load".equals(mode) || "reload".equals(mode)) {
                var paint = (net.rptools.maptool.model.drawing.DrawableTexturePaint) zone.getBackgroundPaint();
                var id = paint.getAssetId();
                var imageManager = net.rptools.maptool.util.ImageManager.class;
                var backup = imageManager.getDeclaredField("backupImageMap");
                backup.setAccessible(true);
                ((java.util.Map<?, ?>) backup.get(null)).remove(id);
                net.rptools.maptool.util.ImageManager.flushImage(id);
                // The native loader calls this observer under the image mutex. The production
                // waiter cannot reacquire that mutex and declare completion until we release it.
                net.rptools.maptool.util.ImageManager.addObservers(id, (image, flags, x, y, w, h) -> {
                    holdStartup("test_blank_image_completion_held");
                    return false;
                });
            }
        }

        @com.google.common.eventbus.Subscribe
        public void zoneLoaded(net.rptools.maptool.client.events.ZoneLoaded event) throws Exception {
            var zone = event.zone();
            var image = net.rptools.maptool.util.ImageManager.getImage(
                    ((net.rptools.maptool.model.drawing.DrawableTexturePaint) zone.getBackgroundPaint()).getAssetId());
            NativeAdapter.event("test_blank_zone_loaded", java.util.Map.of(
                    "zoneId", zone.getId().toString(), "selected", NativeContext.currentZone() == zone,
                    "decoded", image != null && image != net.rptools.maptool.util.ImageManager.BROKEN_IMAGE
                            && image != net.rptools.maptool.util.ImageManager.TRANSFERING_IMAGE, "edt", isDispatchThread(),
                    "mapTargets", new net.rptools.maptool.model.library.LibraryManager().getLegacyEventTargets("onChangeMap")
                            .get(5, java.util.concurrent.TimeUnit.SECONDS).size(),
                    "campaignTokens", net.rptools.maptool.client.MapTool.getCampaign().getZones().stream()
                            .mapToInt(map -> map.getAllTokens().size()).sum()));
        }

        private void reportZone(String event, net.rptools.maptool.model.Zone zone) {
            NativeAdapter.event(event, java.util.Map.of("zoneId", zone.getId().toString(),
                    "selected", NativeContext.currentZone() == zone, "edt", isDispatchThread(),
                    "hasPlayer", net.rptools.maptool.client.MapTool.getClient() != null));
        }
    }

    private static final class PlayerZoneProbe {
        private final java.util.concurrent.CompletableFuture<net.rptools.maptool.model.player.Player> roster =
                new java.util.concurrent.CompletableFuture<>();
        private final java.util.List<Boolean> loaded = new java.util.ArrayList<>();

        static void failBeforeAdoption(java.io.PrintStream output) throws Exception {
            var data = OfflineBootstrap.requireEmptyDataDirectory();
            try (var logging = OfflineBootstrap.initialize()) {
                var campaign = OfflineBootstrap.createCampaign(data);
                java.awt.EventQueue.invokeAndWait(() -> {
                    var expected = new IllegalStateException("fixture interrupted local connection adoption");
                    var captured = new java.util.concurrent.atomic.AtomicReference<
                            net.rptools.clientserver.simple.connection.DirectConnection.Pair>();
                    var client = new java.util.concurrent.atomic.AtomicReference<net.rptools.maptool.client.MapToolClient>();
                    var server = new java.util.concurrent.atomic.AtomicReference<net.rptools.maptool.server.MapToolServer>();
                    try {
                        net.rptools.maptool.client.MapTool.startHeadlessPersonalServer(campaign, direct -> {
                            captured.set(direct);
                            client.set(net.rptools.maptool.client.MapTool.getClient());
                            server.set(net.rptools.maptool.client.MapTool.getServer());
                            if (client.get().getState() != net.rptools.maptool.client.MapToolClient.State.Connected
                                    || server.get().getState() != net.rptools.maptool.server.MapToolServer.State.Started
                                    || server.get().isPlayerConnected(client.get().getPlayer().getName()))
                                throw new AssertionError("Expected started native resources before local adoption");
                            throw expected;
                        });
                        throw new AssertionError("Expected the native startup failure");
                    } catch (Exception failure) {
                        if (failure != expected || failure.getSuppressed().length != 0
                                || captured.get().clientSide().isAlive() || captured.get().serverSide().isAlive()
                                || client.get().getState() != net.rptools.maptool.client.MapToolClient.State.Closed
                                || server.get().getState() != net.rptools.maptool.server.MapToolServer.State.Stopped
                                || net.rptools.maptool.client.MapTool.getClient() != null
                                || net.rptools.maptool.client.MapTool.getServer() != null)
                            throw new AssertionError("Partial native session survived startup failure", failure);
                    }
                });
                output.println(new com.google.gson.Gson().toJson(
                        java.util.Map.of("event", "test_native_pre_adoption_cleanup")));
            }
        }

        @com.google.common.eventbus.Subscribe
        public void playerConnected(net.rptools.maptool.client.events.PlayerConnected notice) {
            if (notice.isLocal()) roster.complete(notice.player());
        }

        @com.google.common.eventbus.Subscribe
        public void playerStatus(net.rptools.maptool.client.events.PlayerStatusChanged notice) {
            var active = net.rptools.maptool.client.MapTool.getPlayer();
            if (notice.player() != active) return;
            var localRoster = roster.join();
            if (!active.getZoneId().equals(localRoster.getZoneId()) || active.getLoaded() != localRoster.getLoaded())
                throw new AssertionError("Native local and roster map-load state differ");
            loaded.add(active.getLoaded());
        }

        void run(java.io.PrintStream output) throws Exception {
            var data = OfflineBootstrap.requireEmptyDataDirectory();
            try (var logging = OfflineBootstrap.initialize()) {
                var campaign = OfflineBootstrap.createCampaign(data);
                var zone = campaign.getZones().getFirst();
                var bus = new net.rptools.maptool.events.MapToolEventBus().getMainEventBus();
                bus.register(this);
                try {
                    var launch = new java.util.concurrent.FutureTask<>(() -> {
                        net.rptools.maptool.client.MapTool.startPersonalServer(campaign);
                        return new net.rptools.maptool.model.player.PlayerZoneListener();
                    });
                    java.awt.EventQueue.invokeLater(launch);
                    var listener = launch.get(5, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                        if (!roster.get(5, java.util.concurrent.TimeUnit.SECONDS).isGM())
                            throw new AssertionError("Expected the native local GM");
                        // Wait for the native server to process each direct message before posting
                        // the next transition. The server and client share the LocalPlayer object.
                        var received = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
                        var field = net.rptools.maptool.server.MapToolServer.class.getDeclaredField("router");
                        field.setAccessible(true);
                        var router = (net.rptools.clientserver.simple.server.Router)
                                field.get(net.rptools.maptool.client.MapTool.getServer());
                        var direct = router.getConnection("local-server");
                        net.rptools.clientserver.simple.MessageHandler observe = (id, bytes) -> {
                            try {
                                var message = net.rptools.maptool.server.proto.Message.parseFrom(bytes);
                                if (message.hasUpdatePlayerStatusMsg()) {
                                    var update = message.getUpdatePlayerStatusMsg();
                                    if (!update.getZoneGuid().equals(zone.getId().toString()))
                                        throw new AssertionError("Native status message selected the wrong map");
                                    received.add(update.getLoaded());
                                }
                            } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
                                throw new IllegalStateException(failure);
                            }
                        };
                        direct.addMessageHandler(observe);
                        try {
                            java.awt.EventQueue.invokeAndWait(() -> bus.post(new net.rptools.maptool.client.events.ZoneLoading(zone)));
                            if (!Boolean.FALSE.equals(received.poll(5, java.util.concurrent.TimeUnit.SECONDS)))
                                throw new AssertionError("Native server did not receive the loading transition");
                            java.awt.EventQueue.invokeAndWait(() -> bus.post(new net.rptools.maptool.client.events.ZoneLoaded(zone)));
                            if (!Boolean.TRUE.equals(received.poll(5, java.util.concurrent.TimeUnit.SECONDS)))
                                throw new AssertionError("Native server did not receive the loaded transition");
                            java.awt.EventQueue.invokeAndWait(() -> {
                                var player = net.rptools.maptool.client.MapTool.getPlayer();
                                if (!loaded.equals(java.util.List.of(false, true)) || !player.getZoneId().equals(zone.getId())
                                        || java.awt.Window.getWindows().length != 0)
                                    throw new AssertionError("Native GM did not transition from loading to loaded");
                            });
                        } finally {
                            direct.removeMessageHandler(observe);
                        }
                    } finally {
                        bus.unregister(listener);
                    }
                } finally {
                    java.awt.EventQueue.invokeAndWait(() -> {
                        if (net.rptools.maptool.client.MapTool.isPersonalServer())
                            net.rptools.maptool.client.MapTool.closeHeadlessPersonalServer();
                    });
                    bus.unregister(this);
                }
                output.println(new com.google.gson.Gson().toJson(java.util.Map.of(
                        "event", "test_native_player_transitions", "loaded", loaded, "modelZone", zone.getId().toString(),
                        "released", net.rptools.maptool.client.MapTool.getClient() == null
                                && net.rptools.maptool.client.MapTool.getServer() == null)));
            }
        }
    }

    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        if (Boolean.getBoolean("headless.test.holdPreparation"))
            java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().push(new PreparationQueue());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            IsolatedNetworkGuard.reportFirstOfflineNetworkCheck(System.err);
            IsolatedNetworkGuard.reportProtectedWrites(System.err);
            System.err.printf("GUARD networkChecks=%d protectedWrites=%d%n",
                    IsolatedNetworkGuard.offlineNetworkChecks(),
                    IsolatedNetworkGuard.offlineProtectedWrites());
        }));
        if (Boolean.getBoolean("headless.test.inspectPreparedLibrary")) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    var data = new net.rptools.maptool.model.gamedata.DataStoreManager()
                            .toDto().get(5, java.util.concurrent.TimeUnit.SECONDS);
                    var archive = new net.rptools.lib.MD5Key("7e082385d9de6358d65128705e39244b");
                    var macro = new net.rptools.lib.MD5Key("[r: \\"headless-preparation-marker\\"]\\n"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    System.err.printf("LIBRARY datastore=%d archiveGlobal=%b macroGlobal=%b%n", data.getDataCount(),
                            net.rptools.maptool.model.AssetManager.hasAssetInMemory(archive),
                            net.rptools.maptool.model.AssetManager.hasAssetInMemory(macro));
                } catch (Exception failure) {
                    failure.printStackTrace(System.err);
                }
            }));
        }
        String scoped = System.getProperty("headless.test.scopedAsset");
        if (scoped != null) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                var archive = new net.rptools.lib.MD5Key(scoped);
                var manager = new net.rptools.maptool.model.library.LibraryManager();
                System.err.printf("SCOPED archiveGlobal=%b addOnRegistered=%b%n",
                        net.rptools.maptool.model.AssetManager.hasAssetInMemory(archive),
                        manager.addOnLibraryExists(System.getProperty("headless.test.registrationNamespace",
                                "org.headless.campaign")));
            }));
        }
        String registrationProbe = System.getProperty("headless.test.registration");
        if (registrationProbe != null) {
            var queue = new RegistrationQueue();
            java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().push(queue);
            var probe = new RegistrationProbe(registrationProbe, queue);
            new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(probe);
            Runtime.getRuntime().addShutdownHook(new Thread(probe::finish));
        }
        String macroFault = System.getProperty("headless.test.macroFault");
        if (macroFault != null)
            java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().push(new MacroTestQueue("cancel".equals(macroFault)));
        String blankProbe = System.getProperty("headless.test.blankStartup");
        if ("player-transitions".equals(blankProbe) || "pre-adoption-failure".equals(blankProbe)) {
            var output = System.out;
            System.setOut(System.err);
            try {
                if ("pre-adoption-failure".equals(blankProbe))
                    PlayerZoneProbe.failBeforeAdoption(output);
                else
                    new PlayerZoneProbe().run(output);
                System.exit(0);
            } catch (Exception | AssertionError failure) {
                failure.printStackTrace(System.err);
                System.exit(1);
            }
            return;
        }
        if (blankProbe != null) {
            var probe = new BlankStartupProbe(blankProbe);
            java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().push(probe);
            new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(probe);
            if ("factory-failure".equals(blankProbe) || "hold-preparation".equals(blankProbe)) {
                var grass = new net.rptools.lib.MD5Key("c93660c09e3d3f9aff04df49a6c594b4");
                // Attach after application services have initialized so the probe cannot prime
                // AssetManager or create directories before the fresh-directory check.
                System.setOut(new java.io.PrintStream(System.out, true, java.nio.charset.StandardCharsets.UTF_8) {
                    private boolean attached;

                    @Override public void write(byte[] bytes, int offset, int length) {
                        var json = new String(bytes, offset, length, java.nio.charset.StandardCharsets.UTF_8);
                        if (!attached && json.contains("campaignState") && json.contains("Creating")) {
                            attached = true;
                            net.rptools.maptool.model.AssetManager.addAssetListener(grass, probe::afterAssetProvisioning);
                        }
                        super.write(bytes, offset, length);
                    }
                });
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                probe.reportDisposal();
                System.err.printf("BLANK campaignReleased=%b currentMapReleased=%b%n",
                        net.rptools.maptool.client.MapTool.getCampaign() == null, NativeContext.currentZone() == null);
            }));
        }
        NativeAdapter.main(args);
    }
}
"""


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def isolated_env(stage, java):
    windows = Path(os.environ["SystemRoot"])
    return {
        "SystemRoot": str(windows), "WINDIR": str(windows),
        "PATH": os.pathsep.join(str(path) for path in (java / "bin", windows / "System32", windows)),
        **{key: str(stage / directory) for key, directory in (
            ("TMP", "tmp"), ("TEMP", "tmp"), ("USERPROFILE", "home"),
            ("APPDATA", "home"), ("LOCALAPPDATA", "home"), ("HOME", "home"))},
    }


class Protocol:
    def __init__(self, child):
        self.child = child
        self.lines = Queue()
        self.observed = []
        self.reader = Thread(target=self.read_lines, daemon=True)
        self.reader.start()

    def read_lines(self):
        for line in self.child.stdout:
            self.observed.append(line)
            self.lines.put(line)
        self.lines.put(None)

    def next(self):
        line = self.lines.get(timeout=40)
        assert line is not None, "Unexpected end of protocol output"
        return json.loads(line)

    def send(self, request_id, operation, **parameters):
        self.child.stdin.write(json.dumps(dict(id=request_id, operation=operation, parameters=parameters)) + "\n")
        self.child.stdin.flush()

    def request(self, request_id, operation, **parameters):
        self.send(request_id, operation, **parameters)
        result = self.next()
        assert result["id"] == request_id, result
        return result


def library_cases(session, ready, mode, fixture):
    assert digest(fixture).upper() == LIBRARY_SHA

    def startup(path):
        return mode + ["--library-input", str(path), "--library-sha256", LIBRARY_SHA,
                       "--library-namespace", LIBRARY_NAMESPACE, "--library-version", "1.0.0"]

    def identity(campaign):
        return dict(campaignId=campaign["id"], sha256=LIBRARY_SHA, namespace=LIBRARY_NAMESPACE, version="1.0.0")

    def result(protocol, request_id, operation, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is True, response
        return response["result"]

    def reject(protocol, request_id, operation, code, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is False and response["error"]["code"] == code, response

    def shutdown(protocol):
        assert result(protocol, "shutdown", "shutdown") == {"accepted": True}

    def only_offline_events(protocol):
        assert [m["event"] for m in map(json.loads, protocol.observed) if "event" in m] == [
            "campaign_initialized", "ready"]

    with session("no-library-authorization", mode, inspect_library=True) as (protocol, _):
        campaign, status = ready(protocol)
        assert campaign["name"] == "Default" and campaign["mapCount"] == 1
        assert result(protocol, "status", "get_status") == status
        assert result(protocol, "empty", "list_prepared_libraries") == []
        reject(protocol, "unauthorized", "prepare_library", "library_not_authorized", **identity(campaign))
        shutdown(protocol)
    only_offline_events(protocol)

    for name, args in {
        "incomplete-authorization": mode + ["--library-input", str(fixture)],
        "invalid-local-path": startup(fixture.with_name("invalid|archive.mtlib")),
        "remote-authorization": startup("https://example.invalid/reviewed.mtlib"),
        "file-uri-authorization": startup(fixture.as_uri()),
        "connected-rejects-library-options": startup(fixture)[2:],
    }.items():
        with session(name, args, expected_exit=1) as (protocol, _):
            assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)
        assert len(protocol.observed) == 1

    with session("prepare-and-inspect", startup(fixture), inspect_library=True, expect_release=True) as (protocol, stage):
        campaign, status = ready(protocol)
        reviewed = identity(campaign)
        maps = result(protocol, "maps-before", "list_maps")
        grass, = maps
        assert grass["name"] == "Grasslands" and grass["tokenCount"] == 0 and grass["id"]
        assert result(protocol, "tokens-before", "list_tokens", mapId=grass["id"]) == []
        assert result(protocol, "list-before", "list_prepared_libraries") == []
        reject(protocol, "get-before", "get_prepared_library", "library_not_prepared", **reviewed)
        for name, changes in {
            "sha": {"sha256": "0" * 64}, "campaign": {"campaignId": "0" * 32},
            "version": {"version": "2.0.0"}, "namespace": {"namespace": "org.headless.other"},
        }.items():
            reject(protocol, "wrong-" + name, "prepare_library", "library_not_authorized", **(reviewed | changes))
        for key, value in {"path": str(fixture), "url": "https://example.invalid/reviewed.mtlib"}.items():
            reject(protocol, key, "prepare_library", "invalid_request", **(reviewed | {key: value}))
        assert result(protocol, "still-empty", "list_prepared_libraries") == []

        prepared = result(protocol, "prepare", "prepare_library", **reviewed)
        assert prepared == dict(**reviewed, state="prepared", prepared=True, registered=False, initialized=False,
                                name="Headless preparation fixture", assetKey=LIBRARY_ASSET, storedMacros=["probe"])
        assert result(protocol, "list-after", "list_prepared_libraries") == [prepared]
        assert result(protocol, "get-after", "get_prepared_library", **reviewed) == prepared
        assert result(protocol, "reuse", "prepare_library", **reviewed) == prepared
        reject(protocol, "conflict", "prepare_library", "library_not_authorized", **(reviewed | {"version": "2.0.0"}))
        reject(protocol, "other-get", "get_prepared_library", "library_not_authorized",
               **(reviewed | {"namespace": "org.headless.other"}))
        for operation in ("register_library", "import_add_on_library", "initialize_framework",
                          "execute_macro", "execute_javascript", "set_game_data", "save_campaign", "advance_initiative"):
            reject(protocol, operation, operation, "unsupported_operation")
        assert result(protocol, "status-after", "get_status") == status
        assert result(protocol, "campaign-after", "get_campaign_info") == campaign
        assert result(protocol, "maps-after", "list_maps") == maps
        assert result(protocol, "tokens-after", "list_tokens", mapId=grass["id"]) == []
        assert not list((stage / "data").glob("offline-library-*"))
        shutdown(protocol)
    only_offline_events(protocol)

    with tempfile.TemporaryDirectory(prefix="headless-mismatched-library-") as input_dir:
        altered = Path(input_dir) / "altered.mtlib"
        altered.write_bytes(fixture.read_bytes() + b"changed")
        with session("changed-archive", startup(altered), inspect_library=True) as (protocol, stage):
            campaign, _ = ready(protocol)
            reject(protocol, "changed", "prepare_library", "preparation_failed", **identity(campaign))
            assert result(protocol, "not-published", "list_prepared_libraries") == []
            assert not list((stage / "data").glob("offline-library-*"))
            shutdown(protocol)
    assert not altered.exists()

    with session("shutdown-with-pending-preparation", startup(fixture), inspect_library=True) as (protocol, _):
        campaign, _ = ready(protocol)
        for request_id, op, params in (("queued", "prepare_library", identity(campaign)), ("stop", "shutdown", {})):
            protocol.child.stdin.write(json.dumps(dict(id=request_id, operation=op, parameters=params)) + "\n")
        protocol.child.stdin.flush()
        response = protocol.next()
        if response["id"] == "queued":
            assert response["success"] is True, response
            response = protocol.next()
        assert response == dict(id="stop", success=True, result={"accepted": True})
    assert json.loads(protocol.observed[-1])["id"] == "stop"
    only_offline_events(protocol)
    assert digest(fixture).upper() == LIBRARY_SHA


def activation_cases(session, ready, mode, fixture, success_only=False):
    sha = "1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40"
    asset = "61c47033f8061a6507529515d5eeac7c"
    namespace = "org.headless.activation"
    assert digest(fixture).upper() == sha
    assert hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest() == asset
    args = ["--library-input", str(fixture), "--library-sha256", sha,
            "--library-namespace", namespace, "--library-version", "1.0.0"]
    activation = "activate_prepared_library"

    def respond(protocol, request_id, operation, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is True, response
        return response["result"]

    def reject(protocol, request_id, operation, code, **parameters):
        response = protocol.request(request_id, operation, **parameters)
        assert response["success"] is False and response["error"]["code"] == code, response

    def identity(campaign):
        return dict(campaignId=campaign["id"], sha256=sha, namespace=namespace, version="1.0.0")

    def shutdown(protocol):
        assert respond(protocol, "shutdown", "shutdown") == {"accepted": True}

    def disposal(protocol):
        event = protocol.next()
        assert event["event"] == "library_disposal" and event["version"] == 1
        result = event["data"]
        assert result["state"] == "disposed" and not result["prepared"] and not result["registered"], result
        return result

    if not success_only:
        with session("activation-without-approval", mode + args, expect_release=True) as (protocol, _):
            campaign, ready_state = ready(protocol)
            base = identity(campaign)
            target = base | dict(assetKey=asset)
            reject(protocol, "before-preparation", "get_library_status", "library_not_prepared", **target)
            prepared = respond(protocol, "prepare", "prepare_library", **base)
            assert prepared["assetKey"] == asset and prepared["state"] == "prepared"
            reject(protocol, "missing-approval", activation, "activation_not_authorized", **target)
            reject(protocol, "no-trusted-grant", activation, "activation_not_authorized",
                   **target, approval=secrets.token_hex(32))
            assert respond(protocol, "readiness", "get_status") == ready_state
            shutdown(protocol)

    approval = secrets.token_hex(32)
    trusted = ["--library-activation-asset-key", asset]
    env = {"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": approval}
    if not success_only:
        with session("connected-rejects-activation-options", args + trusted, expected_exit=1,
                     extra_env=env) as (protocol, _):
            assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)

    with session("activation-success", mode + args + trusted, extra_env=env, expect_release=True) as (protocol, _):
        campaign, ready_state = ready(protocol)
        base = identity(campaign)
        target = base | dict(assetKey=asset)
        maps = respond(protocol, "maps-before", "list_maps")
        assert len(maps) == 1 and maps[0]["tokenCount"] == 0
        respond(protocol, "prepare", "prepare_library", **base)
        assert respond(protocol, "prepared-status", "get_library_status", **target)["state"] == "prepared"
        reject(protocol, "wrong-token", activation, "activation_not_authorized", **target, approval=secrets.token_hex(32))
        reject(protocol, "wrong-campaign", activation, "library_not_authorized",
               **(target | {"campaignId": "0"*32}), approval=approval)
        reject(protocol, "wrong-version", activation, "library_not_authorized",
               **(target | {"version": "2.0.0"}), approval=approval)
        reject(protocol, "wrong-asset", activation, "library_not_authorized",
               **(target | {"assetKey": "0"*32}), approval=approval)
        reject(protocol, "path-in-activation", activation, "invalid_request", **target, approval=approval, path=str(fixture))

        protocol.send("activate", activation, **target, approval=approval)
        interim = respond(protocol, "initializing-status", "get_library_status", **target)
        assert interim["state"] in {"activating", "registered", "initializing"} and not interim["initialized"], interim
        assert respond(protocol, "offline-readiness", "get_status") == ready_state
        completed = protocol.next()
        assert completed["id"] == "activate" and completed["success"] is True, completed
        assert completed["result"]["state"] == "initialized" and completed["result"]["initialized"], completed
        assert completed["result"]["registered"] and completed["result"]["activationOutcome"] == "initialized"
        assert respond(protocol, "initialized-status", "get_library_status", **target) == completed["result"]
        assert respond(protocol, "get-prepared", "get_prepared_library", **base)["initialized"]
        reject(protocol, "duplicate", activation, "activation_consumed", **target, approval=approval)
        reject(protocol, "no-macro", "execute_macro", "unsupported_operation")
        assert respond(protocol, "campaign-after", "get_campaign_info") == campaign
        assert respond(protocol, "maps-after", "list_maps") == maps
        assert respond(protocol, "tokens-after", "list_tokens", mapId=maps[0]["id"]) == []
        shutdown(protocol)
        assert disposal(protocol)["activationOutcome"] == "initialized"

    if not success_only:
        approval = secrets.token_hex(32)
        with session("activation-pipelined-shutdown", mode + args + trusted,
                     extra_env={"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": approval}, expect_release=True) as (protocol, _):
            campaign, _ = ready(protocol)
            base = identity(campaign)
            respond(protocol, "prepare", "prepare_library", **base)
            protocol.send("activate", activation, **base, assetKey=asset, approval=approval)
            shutdown(protocol)
            final = disposal(protocol)
            assert final["activationOutcome"] == "cancelled" and not final["initialized"], final
    assert digest(fixture).upper() == sha



def reviewed_macro_cases(session, ready, mode, evidence, existing_fixture=None):
    import zipfile

    digest = "4802B73D1F065D24AD417A1E2C2789D1F6E9CAFD4B79F088BD9A2F001F06E0F7"
    asset = "68e5270a56dab9e3dca2079d3ddb39d3"
    fixture = existing_fixture or evidence / "reviewed-calculation.mtlib"
    if existing_fixture is None:
        with zipfile.ZipFile(fixture, "x") as archive:
            for name, content in (
                ("library.json", '{"name":"Headless reviewed calculation","namespace":"org.headless.calculate",'
                                 '"version":"1.0.0","allowsUriAccess":false}\n'),
                ("library/mtscript/public/CalculateDouble.mts", "[h: return(0, arg(0) * 2)]\n"),
            ):
                entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, content)
    assert hashlib.sha256(fixture.read_bytes()).hexdigest().upper() == digest
    assert hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest() == asset

    activation = "activate_prepared_library"
    execute = "execute_reviewed_macro"
    uri = ["--library-input", str(fixture), "--library-sha256", digest,
           "--library-namespace", "org.headless.calculate", "--library-version", "1.0.0",
           "--library-activation-asset-key", asset]

    def ok(peer, tag, operation, **fields):
        result = peer.request(tag, operation, **fields)
        assert result["success"], result
        return result["result"]

    def reject(peer, tag, code, fields):
        result = peer.request(tag, execute, **fields)
        assert not result["success"] and result["error"]["code"] == code, result

    cases = [(7, "macro-seven")]
    if existing_fixture is None:
        cases += [(-1000, "macro-boundary"), (7, "macro-no-grant")]
    for n, name in cases:
        grant = secrets.token_hex(32)
        activation_grant = secrets.token_hex(32)
        env = {"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": activation_grant}
        if name != "macro-no-grant":
            env["MAPTOOL_OFFLINE_MACRO_APPROVAL"] = grant
        with session(name, mode + uri, extra_env=env, expect_release=True) as (peer, _):
            campaign, readiness = ready(peer)
            base = dict(campaignId=campaign["id"], sha256=digest, namespace="org.headless.calculate", version="1.0.0")
            prepared = ok(peer, "prepare", "prepare_library", **base)
            assert prepared["storedMacros"] == ["CalculateDouble"] and not prepared["initialized"], prepared
            target = base | dict(assetKey=asset)
            initialized = ok(peer, "activate", activation, **target, approval=activation_grant)
            assert initialized["initialized"] and initialized["registered"], initialized
            before = ok(peer, "before", "get_campaign_info")
            initial = ok(peer, "initial", "get_reviewed_macro_status")
            fields = target | dict(sessionId=initial["sessionId"], macro="CalculateDouble", argument=n, approval=grant)
            if name == "macro-no-grant":
                reject(peer, "no-grant", "macro_not_authorized", fields)
            else:
                if n == 7:
                    for key, value, code in (
                        ("argument", "7", "invalid_macro_argument"),
                        ("argument", 1001, "invalid_macro_argument"),
                        ("sessionId", "other", "macro_identity_mismatch"),
                        ("campaignId", "other", "macro_identity_mismatch"),
                        ("sha256", "0" * 64, "macro_identity_mismatch"),
                        ("assetKey", "0" * 32, "macro_identity_mismatch"),
                        ("macro", "other", "macro_identity_mismatch"),
                        ("approval", activation_grant, "macro_not_authorized"),
                    ):
                        reject(peer, "invalid-" + key + str(value == 1001), code, fields | {key: value})
                    reject(peer, "missing-arg", "invalid_macro_argument",
                           {k: v for k, v in fields.items() if k != "argument"})
                    reject(peer, "missing-grant", "macro_not_authorized",
                           {k: v for k, v in fields.items() if k != "approval"})
                completed = ok(peer, "execute", execute, **fields)
                assert completed["returnValue"] == n * 2 and completed["state"] == "completed", completed
                assert completed["nativeStateUnchanged"] and completed["sessionId"] == initial["sessionId"], completed
                reject(peer, "replay", "macro_grant_consumed", fields)
            assert ok(peer, "after", "get_campaign_info") == before
            assert ok(peer, "library-after", "get_library_status", **target) == initialized
            assert ok(peer, "readiness", "get_status") == readiness
            assert ok(peer, "shutdown", "shutdown") == {"accepted": True}
            disposal = peer.next()
            assert disposal["event"] == "library_disposal" and disposal["data"]["state"] == "disposed", disposal
            assert not any(disposal["data"][key] for key in ("prepared", "registered", "initialized")), disposal

    if existing_fixture is None:
        with session("macro-connected-rejected", [], expected_exit=1,
                     extra_env={"MAPTOOL_OFFLINE_MACRO_APPROVAL": secrets.token_hex(32)}) as (peer, _):
            assert peer.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)

def reviewed_datastore_cases(session, ready, mode, evidence, write_only=False):
    import zipfile

    archive_sha = "EEFD93CB89BDCC94EB857D059AD1D0EEA85C6C4FAE24CF929D779D61DBE4655B"
    asset = "84cc8e36f0829eb6f469d6e33582cacf"
    namespace = "org.headless.datastore"
    fixture = evidence / "reviewed-datastore.mtlib"
    with zipfile.ZipFile(fixture, "x") as archive:
        for name, content in (
            ("library.json", '{"name":"Headless reviewed datastore","namespace":"org.headless.datastore",'
                             '"version":"1.0.0","allowsUriAccess":false}\n'),
            ("library/mtscript/public/SetTestValue.mts",
             '[h: setLibProperty("regression.test.value", strformat("%s", arg(0)))]\n[h: return(0, "written")]\n'),
        ):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, content)
    assert digest(fixture).upper() == archive_sha
    assert hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest() == asset
    args = mode + ["--library-input", str(fixture), "--library-sha256", archive_sha,
                   "--library-namespace", namespace, "--library-version", "1.0.0",
                   "--library-activation-asset-key", asset]

    def ok(peer, tag, operation, **fields):
        response = peer.request(tag, operation, **fields)
        assert response["success"], response
        return response["result"]

    def reject(peer, tag, code, fields, state="rejected"):
        response = peer.request(tag, "execute_reviewed_macro", **fields)
        assert not response["success"] and response["error"]["code"] == code, response
        assert response["error"]["state"] == state, response

    for scenario in (("write",) if write_only else ("write", "parser", "cancel", "expired")):
        activation_grant, write_grant = secrets.token_hex(32), secrets.token_hex(32)
        env = {"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": activation_grant,
               "MAPTOOL_OFFLINE_MACRO_APPROVAL": write_grant}
        with session("datastore-" + scenario, args, extra_env=env, expect_release=True,
                     macro_fault=scenario if scenario in ("parser", "cancel") else None) as (peer, _):
            campaign, readiness = ready(peer)
            identity = dict(campaignId=campaign["id"], sha256=archive_sha, namespace=namespace, version="1.0.0")
            target = identity | dict(assetKey=asset)
            inspected = ok(peer, "prepare", "prepare_library", **identity)
            assert inspected["storedMacros"] == ["SetTestValue"] and not inspected["initialized"], inspected
            initialized = ok(peer, "activate", "activate_prepared_library", **target, approval=activation_grant)
            assert initialized["registered"] and initialized["initialized"], initialized
            maps = ok(peer, "maps-before", "list_maps")
            status = ok(peer, "initial", "get_reviewed_macro_status")
            params = target | dict(sessionId=status["sessionId"], macro="SetTestValue", argument="42",
                                   approval=write_grant)
            if scenario == "write":
                reject(peer, "missing-grant", "macro_not_authorized",
                       {key: value for key, value in params.items() if key != "approval"})
                for tag, key, value, code in (
                    ("wrong-grant", "approval", activation_grant, "macro_not_authorized"),
                    ("other-session", "sessionId", "other", "macro_identity_mismatch"),
                    ("other-campaign", "campaignId", "other", "macro_identity_mismatch"),
                    ("other-archive", "sha256", "0" * 64, "macro_identity_mismatch"),
                    ("other-asset", "assetKey", "0" * 32, "macro_identity_mismatch"),
                    ("other-namespace", "namespace", "org.headless.calculate", "macro_identity_mismatch"),
                    ("other-macro", "macro", "CalculateDouble", "macro_identity_mismatch"),
                    ("wrong-type", "argument", 42, "invalid_macro_argument"),
                    ("wrong-value", "argument", "43", "invalid_macro_argument"),
                    ("oversized", "argument", "4" * 4096, "invalid_macro_argument"),
                    ("alternate-key", "key", "other", "invalid_macro_request"),
                    ("alternate-datastore", "datastoreNamespace", "other", "invalid_macro_request"),
                ):
                    reject(peer, tag, code, params | {key: value})
                result = ok(peer, "execute", "execute_reviewed_macro", **params)
                assert result["returnValue"] == "written" and result["state"] == "completed", result
                assert result["datastore"] == dict(type="addon:", namespace=namespace, key="regression.test.value",
                                                   beforeType="UNDEFINED", afterType="STRING", readback="42",
                                                   unrelatedStateUnchanged=True), result
                reject(peer, "replay", "macro_grant_consumed", params)
            elif scenario == "parser":
                reject(peer, "parser-fault", "macro_parser_error", params, state="failed")
                reject(peer, "replay-after-failure", "macro_grant_consumed", params)
            elif scenario == "cancel":
                peer.send("cancelled-execution", "execute_reviewed_macro", **params)
                assert ok(peer, "queued", "get_reviewed_macro_status")["state"] == "queued"
            else:
                # Wait for the actual production grant expiry without changing the clock or deadline.
                time.sleep(121)
                reject(peer, "expired", "macro_grant_expired", params)
            assert ok(peer, "campaign-after", "get_campaign_info") == campaign
            assert ok(peer, "maps-after", "list_maps") == maps
            assert ok(peer, "library-after", "get_library_status", **target) == initialized
            assert ok(peer, "readiness", "get_status") == readiness
            assert ok(peer, "shutdown", "shutdown") == {"accepted": True}
            event = peer.next()
            assert event["event"] == "library_disposal" and event["data"]["state"] == "disposed", event
            if scenario == "cancel":
                assert not any(json.loads(line).get("id") == "cancelled-execution" for line in peer.observed)


def reviewed_inventory_cases(session, ready, mode, evidence):
    import zipfile

    namespace = "org.headless.inventory"
    archive_sha = "6D1ED36E427E40D07E916F54019254058F41366929E01D0E1B1949CC03FB6D63"
    asset = "b52565d0d60b27a9e5f121dc67461058"
    fixture = evidence / "reviewed-inventory.mtlib"
    with zipfile.ZipFile(fixture, "x") as archive:
        for name, content in (
            ("library.json", '{"name":"Headless reviewed inventory","namespace":"org.headless.inventory",'
                             '"version":"1.0.0","allowsUriAccess":false}\n'),
            ("library/mtscript/public/AddItem.mts",
             '[h: setProperty("Inventory", json.append(getRawProperty("Inventory"), '
             'json.set("{}", "name", arg(0), "quantity", 1)))]\n[h: return(0, "added")]\n'),
        ):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, content)
    assert digest(fixture).upper() == archive_sha
    assert hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest() == asset
    args = mode + ["--library-input", str(fixture), "--library-sha256", archive_sha,
                   "--library-namespace", namespace, "--library-version", "1.0.0",
                   "--library-activation-asset-key", asset]

    def ok(peer, tag, operation, **fields):
        response = peer.request(tag, operation, **fields)
        assert response["success"], response
        return response["result"]

    def reject(peer, tag, code, fields):
        response = peer.request(tag, "execute_reviewed_macro", **fields)
        assert not response["success"] and response["error"]["code"] == code, response
        assert response["error"]["state"] == "rejected", response

    for scenario in ("add", "cancel", "expired"):
        activation_grant, inventory_grant = secrets.token_hex(32), secrets.token_hex(32)
        env = {"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": activation_grant,
               "MAPTOOL_OFFLINE_INVENTORY_APPROVAL": inventory_grant}
        with session("inventory-" + scenario, args, extra_env=env, expect_release=True,
                     macro_fault="cancel" if scenario == "cancel" else None) as (peer, _):
            campaign, readiness = ready(peer)
            identity = dict(campaignId=campaign["id"], sha256=archive_sha, namespace=namespace, version="1.0.0")
            target = identity | dict(assetKey=asset)
            prepared = ok(peer, "prepare", "prepare_library", **identity)
            assert prepared["storedMacros"] == ["AddItem"] and not prepared["initialized"], prepared
            library = ok(peer, "activate", "activate_prepared_library", **target, approval=activation_grant)
            assert library["registered"] and library["initialized"], library
            status = ok(peer, "character", "get_reviewed_macro_status")
            character = status["initialCharacter"]
            maps = ok(peer, "maps-before", "list_maps")
            assert len(maps) == 1 and maps[0]["id"] == character["mapId"] and maps[0]["tokenCount"] == 1, maps
            tokens = ok(peer, "tokens-before", "list_tokens", mapId=character["mapId"])
            assert len(tokens) == 1 and tokens[0]["id"] == character["tokenId"] and tokens[0]["name"] == "Test Fighter", tokens
            assert character["name"] == "Test Fighter" and character["HP"] == 25 and character["AC"] == 18
            assert character["inventory"] == [], character
            params = target | dict(sessionId=status["sessionId"], mapId=character["mapId"],
                                   tokenId=character["tokenId"], macro="AddItem",
                                   argument="Healing Potion", approval=inventory_grant)
            if scenario == "add":
                reject(peer, "missing-grant", "macro_not_authorized",
                       {key: value for key, value in params.items() if key != "approval"})
                for tag, key, value, code in (
                    ("wrong-grant", "approval", activation_grant, "macro_not_authorized"),
                    ("wrong-session", "sessionId", "other", "macro_identity_mismatch"),
                    ("wrong-campaign", "campaignId", "other", "macro_identity_mismatch"),
                    ("wrong-map", "mapId", "0" * 32, "macro_identity_mismatch"),
                    ("wrong-token", "tokenId", "0" * 32, "macro_identity_mismatch"),
                    ("wrong-library", "sha256", "0" * 64, "macro_identity_mismatch"),
                    ("wrong-asset", "assetKey", "0" * 32, "macro_identity_mismatch"),
                    ("wrong-macro", "macro", "SetTestValue", "macro_identity_mismatch"),
                    ("invalid-item", "argument", 42, "invalid_macro_argument"),
                    ("alternate-item", "argument", "Antidote", "invalid_macro_argument"),
                    ("alternate-property-hp", "property", "HP", "invalid_macro_request"),
                    ("alternate-property-ac", "property", "AC", "invalid_macro_request"),
                    ("alternate-target-token", "targetTokenId", "0" * 32, "invalid_macro_request"),
                ):
                    reject(peer, tag, code, params | {key: value})
                result = ok(peer, "execute", "execute_reviewed_macro", **params)
                assert result["returnValue"] == "added" and result["state"] == "completed", result
                assert result["unrelatedStateUnchanged"] and result["character"] == character, result
                assert result["inventoryBefore"] == [] and result["inventoryAfter"] == [
                    {"name": "Healing Potion", "quantity": 1}], result
                assert result["HPAfter"] == 25 and result["ACAfter"] == 18, result
                reject(peer, "replay", "macro_grant_consumed", params)
            elif scenario == "cancel":
                peer.send("cancelled-execution", "execute_reviewed_macro", **params)
                assert ok(peer, "queued", "get_reviewed_macro_status")["state"] == "queued"
            else:
                time.sleep(121)
                reject(peer, "expired", "macro_grant_expired", params)
            assert ok(peer, "campaign-after", "get_campaign_info") == campaign
            assert ok(peer, "maps-after", "list_maps") == maps
            assert ok(peer, "tokens-after", "list_tokens", mapId=character["mapId"]) == tokens
            assert ok(peer, "library-after", "get_library_status", **target) == library
            assert ok(peer, "readiness", "get_status") == readiness
            assert ok(peer, "shutdown", "shutdown") == {"accepted": True}
            event = peer.next()
            assert event["event"] == "library_disposal" and event["data"]["state"] == "disposed", event
            if scenario == "cancel":
                assert not any(json.loads(line).get("id") == "cancelled-execution" for line in peer.observed)


def run_cases(classes, standalone, java, evidence, library_fixture=None, activation_fixture=None,
              reviewed_macro=False, reviewed_macro_once=None, reviewed_datastore=False, reviewed_inventory=False,
              application_only=False, campaign_lifecycle=False, campaign_libraries=False, campaign_registration=False,
              campaign_linked_initialization=False, campaign_repeated_initialization=False,
              campaign_javascript_initialization=False, campaign_javascript_first_initialization=False,
              campaign_partial_initialization=False, campaign_partial_first_initialization=False,
              campaign_resource_shutdown=False, blank_startup=False):
    assert digest(standalone) == STANDALONE_SHA
    module = Path(__file__).resolve().parent
    fixture = module / "src/isolatedHost/java/IsolatedNetworkGuard.java"
    classpath = os.pathsep.join(map(str, (classes, standalone)))
    with tempfile.TemporaryDirectory(prefix="headless-offline-support-") as support_dir:
        support = Path(support_dir)
        (support / "tmp").mkdir()
        (support / "home").mkdir()
        source = support / "OfflineLifecycleMonitor.java"
        source.write_text(MONITOR, encoding="utf-8")
        subprocess.run([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8",
                        "-cp", classpath, "-d", str(support), str(fixture), str(source)],
                       cwd=support, env=isolated_env(support, java), timeout=30, check=True)
        evidence.mkdir(parents=True, exist_ok=False)

        @contextmanager
        def session(name, arguments, *, expected_exit=0, forced=False, extra_env=None, dirty_data=False,
                    inspect_library=False, expect_release=False, macro_fault=None, deny_connection=False,
                    hold_preparation=False, scoped_asset_key=None, registration_probe=None, registration_namespace=None,
                    resource_key=None, blank_probe=None, bad_texture=False):
            with tempfile.TemporaryDirectory(prefix=f"headless-offline-{name}-") as session_path:
                stage = Path(session_path)
                for directory in ("home", "tmp", "data", "logs"):
                    (stage / directory).mkdir()
                sentinel = stage / "data/owner-sentinel"
                if dirty_data:
                    sentinel.write_bytes(b"preserve")
                runtime_classpath = classpath + os.pathsep + str(support)
                if bad_texture:
                    with zipfile.ZipFile(stage / "default_images.zip", "w") as archive:
                        archive.writestr("Textures/Grass.png", b"unexpected texture")
                    runtime_classpath = str(stage) + os.pathsep + runtime_classpath
                args = [str(java / "bin/java.exe"), "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                        "-Dmaptool.mcpObserver=true", "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
                        f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                        f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                        f"-Disolated.root={stage}", "-Disolated.mode=offline",
                        "-Disolated.traceFirstNetworkCheck=true", "-Disolated.traceProtectedWrites=true",
                        "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
                        "-Xlog:class+init=info:file=class-init.log", "-cp", runtime_classpath,
                        *([f"-Dheadless.test.blankStartup={blank_probe}"] if blank_probe else []),
                        *(["-Dheadless.test.inspectPreparedLibrary=true"] if inspect_library else []),
                        *(["-Dheadless.test.holdPreparation=true"] if hold_preparation else []),
                        *([f"-Dheadless.test.scopedAsset={scoped_asset_key}"] if scoped_asset_key else []),
                        *([f"-Dheadless.test.registration={registration_probe}"] if registration_probe else []),
                        *([f"-Dheadless.test.registrationNamespace={registration_namespace}"] if registration_namespace else []),
                        *([f"-Dheadless.test.resourceKey={resource_key}"] if resource_key else []),
                        *([f"-Dheadless.test.macroFault={macro_fault}"] if macro_fault else []),
                        MAIN, *arguments]
                stderr_path = evidence / f"{name}.stderr.log"
                with stderr_path.open("wb") as stderr:
                    child = subprocess.Popen(args, cwd=stage, env=isolated_env(stage, java) | (extra_env or {}),
                                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr,
                                             text=True, encoding="utf-8")
                    protocol = Protocol(child)
                    try:
                        yield protocol, stage
                        assert child.wait(timeout=10) == expected_exit, (name, child.returncode)
                        assert not list((stage / "data").glob("offline-library-*"))
                        if dirty_data:
                            assert sentinel.read_bytes() == b"preserve"
                        if expected_exit and not (forced or name == "resource-deadline-settle" or blank_probe):
                            assert not (stage / "data/resource").exists()
                        if library_fixture is None and activation_fixture is None:
                            assert not any(path.is_file() for path in (stage / "data/assetcache").rglob("*"))
                    finally:
                        if child.poll() is None:
                            child.kill()
                            child.wait(timeout=5)
                        protocol.reader.join(timeout=5)
                        child.stdin.close()
                        child.stdout.close()
                        (evidence / f"{name}.jsonl").write_text("".join(protocol.observed), encoding="utf-8")
                        trace = stage / "class-init.log"
                        if trace.exists():
                            (evidence / f"{name}.class-init.log").write_bytes(trace.read_bytes())
                diagnostics = stderr_path.read_text(encoding="utf-8")
                if deny_connection:
                    assert re.search(r"GUARD networkChecks=[1-9]\d* protectedWrites=0", diagnostics), diagnostics
                    assert re.search(r"(?m)^NETWORK_CHECK .*decision=denied$", diagnostics), diagnostics
                elif not forced:
                    assert "GUARD networkChecks=0 protectedWrites=0" in diagnostics, diagnostics
                initialized = re.findall(r"Initializing '([^']+)'", trace.read_text(encoding="utf-8"))
                forbidden = ("MapToolClient", "MapToolServer", "ConnectionFactory", "DirectConnection",
                             "SocketConnection", "MapToolFrame", "ZoneRenderer", "WindowsPreferences",
                             "FileSystemPreferences", "AssetLoader$ImageRetrievalRequest")
                if not deny_connection:
                    if blank_probe in {"player-transitions", "pre-adoption-failure", "inspect", "reload",
                                       "replacement", "missing-map-asset",
                                       "hold-map-load", "server-construction-failure", "roster-failure",
                                       "disconnect", "hold-roster"}:
                        forbidden = tuple(name for name in forbidden if name not in
                                          ("MapToolClient", "MapToolServer", "ConnectionFactory", "DirectConnection"))
                    assert not any(cls.rsplit("/", 1)[-1] in forbidden for cls in initialized)
                if blank_probe:
                    assert not any(cls.rsplit("/", 1)[-1] in
                                   ("CommandPanel", "JSScriptEngine", "UserDefinedMacroFunctions", "ClientHandshake")
                                   for cls in initialized)
                if library_fixture is not None:
                    assert not any(cls.rsplit("/", 1)[-1] in {"LibraryManager", "AddOnLibraryManager",
                                                               "JSScriptEngine"} for cls in initialized)
                if activation_fixture is not None or reviewed_datastore or reviewed_inventory:
                    native_names = {cls.rsplit("/", 1)[-1] for cls in initialized}
                    assert not native_names.intersection({"DataStoreManager", "DataStoreUpdateClientsProxy",
                                                          "ServerCommandClientImpl"}), diagnostics
                    if name == "activation-success":
                        assert "Reviewed native callback order: first-js|first-mts|init-js|init-mts" in diagnostics
                        assert {"MemoryDataStore", "AddOnLibraryManager", "JSScriptEngine"} <= native_names
                if scoped_asset_key and not forced:
                    assert "SCOPED archiveGlobal=false addOnRegistered=false" in diagnostics, diagnostics
                if inspect_library:
                    assert "LIBRARY datastore=0 archiveGlobal=false macroGlobal=false" in diagnostics, diagnostics
                if macro_fault == "cancel":
                    assert "TEST reviewed dispatch held before EDT admission" in diagnostics
                    assert "TEST reviewed dispatch released after shutdown revocation" in diagnostics
                if macro_fault == "parser":
                    assert "Reviewed offline macro failure: net.rptools.parser.ParserException" in diagnostics
                if expect_release:
                    assert "Offline prepared library resources released" in diagnostics
                    assert "net/rptools/maptool/model/library/addon/AddOnLibraryImporter" in initialized
                if blank_probe:
                    if blank_probe not in {"player-transitions", "pre-adoption-failure"}:
                        assert "BLANK campaignReleased=true currentMapReleased=true" in diagnostics, diagnostics
                        assert ("PERSONAL clientReleased=true serverReleased=true directClosed=true referencesCleared=true"
                                in diagnostics), diagnostics
                    if blank_probe == "installation-failure":
                        assert "TEST blank install fault after native campaign assignment" in diagnostics, diagnostics
                    if blank_probe == "factory-failure":
                        assert "TEST installed invalid grid preference for native blank factory" in diagnostics
                        assert "Native blank campaign startup failed: IllegalArgumentException" in diagnostics
                elif not expected_exit or forced or name == "resource-deadline-settle":
                    if application_only:
                        assert "net/rptools/maptool/model/CampaignFactory" not in initialized
                    else:
                        assert "net/rptools/maptool/model/CampaignFactory" in initialized
                    assert "net/rptools/maptool/headless/OfflinePreferencesFactory" in initialized
                    if not application_only:
                        assert "Resolved native Grasslands texture c93660c09e3d3f9aff04df49a6c594b4" in diagnostics
                        assert not any(path.is_file() for path in (stage / "data/assetcache").rglob("*"))
                else:
                    assert "net/rptools/maptool/model/CampaignFactory" not in initialized
            assert not stage.exists(), stage
            network = "connection denied" if deny_connection else "network=0"
            outcome = "supervisor-forced native cleanup=incomplete" if forced else "cleanup=verified"
            print(f"PASS {name} exit={expected_exit} guarded {network} protected writes=0 {outcome}")

        if blank_startup:
            blank_startup_cases(session)
            return

        if campaign_libraries:
            campaign_library_cases(session, evidence)
            return

        if campaign_registration:
            campaign_registration_cases(session, evidence)
            return

        if campaign_resource_shutdown:
            campaign_resource_shutdown_cases(session, evidence)
            return
        if campaign_partial_initialization or campaign_partial_first_initialization:
            campaign_partial_initialization_cases(session, evidence, campaign_partial_first_initialization)
            return
        if campaign_javascript_first_initialization:
            campaign_javascript_first_initialization_cases(session, evidence)
            return
        if campaign_repeated_initialization or campaign_javascript_initialization:
            campaign_repeated_initialization_cases(session, evidence, campaign_javascript_initialization)
            return
        if campaign_linked_initialization:
            campaign_linked_initialization_cases(session, evidence)
            return

        if campaign_lifecycle:
            with session("campaign-lifecycle", ["--mode", "application"]) as (protocol, stage):
                status = protocol.next()
                assert status["event"] == "ready" and status["data"]["state"] == "ApplicationReady"

                def install(request_id, event, **parameters):
                    protocol.send(request_id, "create_campaign", **parameters)
                    announcement = protocol.next()
                    assert announcement["event"] == event
                    reply = protocol.next()
                    assert reply["id"] == request_id and reply["success"]
                    assert reply["result"] == announcement["data"]
                    campaign = reply["result"]
                    query = protocol.request("active", "get_campaign_info")
                    assert query["result"] == campaign and campaign["mapCount"] == 1
                    grass, = protocol.request("maps", "list_maps")["result"]
                    assert grass["name"] == "Grasslands" and grass["gridSize"] == 100
                    selection = protocol.request("current", "get_current_map")["result"]
                    assert selection == dict(mapId=grass["id"], tokenIds=[])
                    assert protocol.request("tokens", "list_tokens", mapId=grass["id"])["result"] == []
                    return campaign["id"], grass["id"]

                first, old_zone = install("first", "campaign_initialized")
                invalid = protocol.request("invalid", "create_campaign", expectedCampaignId=17)
                assert invalid["error"]["code"] == "invalid_request"
                stale = protocol.request("stale", "create_campaign", expectedCampaignId="0" * 32)
                assert stale["error"]["code"] == "state_unavailable"
                assert protocol.request("preserved", "get_campaign_info")["result"]["id"] == first
                texture = stage / "data/resource/Default/Textures/Grass.png"
                original = texture.read_bytes()
                texture.write_bytes(b"test-foreign-resource")
                failure = protocol.request("bad-resource", "create_campaign", expectedCampaignId=first)
                assert failure["error"]["code"] == "campaign_preparation_failed"
                assert protocol.request("after-failure", "get_campaign_info")["result"]["id"] == first
                assert texture.read_bytes() == b"test-foreign-resource"
                texture.write_bytes(original)
                second, new_zone = install("second", "campaign_changed", expectedCampaignId=first)
                assert second != first and new_zone != old_zone
                assert protocol.request("old-map", "list_tokens", mapId=old_zone)["error"]["code"] == "invalid_request"
                assert protocol.request("replay", "create_campaign", expectedCampaignId=first)["error"]["code"] == (
                    "state_unavailable")
                assert protocol.request("status", "get_status")["result"] == status["data"]
                assert protocol.child.poll() is None and digest(texture) == GRASS_SHA
                assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
            assert [m["event"] for m in map(json.loads, protocol.observed) if "event" in m] == [
                "ready", "campaign_initialized", "campaign_changed"]
            trace = (evidence / "campaign-lifecycle.class-init.log").read_text(encoding="utf-8")
            classes = {cls.rsplit("/", 1)[-1] for cls in re.findall(r"Initializing '([^']+)'", trace)}
            assert not classes.intersection({"CommandPanel", "JSScriptEngine", "UserDefinedMacroFunctions"})
            return

        if application_only:
            def application_order(name):
                trace = (evidence / f"{name}.class-init.log").read_text(encoding="utf-8")
                classes = [cls.rsplit("/", 1)[-1] for cls in re.findall(r"Initializing '([^']+)'", trace)]
                native_order = ("OfflinePreferencesFactory", "LoggerContext", "MapToolLineParser",
                                "RPTURLStreamHandlerFactory", "AssetManager", "LibraryManager", "ChatProcessor")
                order = [classes.index(cls) for cls in native_order]
                assert order == sorted(order), order
                diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
                assert diagnostics.count("Native MapTool application initialized") == 1, diagnostics
                return classes

            application = ["--mode", "application"]
            for operation in ("shutdown", "eof"):
                name = f"application-{operation}"
                with session(name, application) as (protocol, stage):
                    status = dict(mode="application", state="ApplicationReady", connected=False,
                                  executionReady=False, windows=0, mapToolVersion="1.18.9")
                    assert protocol.next() == dict(event="ready", version=1, data=status)
                    assert protocol.child.poll() is None
                    assert protocol.request("status", "get_status")["result"] == status
                    denied = protocol.request("campaign", "get_campaign_info")
                    assert denied["error"]["code"] == "unsupported_operation"
                    assert not (stage / "data/resource").exists()
                    if operation == "shutdown":
                        assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
                    else:
                        protocol.child.stdin.close()
                events = [m["event"] for m in map(json.loads, protocol.observed) if "event" in m]
                assert events == ["ready"], events
                classes = application_order(name)
                assert not set(classes).intersection({"Campaign", "CampaignFactory", "LocalPlayer",
                                                      "CommandPanel", "JSScriptEngine"})
            for name, args, env, dirty in (
                ("application-mixed-args", application + ["--host", "rejected.invalid"], {}, False),
                ("application-mixed-env", application, {"MAPTOOL_HOST": "rejected.invalid"}, False),
                ("application-dirty-data", application, {}, True),
            ):
                with session(name, args, expected_exit=1, extra_env=env, dirty_data=dirty) as (protocol, _):
                    assert protocol.next() == dict(event="runtime_error", version=1,
                                                   data={"reason": "IllegalArgumentException"})
                assert len(protocol.observed) == 1

            name = "connected-startup-order"
            with session(name, ["--host", "127.0.0.1", "--port", "1", "--username", "startup-fixture",
                                "--timeout", "2"], expected_exit=1, deny_connection=True,
                         extra_env={"MAPTOOL_GM_PASSWORD": "synthetic-test-only"}) as (protocol, _):
                # The offline guard denies the connection before any OS socket connection.
                events = []
                while "runtime_error" not in events:
                    events.append(protocol.next()["event"])
                assert "ready" not in events and "connection_established" not in events
            classes = application_order(name)
            for native in ("LocalPlayer", "ConnectionFactory", "MapToolClient", "Campaign"):
                assert classes.index("ChatProcessor") < classes.index(native), native
            return

        mode = ["--mode", "offline"]

        def ready(protocol):
            initialized = protocol.next()
            readiness = protocol.next()
            assert initialized["event"] == "campaign_initialized" and initialized["version"] == 1
            assert readiness["event"] == "ready" and readiness["version"] == 1
            status = dict(mode="offline", state="OfflineReady", connected=False, synchronizing=False,
                          executionReady=False, windows=0)
            assert readiness["data"] == status
            return initialized["data"], status

        if reviewed_inventory:
            reviewed_inventory_cases(session, ready, mode, evidence)
        if reviewed_datastore:
            reviewed_datastore_cases(session, ready, mode, evidence, write_only=reviewed_inventory)
        if reviewed_macro or reviewed_macro_once:
            reviewed_macro_cases(session, ready, mode, evidence, reviewed_macro_once)
            if activation_fixture is not None:
                activation_cases(session, ready, mode, activation_fixture, success_only=reviewed_macro_once is not None)
            return
        if activation_fixture is not None:
            activation_cases(session, ready, mode, activation_fixture)
        elif library_fixture is not None:
            library_cases(session, ready, mode, library_fixture)
        else:
            with session("offline-shutdown", mode) as (protocol, stage):
                campaign, status = ready(protocol)
                assert campaign["id"] and campaign["mapCount"] == 1 and campaign["landingMapId"] == ""
                assert protocol.request("status", "get_status")["result"] == status
                assert protocol.request("campaign", "get_campaign_info")["result"] == campaign
                grass, = protocol.request("maps", "list_maps")["result"]
                assert grass["id"] and grass == dict(id=grass["id"], name="Grasslands", tokenCount=0, visible=True,
                                                   playerAlias="", hasFog=False, vision="OFF", gridSize=100)
                assert protocol.request("tokens", "list_tokens", mapId=grass["id"])["result"] == []
                assert protocol.request("missing-map", "list_tokens")["error"]["code"] == "invalid_request"
                assert protocol.request("unknown-map", "list_tokens", mapId="0" * 32)["error"]["code"] == "invalid_request"
                for op in ("prepare_mutation", "advance_initiative", "set_current_map", "save_campaign",
                           "load_campaign", "export_campaign", "import_add_on_library", "execute_macro",
                           "initialize_framework", "get_observer_status"):
                    denied = protocol.request(op, op)
                    assert denied["success"] is False and denied["error"]["code"] == "unsupported_operation", denied
                assert protocol.request("campaign-after", "get_campaign_info")["result"] == campaign
                assert digest(stage / "data/resource/Default/Textures/Grass.png") == GRASS_SHA
                assert protocol.request("shutdown", "shutdown")["result"] == {"accepted": True}
            assert [m["event"] for m in map(json.loads, protocol.observed) if "event" in m] == ["campaign_initialized", "ready"]

            with session("offline-eof", mode) as (protocol, _):
                ready(protocol)
                protocol.child.stdin.close()
            assert len(protocol.observed) == 2

            failures = {
                "connected-config-required": ([], {}),
                "mixed-host": (mode + ["--host", "rejected.invalid"], {}),
                "mixed-port": (mode + ["--port", "1"], {}),
                "mixed-username": (mode + ["--username", "rejected"], {}),
                "mixed-credential": (mode, {"MAPTOOL_GM_PASSWORD": "synthetic-test-only"}),
                "mixed-remote-env": (mode, {"MAPTOOL_HOST": "rejected.invalid", "MAPTOOL_PORT": "1",
                                           "MAPTOOL_USERNAME": "rejected"}),
                "mixed-mutation": (mode + ["--mutation-control", "rejected"], {}),
                "mixed-campaign": (mode + ["--campaign", "rejected"], {}),
                "dirty-startup": (mode, {}),
            }
            for name, (args, overrides) in failures.items():
                with session(name, args, expected_exit=1, extra_env=overrides, dirty_data=name == "dirty-startup") as (protocol, _):
                    assert protocol.next() == dict(event="runtime_error", data={"reason": "IllegalArgumentException"}, version=1)
                assert len(protocol.observed) == 1
    assert not support.exists() and digest(standalone) == STANDALONE_SHA


def blank_startup_cases(session):
    arguments = ["--mode", "application", "--startup", "blank-campaign"]
    previous = None
    inventory = ["test_blank_native_map", "test_blank_tokens_added"]
    transitions = [*inventory, "player_connected", "test_blank_zone_loading", "test_blank_player_zone",
                   "test_blank_zone_activated"]

    def progress(protocol, state, failure=None):
        frame = protocol.next()
        assert frame["event"] == "application_startup", frame
        status = frame["data"]
        expected_state = "ApplicationFailed" if state in ("Failed", "Cancelled") else "ApplicationStarting"
        assert status["state"] == expected_state and status["campaignState"] == state, frame
        assert status["startupProfile"] == "blank-campaign" and status.get("failureCode") == failure, frame
        assert not status["executionReady"] and not status["connected"] and status["windows"] == 0, frame
        return status

    def sequenced(protocol, frame_types):
        actual = [frame["event"] for frame in map(json.loads, protocol.observed) if "event" in frame]
        assert actual == frame_types, actual

    def player_zone(frame, zone_id, loaded):
        assert frame["event"] == "test_blank_player_zone", frame
        assert frame["data"] == dict(zoneId=zone_id, loaded=loaded, rosterMatches=True, nativeAdoption=True,
                                     personalPort=-1, commandAvailable=True, sharedCampaignId=True,
                                     serverZoneExists=True, connected=True), frame

    for eof in (False, True):
        name = "blank-startup-eof" if eof else "blank-startup-ready"
        with session(name, arguments, blank_probe="inspect" if eof else "reload") as (protocol, stage):
            progress(protocol, "Pending")
            progress(protocol, "Creating")
            trace = [protocol.next() for _ in transitions]
            assert [frame["event"] for frame in trace] == transitions, trace
            observed, tokens, local, loading, _, activated = (frame["data"] for frame in trace)
            zone_id = observed["zoneId"]
            assert tokens == dict(zoneId=zone_id, tokenCount=0)
            assert local == dict(name="Anonymous User", role="GM"), local
            assert loading == dict(zoneId=zone_id, selected=False, edt=True, hasPlayer=True)
            assert activated == dict(zoneId=zone_id, selected=True, edt=True, hasPlayer=True)
            player_zone(trace[4], zone_id, False)
            if not eof:
                assert protocol.next()["event"] == "test_blank_image_completion_held"
                pending = protocol.request("before-decode", "get_status")["result"]
                assert pending["campaignState"] == "Creating" and pending["state"] == "ApplicationStarting"
                (stage / "release-startup").touch()
            loaded = protocol.next()
            assert loaded["event"] == "test_blank_zone_loaded", loaded
            assert loaded["data"] == dict(zoneId=zone_id, selected=True, decoded=True, edt=True,
                                          mapTargets=0, campaignTokens=0), loaded
            player_zone(protocol.next(), zone_id, True)
            announcement = protocol.next()
            ready = protocol.next()
            assert announcement["event"] == "campaign_initialized" and ready["event"] == "ready"
            assert ready["data"]["campaignState"] == "Installed" and ready["data"]["state"] == "ApplicationReady"
            assert ready["data"]["mapLoadState"] == "Loaded" and ready["data"]["personalSessionState"] == "Established"
            assert ready["data"]["windows"] == 0 and not ready["data"]["connected"] and not ready["data"]["executionReady"]
            assert protocol.request("status", "get_status")["result"] == ready["data"]
            campaign = protocol.request("campaign", "get_campaign_info")["result"]
            assert campaign == announcement["data"] and campaign["mapCount"] == 1
            grass, = protocol.request("maps", "list_maps")["result"]
            assert grass["name"] == "Grasslands" and grass["tokenCount"] == 0 and grass["gridSize"] == 100
            assert protocol.request("current", "get_current_map")["result"] == dict(mapId=grass["id"], tokenIds=[])
            assert protocol.request("tokens", "list_tokens", mapId=grass["id"])["result"] == []
            assert observed == dict(zoneId=grass["id"], assetKey="c93660c09e3d3f9aff04df49a6c594b4",
                                    initiativeCount=0, edt=True, nativeSelection=False, windows=0)
            assert digest(stage / "data/resource/Default/Textures/Grass.png") == GRASS_SHA
            identities = (campaign["id"], grass["id"])
            assert all(re.fullmatch(r"[0-9a-fA-F]{32}", id) for id in identities) and len(set(identities)) == 2
            assert previous is None or not set(identities).intersection(previous)
            previous = identities
            if eof:
                protocol.child.stdin.close()
            else:
                assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
        sequenced(protocol, ["application_startup", "application_startup", *transitions,
                             *([] if eof else ["test_blank_image_completion_held"]),
                             "test_blank_zone_loaded", "test_blank_player_zone", "campaign_initialized", "ready"])

    with session("blank-startup-explicit-replacement", arguments, blank_probe="replacement") as (protocol, _):
        progress(protocol, "Pending")
        progress(protocol, "Creating")
        for expected in (*transitions, "test_blank_zone_loaded", "test_blank_player_zone", "campaign_initialized"):
            assert protocol.next()["event"] == expected
        ready = protocol.next()
        assert ready["event"] == "ready" and ready["data"]["personalSessionState"] == "Established"
        campaign = protocol.request("before", "get_campaign_info")["result"]
        stale = protocol.request("stale", "create_campaign", expectedCampaignId="stale")
        assert stale["error"]["code"] == "state_unavailable"
        assert protocol.request("still-established", "get_status")["result"] == ready["data"]
        protocol.send("replace", "create_campaign", expectedCampaignId=campaign["id"])
        for expected in (*inventory, "campaign_changed"):
            assert protocol.next()["event"] == expected
        response = protocol.next()
        assert response["id"] == "replace" and response["success"] and response["result"]["id"] != campaign["id"]
        status = protocol.request("after", "get_status")["result"]
        assert status["personalSessionState"] == "Ended" and "mapLoadState" not in status, status
        grass, = protocol.request("replacement-maps", "list_maps")["result"]
        assert protocol.request("replacement-current", "get_current_map")["result"]["mapId"] == grass["id"]
        assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}

    for fault, code in (("server-construction-failure", "personal_session_start_failed"),
                        ("roster-failure", "personal_roster_failed"), ("disconnect", "personal_roster_failed")):
        with session(f"blank-startup-{fault}", arguments, blank_probe=fault, expected_exit=1) as (protocol, _):
            progress(protocol, "Pending")
            progress(protocol, "Creating")
            for expected in inventory:
                assert protocol.next()["event"] == expected
            frame = protocol.next()
            if frame["event"] == "player_connected":
                frame = protocol.next()
            assert frame["event"] == "application_startup" and frame["data"]["failureCode"] == code, frame
            frame = protocol.next()
            if frame["event"] == "player_connected":
                frame = protocol.next()
            assert frame["event"] == "runtime_error", frame
        assert not any(json.loads(frame).get("event") == "ready" for frame in protocol.observed)

    for eof in (False, True):
        with session(f"blank-startup-roster-{'eof' if eof else 'shutdown'}", arguments,
                     blank_probe="hold-roster") as (protocol, stage):
            progress(protocol, "Pending")
            progress(protocol, "Creating")
            for expected in inventory:
                assert protocol.next()["event"] == expected
            assert protocol.next()["event"] == "test_blank_roster_held"
            if eof:
                protocol.child.stdin.close()
            else:
                assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
            progress(protocol, "Stopping")
            assert protocol.child.poll() is None
            (stage / "release-startup").touch()
            # A roster update already queued by native adoption can settle as the EDT drains.
            event = protocol.next()
            if event["event"] == "player_connected":
                event = protocol.next()
            assert event["event"] == "application_startup" and event["data"]["campaignState"] == "Cancelled", event
        assert not any(json.loads(frame).get("event") == "ready" for frame in protocol.observed)

    with session("native-partial-before-adoption", [], blank_probe="pre-adoption-failure") as (protocol, _):
        assert protocol.next()["event"] == "test_native_pre_adoption_cleanup"

    with session("blank-startup-missing-map-asset", arguments, expected_exit=1,
                 blank_probe="missing-map-asset") as (protocol, stage):
        progress(protocol, "Pending")
        progress(protocol, "Creating")
        for expected in transitions:
            assert protocol.next()["event"] == expected
        progress(protocol, "Failed", "map_load_failed")
        assert protocol.next()["event"] == "runtime_error"
        assert digest(stage / "data/resource/Default/Textures/Grass.png") == GRASS_SHA
    sequenced(protocol, ["application_startup", "application_startup", *transitions,
                         "application_startup", "runtime_error"])

    with session("blank-startup-shutdown-during-map-load", arguments,
                 blank_probe="hold-map-load") as (protocol, stage):
        progress(protocol, "Pending")
        progress(protocol, "Creating")
        for expected in transitions:
            assert protocol.next()["event"] == expected
        assert protocol.next()["event"] == "test_blank_image_completion_held"
        assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
        progress(protocol, "Stopping")
        assert protocol.child.poll() is None
        (stage / "release-startup").touch()
        progress(protocol, "Cancelled")
    sequenced(protocol, ["application_startup", "application_startup", *transitions,
                         "test_blank_image_completion_held", "application_startup", "application_startup"])

    with session("native-player-zone-transitions", [], blank_probe="player-transitions") as (protocol, _):
        event = protocol.next()
        assert event["event"] == "test_native_player_transitions" and event["loaded"] == [False, True]
        assert event["released"] and re.fullmatch(r"[0-9A-Fa-f]{32}", event["modelZone"])

    for fault in ("texture", "factory", "installation"):
        with session(f"blank-startup-{fault}-failure", arguments, expected_exit=1,
                     blank_probe=f"{fault}-failure", bad_texture=fault == "texture") as (protocol, stage):
            progress(protocol, "Pending")
            progress(protocol, "Creating")
            phase = "installation" if fault == "installation" else "preparation"
            progress(protocol, "Failed", f"campaign_{phase}_failed")
            assert protocol.next()["event"] == "runtime_error"
            if fault == "texture":
                assert not (stage / "data/resource").exists()
            else:
                assert digest(stage / "data/resource/Default/Textures/Grass.png") == GRASS_SHA
        sequenced(protocol, ["application_startup"] * 3 + ["runtime_error"])

    with session("blank-startup-during-preparation-shutdown", arguments,
                 blank_probe="hold-preparation") as (protocol, stage):
        progress(protocol, "Pending")
        progress(protocol, "Creating")
        assert protocol.next()["event"] == "test_blank_preparation_held"
        assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
        progress(protocol, "Stopping")
        assert protocol.child.poll() is None
        (stage / "release-startup").touch()
        progress(protocol, "Cancelled")
    sequenced(protocol, ["application_startup", "application_startup", "test_blank_preparation_held",
                         "application_startup", "application_startup"])

    for action in ("shutdown", "eof", "interrupt"):
        with session(f"blank-startup-during-install-{action}", arguments, expected_exit=int(action == "interrupt"),
                     blank_probe="interrupt" if action == "interrupt" else "hold") as (protocol, stage):
            progress(protocol, "Pending")
            progress(protocol, "Creating")
            assert protocol.next()["event"] == "test_blank_install_held"
            if action == "interrupt":
                progress(protocol, "Failed", "startup_interrupted")
            else:
                assert protocol.request("status", "get_status")["result"]["campaignState"] == "Creating"
                unavailable = protocol.request("campaign", "get_campaign_info")
                assert unavailable["error"]["code"] == "state_unavailable"
                if action == "shutdown":
                    assert protocol.request("stop", "shutdown")["result"] == {"accepted": True}
                else:
                    protocol.child.stdin.close()
                progress(protocol, "Stopping")
            assert protocol.child.poll() is None
            (stage / "release-startup").touch()
            if action == "interrupt":
                assert protocol.next()["event"] == "runtime_error"
            else:
                progress(protocol, "Cancelled")
        sequenced(protocol, ["application_startup", "application_startup", "test_blank_install_held",
                             "application_startup", "runtime_error" if action == "interrupt" else "application_startup"])

    for label, options in (("unknown", ["--startup", "unsupported"]),
                           ("duplicate", ["--startup", "blank-campaign"] * 2)):
        with session(f"blank-startup-{label}-option", ["--mode", "application", *options],
                     expected_exit=1) as (protocol, _):
            assert protocol.next() == dict(event="runtime_error", version=1,
                                            data=dict(reason="IllegalArgumentException"))
        sequenced(protocol, ["runtime_error"])


def campaign_library_cases(session, evidence):
    mode = ["--mode", "application"]
    namespace = "org.headless.campaign"
    version = "1.0.0"

    def write_fixture(path, **fields):
        with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED) as archive:
            manifest = dict(name="Detached preparation fixture", namespace=namespace,
                            version=version, allowsUriAccess=False) | fields
            archive.writestr("library.json", json.dumps(manifest))
            archive.writestr("library/mtscript/public/probe.mts", '[r: "headless-preparation-marker"]\n')

    def startup(path, sha):
        return mode + ["--library-input", str(path), "--library-sha256", sha,
                       "--library-namespace", namespace, "--library-version", version]

    def ok(protocol, op, **parameters):
        response = protocol.request(op, op, **parameters)
        assert response["success"], response
        return response["result"]

    def reject(protocol, op, code, **parameters):
        response = protocol.request(op, op, **parameters)
        assert response["error"]["code"] == code, response
        return response["error"]

    def create(protocol, previous=None):
        arguments = {} if previous is None else {"expectedCampaignId": previous}
        protocol.send("campaign", "create_campaign", **arguments)
        event = protocol.next()
        assert event["event"] == ("campaign_initialized" if previous is None else "campaign_changed"), event
        response = protocol.next()
        assert response["id"] == "campaign" and response["result"] == event["data"], response
        return response["result"]["id"]

    def start(protocol):
        ready = protocol.next()
        assert ready["event"] == "ready" and ready["data"]["state"] == "ApplicationReady"
        return ready["data"]

    def stop(protocol):
        assert ok(protocol, "shutdown") == {"accepted": True}

    def check_scope(name):
        trace = (evidence / f"{name}.class-init.log").read_text(encoding="utf-8")
        classes = {cls.rsplit("/", 1)[-1] for cls in re.findall(r"Initializing '([^']+)'", trace)}
        assert not classes.intersection({"JSScriptEngine", "UserDefinedMacroFunctions", "MapToolFrame",
                                          "ZoneRenderer", "ServerCommandClientImpl", "OfflineLibraryActivation"})
        return classes

    with tempfile.TemporaryDirectory(prefix="headless-campaign-library-input-") as fixture_dir:
        fixture = Path(fixture_dir) / "archive.mtlib"
        write_fixture(fixture)
        sha = digest(fixture).upper()
        # Native asset identity is a content key. SHA-256 is the independent launch authorization.
        key = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()

        def identity(campaign, sha256=sha):
            return dict(campaignId=campaign, namespace=namespace, version=version, sha256=sha256)

        def discover(protocol, campaign, state):
            found = ok(protocol, "list_library_references")
            assert found["campaignId"] == campaign and "net.rptools.simpleStatSheet" in found["builtInNamespaces"]
            assert found["tokenNamespaces"] == []
            assert found["authorizedArchives"] == [dict(namespace=namespace, version=version,
                                                         sha256=sha, state=state)]
            return found["builtInNamespaces"]

        def prepared(campaign):
            return dict(**identity(campaign), state="prepared", prepared=True, registered=False,
                        initialized=False, name="Detached preparation fixture", assetKey=key, storedMacros=["probe"])

        name = "campaign-library-replacement"
        with session(name, startup(fixture, sha), scoped_asset_key=key) as (protocol, stage):
            status = start(protocol)
            reject(protocol, "list_library_references", "state_unavailable")
            a = create(protocol)
            initial = discover(protocol, a, "authorized")
            reject(protocol, "prepare_library", "library_not_authorized",
                   **(identity(a) | {"namespace": "org.headless.unknown"}))
            reject(protocol, "prepare_library", "invalid_request", **identity(a), path=str(fixture))
            reject(protocol, "get_prepared_library", "library_not_prepared", **identity(a))
            assert ok(protocol, "prepare_library", **identity(a)) == prepared(a)
            assert ok(protocol, "prepare_library", **identity(a)) == prepared(a)
            assert ok(protocol, "get_prepared_library", **identity(a)) == prepared(a)
            assert ok(protocol, "list_prepared_libraries") == [prepared(a)]
            reject(protocol, "activate_prepared_library", "unsupported_operation")
            assert not list((stage / "data").glob("offline-library-*"))
            b = create(protocol, a)
            assert a != b and ok(protocol, "list_prepared_libraries") == []
            reject(protocol, "get_prepared_library", "state_unavailable", **identity(a))
            assert discover(protocol, b, "authorized") == initial
            assert ok(protocol, "prepare_library", **identity(b)) == prepared(b)
            assert discover(protocol, b, "prepared") == initial
            assert ok(protocol, "get_status") == status and protocol.child.poll() is None
            assert digest(fixture).upper() == sha
            stop(protocol)
        assert "AddOnLibraryImporter" in check_scope(name)

        name = "campaign-library-stale-worker"
        with session(name, startup(fixture, sha), hold_preparation=True, scoped_asset_key=key) as (protocol, _):
            start(protocol)
            a = create(protocol)
            protocol.send("held", "prepare_library", **identity(a))
            assert protocol.next()["event"] == "test_preparation_held"
            reject(protocol, "prepare_library", "preparation_in_progress", **identity(a))
            assert ok(protocol, "list_prepared_libraries") == []
            b = create(protocol, a)
            stale = protocol.next()
            assert stale["id"] == "held" and stale["error"]["code"] == "state_unavailable", stale
            assert ok(protocol, "list_prepared_libraries") == []
            assert ok(protocol, "prepare_library", **identity(b)) == prepared(b)
            stop(protocol)
        check_scope(name)

        name = "campaign-library-shutdown-pending"
        with session(name, startup(fixture, sha), hold_preparation=True, scoped_asset_key=key) as (protocol, stage):
            start(protocol)
            a = create(protocol)
            protocol.send("held", "prepare_library", **identity(a))
            assert protocol.next()["event"] == "test_preparation_held"
            assert not list((stage / "data").glob("offline-library-*"))
            stop(protocol)
        assert not any(json.loads(line).get("id") == "held" for line in protocol.observed)
        check_scope(name)
        with session("campaign-library-activation-refused", startup(fixture, sha), expected_exit=1,
                     extra_env={"MAPTOOL_OFFLINE_ACTIVATION_APPROVAL": "0" * 64}) as (protocol, _):
            assert protocol.next() == dict(event="runtime_error", version=1,
                                           data={"reason": "IllegalArgumentException"})

        invalid = Path(fixture_dir) / "invalid.mtlib"
        invalid.write_bytes(b"not a library ZIP")
        bad_entry = Path(fixture_dir) / "bad-metadata.mtlib"
        write_fixture(bad_entry, authors=17)
        for name, path, fingerprint, failure in (
            ("campaign-library-missing", fixture.with_name("missing.mtlib"), sha, "IOException"),
            ("campaign-library-digest", fixture, "0" * 64, "IOException"),
            ("campaign-library-invalid", invalid, digest(invalid).upper(), "ZipException"),
            ("campaign-library-import-error", bad_entry, digest(bad_entry).upper(), "InvalidProtocolBufferException"),
        ):
            with session(name, startup(path, fingerprint)) as (protocol, stage):
                status = start(protocol)
                a = create(protocol)
                error = reject(protocol, "prepare_library", "preparation_failed", **identity(a, fingerprint))
                assert error["failureType"] == failure, error
                assert ok(protocol, "list_prepared_libraries") == []
                assert ok(protocol, "get_campaign_info")["id"] == a and ok(protocol, "get_status") == status
                assert not list((stage / "data").glob("offline-library-*"))
                stop(protocol)
            check_scope(name)


def campaign_registration_cases(session, evidence):
    namespace = "org.headless.registration"
    version = "1.0.0"
    macro = '[r: "registration fixture text"]\n'

    def ok(protocol, op, **parameters):
        response = protocol.request(op, op, **parameters)
        assert response["success"], response
        return response["result"]

    def reject(protocol, op, code, **parameters):
        response = protocol.request(op, op, **parameters)
        assert response["error"]["code"] == code, response
        return response["error"]

    def ready(protocol):
        message = protocol.next()
        assert message["event"] == "ready" and message["data"]["state"] == "ApplicationReady"
        return message["data"]

    def campaign(protocol, previous=None):
        options = {} if previous is None else {"expectedCampaignId": previous}
        protocol.send("new", "create_campaign", **options)
        event = protocol.next()
        assert event["event"] == ("campaign_initialized" if previous is None else "campaign_changed"), event
        response = protocol.next()
        assert response["id"] == "new" and response["result"] == event["data"], response
        return response["result"]["id"]

    def stop(protocol):
        assert ok(protocol, "shutdown") == {"accepted": True}

    with tempfile.TemporaryDirectory(prefix="headless-registration-input-") as fixture_dir:
        archive = Path(fixture_dir) / "registration.mtlib"
        with zipfile.ZipFile(archive, "x", compression=zipfile.ZIP_DEFLATED) as fixture:
            fixture.writestr("library.json", json.dumps(dict(name="Registration fixture", namespace=namespace,
                                                             version=version, allowsUriAccess=False)))
            fixture.writestr("library/mtscript/public/probe.mts", macro)

        def startup(path):
            return ["--mode", "application", "--library-input", str(path), "--library-sha256", digest(path).upper(),
                    "--library-namespace", namespace, "--library-version", version]

        def prepare_args(campaign_id, path=archive):
            return dict(campaignId=campaign_id, sha256=digest(path).upper(), namespace=namespace, version=version)

        key = hashlib.md5(archive.read_bytes(), usedforsecurity=False).hexdigest()

        def identity(campaign_id):
            return prepare_args(campaign_id) | {"assetKey": key}

        def register(protocol, campaign_id):
            result = ok(protocol, "register_prepared_library", **identity(campaign_id))
            assert all(result[k] == v for k, v in identity(campaign_id).items()), result
            assert result["state"] == "registered" and result["registered"] and result["nativeInitializationComplete"]
            assert not result["initialized"]
            return result

        def macros(protocol):
            return ok(protocol, "list_macros", scope="addon", namespace=namespace)["macros"]

        name = "campaign-native-registration"
        with session(name, startup(archive), registration_probe="observe") as (protocol, stage):
            status = ready(protocol)
            a = campaign(protocol)
            shared = ok(protocol, "list_library_references")["builtInNamespaces"]
            reject(protocol, "register_prepared_library", "library_not_prepared", **identity(a))
            prepared = ok(protocol, "prepare_library", **prepare_args(a))
            assert prepared["assetKey"] == key and not prepared["registered"]
            reject(protocol, "register_prepared_library", "state_unavailable", **identity("0" * 32))
            reject(protocol, "register_prepared_library", "library_not_authorized",
                   **(identity(a) | {"assetKey": "0" * 32}))
            reject(protocol, "register_prepared_library", "library_not_authorized",
                   **(identity(a) | {"sha256": "0" * 64}))
            before = ok(protocol, "list_functions", kind="javascript")
            assert macros(protocol) == []
            registered = register(protocol, a)
            assert register(protocol, a) == registered
            definition, = macros(protocol)
            assert definition["assetKey"] == key and definition["name"] == "probe"
            loaded = ok(protocol, "inspect_macro", **definition)
            assert loaded["identity"] == definition and any(v == macro for v in loaded["definition"].values()), loaded
            assert ok(protocol, "list_functions", kind="javascript") == before
            assert ok(protocol, "dispose_library", **identity(a))["state"] == "disposed"
            assert ok(protocol, "get_campaign_info")["id"] == a and macros(protocol) == []
            reject(protocol, "dispose_library", "library_not_prepared", **identity(a))
            assert ok(protocol, "list_prepared_libraries") == []
            ok(protocol, "prepare_library", **prepare_args(a))
            register(protocol, a)
            b = campaign(protocol, a)
            assert a != b and macros(protocol) == [] and ok(protocol, "list_prepared_libraries") == []
            reject(protocol, "register_prepared_library", "state_unavailable", **identity(a))
            assert ok(protocol, "list_library_references")["builtInNamespaces"] == shared
            assert ok(protocol, "get_status") == status and protocol.child.poll() is None
            ok(protocol, "prepare_library", **prepare_args(b))
            register(protocol, b)
            assert not list((stage / "data").glob("offline-library-*"))
            stop(protocol)
        diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
        assert diagnostics.count("REGISTRATION native=true context=true resolver=true flagCleared=true") == 3
        assert diagnostics.count("DISPOSAL context=false resolver=true") == 3
        assert "DISPOSAL context=false resolver=true unrelated=true" in diagnostics
        assert diagnostics.count("RETIRED namespace=false") == 3 and "RETIRED namespace=true" not in diagnostics

        name = "campaign-registration-pending"
        with session(name, startup(archive), registration_probe="hold") as (protocol, _):
            status = ready(protocol)
            a = campaign(protocol)
            ok(protocol, "prepare_library", **prepare_args(a))
            protocol.send("held", "register_prepared_library", **identity(a))
            assert protocol.next()["event"] == "test_registration_held"
            assert ok(protocol, "get_status") == status
            reject(protocol, "create_campaign", "registration_in_progress", expectedCampaignId=a)
            completed = protocol.next()
            assert completed["id"] == "held" and completed["result"]["campaignId"] == a, completed
            b = campaign(protocol, a)
            assert ok(protocol, "get_campaign_info")["id"] == b and macros(protocol) == []
            stop(protocol)
        diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
        assert "DISPOSAL context=false resolver=true unrelated=true" in diagnostics

        name = "campaign-registration-shutdown-pending"
        with session(name, startup(archive), registration_probe="hold") as (protocol, _):
            ready(protocol)
            a = campaign(protocol)
            ok(protocol, "prepare_library", **prepare_args(a))
            protocol.send("held", "register_prepared_library", **identity(a))
            assert protocol.next()["event"] == "test_registration_held"
            stop(protocol)
        assert not any(json.loads(line).get("id") == "held" for line in protocol.observed)
        diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
        assert "DISPOSAL context=false resolver=true unrelated=true" in diagnostics
        assert "RETIRED namespace=false" in diagnostics

        name = "campaign-registration-context-conflict"
        with session(name, startup(archive), registration_probe="collision") as (protocol, _):
            status = ready(protocol)
            a = campaign(protocol)
            ok(protocol, "prepare_library", **prepare_args(a))
            error = reject(protocol, "register_prepared_library", "registration_failed", **identity(a))
            assert error["failureType"] == "IllegalStateException" and "context name" in error["message"], error
            assert macros(protocol) == [] and ok(protocol, "get_campaign_info")["id"] == a
            assert ok(protocol, "get_status") == status
            stop(protocol)
        assert "COLLISION originalContext=true" in (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")

        for name, content in (("campaign-registration-invalid-archive", b"not an archive"),):
            invalid = Path(fixture_dir) / "invalid.mtlib"
            invalid.write_bytes(content)
            with session(name, startup(invalid)) as (protocol, _):
                ready(protocol)
                a = campaign(protocol)
                reject(protocol, "prepare_library", "preparation_failed", **prepare_args(a, invalid))
                reject(protocol, "register_prepared_library", "library_not_prepared",
                       **(prepare_args(a, invalid) | {"assetKey": key}))
                assert macros(protocol) == []
                stop(protocol)


def campaign_linked_initialization_cases(session, evidence):
    namespace = "org.headless.linkedinit"
    files = {
        "library.json": "{\"name\":\"Reviewed linked init\",\"namespace\":\"org.headless.linkedinit\",\"version\":\"1.0.0\",\"allowsUriAccess\":true}\n",
        "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"mts\":\"start\"}]}\n",
        "library/mtscript/public/start.mts": "[h: seed = 41]\n[h: value = js.evalURI(\"addon:org.headless.linkedinit\", \"lib://org.headless.linkedinit/calculate.js\")]\n[h: setLibProperty(\"result\", value, \"org.headless.linkedinit\")]\n",
        "library/public/calculate.js": "Number(MTScript.getVariable(\"seed\")) + 1;\n",
        "failure": "if (Number(MTScript.getVariable(\"seed\")) !== 41) throw new Error(\"resolver mismatch\");\nthrow new Error(\"reviewed-linked-failure\");\n"
    }
    failure = files.pop("failure")
    resource = "library/public/calculate.js"

    def write(path, source):
        with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_STORED) as fixture:
            for name, text in (files | {resource: source}).items():
                fixture.writestr(zipfile.ZipInfo(name), text.encode())

    def ok(peer, op, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["success"], reply
        return reply["result"]

    def error(peer, op, code, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["error"]["code"] == code, reply
        return reply["error"]

    def create(peer, previous=None):
        params = {} if previous is None else dict(expectedCampaignId=previous)
        peer.send("campaign", "create_campaign", **params)
        event = peer.next()
        assert event["event"] == ("campaign_initialized" if previous is None else "campaign_changed"), event
        reply = peer.next()
        assert reply["id"] == "campaign" and reply["result"] == event["data"], reply
        return reply["result"]["id"]

    def md5(blob):
        return hashlib.md5(blob, usedforsecurity=False).hexdigest()

    with tempfile.TemporaryDirectory(prefix="headless-linked-fixture-") as inputs:
        for name, source, probe in (
            ("linked-success-replacement", files[resource], "hold"),
            ("linked-native-failure", failure, "observe"),
            ("linked-unreviewed-source", files[resource] + "// changed\n", "observe"),
        ):
            fixture = Path(inputs) / (name + ".mtlib")
            write(fixture, source)
            sha = digest(fixture).upper()
            key = md5(fixture.read_bytes())
            args = ["--mode", "application", "--library-input", str(fixture), "--library-sha256", sha,
                    "--library-namespace", namespace, "--library-version", "1.0.0"]
            with session(name, args, registration_probe=probe, registration_namespace=namespace,
                         scoped_asset_key=key) as (peer, stage):
                ready = peer.next()
                assert ready["event"] == "ready"
                a = create(peer)
                bundled = ok(peer, "list_library_references")["builtInNamespaces"]
                functions = ok(peer, "list_functions", kind="javascript")
                target = dict(campaignId=a, sha256=sha, namespace=namespace, version="1.0.0")
                identity = target | {"assetKey": key}
                if name == "linked-unreviewed-source":
                    error(peer, "prepare_library", "preparation_failed", **target)
                    assert ok(peer, "list_prepared_libraries") == []
                else:
                    prepared = ok(peer, "prepare_library", **target)
                    assert prepared["assetKey"] == key and prepared["storedMacros"] == ["start"]
                    assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                    if probe == "hold":
                        peer.send("pending", "register_prepared_library", **identity)
                        held = peer.next()
                        assert held.get("event") == "test_registration_held", held
                        assert ok(peer, "get_status") == ready["data"]
                        error(peer, "create_campaign", "registration_in_progress", expectedCampaignId=a)
                        completed = peer.next()
                        assert completed["id"] == "pending" and completed["success"], completed
                        result = completed["result"]
                        assert all(result[key] == value for key, value in identity.items()), result
                        assert all(result[field] for field in ("registered", "contextCreated", "callbackEntered",
                                                               "nativeInitializationComplete")), result
                        callback = result["callback"]
                        assert callback == dict(callback="onFirstInit", state="completed", edt=True,
                                                contextObserved=True, resolverRestored=True,
                                                linkedAssetKey=md5(source.encode()),
                                                writes=[dict(namespace=namespace, property="result",
                                                             type="LONG", value=42)]), callback
                        assert ok(peer, "register_prepared_library", **identity) == completed["result"]
                        b = create(peer, a)
                        assert ok(peer, "list_prepared_libraries") == []
                        assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                        error(peer, "register_prepared_library", "state_unavailable", **identity)
                        assert ok(peer, "get_campaign_info")["id"] == b
                    else:
                        details = error(peer, "register_prepared_library", "registration_failed", **identity)
                        assert details["failureType"] == "PolyglotException", details
                        assert details["nativeMessage"] == "reviewed-linked-failure", details
                        callback = details["callback"]
                        assert callback == dict(callback="onFirstInit", state="failed", edt=True,
                                                contextObserved=True, resolverRestored=True,
                                                linkedAssetKey=md5(source.encode()), writes=[]), callback
                        assert ok(peer, "list_prepared_libraries") == []
                        assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                        assert ok(peer, "get_campaign_info")["id"] == a
                assert ok(peer, "list_library_references")["builtInNamespaces"] == bundled
                assert ok(peer, "list_functions", kind="javascript") == functions
                assert ok(peer, "get_status") == ready["data"]
                assert not list((stage / "data").glob("offline-library-*"))
                assert ok(peer, "shutdown") == {"accepted": True}
            diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
            if name != "linked-unreviewed-source":
                assert "DISPOSAL context=false resolver=true unrelated=true" in diagnostics, diagnostics
            if name == "linked-success-replacement":
                assert "REGISTRATION native=true context=true resolver=true flagCleared=true" in diagnostics
                assert "RETIRED namespace=false" in diagnostics
            if name == "linked-native-failure":
                assert "org.graalvm.polyglot.PolyglotException reviewed-linked-failure" in diagnostics


def campaign_repeated_initialization_cases(session, evidence, direct_javascript=False):
    namespace = "org.headless.repeatedinit"
    files = {
    "library.json": "{\"name\":\"Reviewed repeated init\",\"namespace\":\"org.headless.repeatedinit\",\"version\":\"1.0.0\",\"allowsUriAccess\":true}\n",
    "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"mts\":\"first\"},{\"name\":\"onInit\",\"mts\":\"init\"}]}\n",
    "library/mtscript/public/first.mts": "[h: setLibProperty(\"first\", 7, \"org.headless.repeatedinit\")]\n",
    "library/mtscript/public/init.mts": "[h: firstValue = getLibProperty(\"first\", \"org.headless.repeatedinit\")]\n[h: runs = getLibProperty(\"runs\", \"org.headless.repeatedinit\")]\n[h: nextRun = js.evalURI(\"addon:org.headless.repeatedinit\", \"lib://org.headless.repeatedinit/calculate.js\")]\n[h: setLibProperty(\"runs\", nextRun, \"org.headless.repeatedinit\")]\n",
    "library/public/calculate.js": "if (Number(MTScript.getVariable(\"firstValue\")) !== 7) throw new Error(\"first value mismatch\");\nNumber(MTScript.getVariable(\"runs\")) + 1;\n",
    "failure": "if (Number(MTScript.getVariable(\"firstValue\")) !== 7) throw new Error(\"first value mismatch\");\nNumber(MTScript.getVariable(\"runs\"));\nthrow new Error(\"reviewed-on-init-failure\");\n"
}
    resource = "library/public/calculate.js"
    prefix = "repeated-init"
    failure_marker = "reviewed-on-init-failure"
    if direct_javascript:
        namespace = "org.headless.jsinit"
        resource = "library/public/init.js"
        prefix = "javascript-init"
        failure_marker = "reviewed-js-init-failure"
        files = {
            "library.json": "{\"name\":\"Reviewed JavaScript init\",\"namespace\":\"org.headless.jsinit\",\"version\":\"1.0.0\"}\n",
            "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"mts\":\"first\"},{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}\n",
            "library/mtscript/public/first.mts": "[h: setLibProperty(\"first\", 7, \"org.headless.jsinit\")]\n",
            "library/mtscript/public/init.mts": "[h: observed = getLibProperty(\"script\", \"org.headless.jsinit\")]\n[h: setLibProperty(\"seen\", observed, \"org.headless.jsinit\")]\n",
            "library/public/init.js": "{\n  const next = Number(MTScript.evalMacro('[r: getLibProperty(\"script\", \"org.headless.jsinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  MTScript.evalMacro('[h: setLibProperty(\"script\", next, \"org.headless.jsinit\")]');\n}\n",
            "failure": "{\n  const next = Number(MTScript.evalMacro('[r: getLibProperty(\"script\", \"org.headless.jsinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  throw new Error(\"reviewed-js-init-failure\");\n}\n"
        }
    failure = files.pop("failure")

    def ok(peer, op, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["success"], reply
        return reply["result"]

    def error(peer, op, code, **parameters):
        reply = peer.request(op, op, **parameters)
        assert not reply["success"] and reply["error"]["code"] == code, reply
        return reply["error"]

    def campaign(peer, previous=None):
        parameters = {} if previous is None else dict(expectedCampaignId=previous)
        peer.send("campaign", "create_campaign", **parameters)
        observed = peer.next()
        event = "campaign_initialized" if previous is None else "campaign_changed"
        assert observed["event"] == event, observed
        reply = peer.next()
        assert reply["id"] == "campaign" and reply["success"] and reply["result"] == observed["data"], reply
        return reply["result"]["id"]

    def md5(data):
        return hashlib.md5(data, usedforsecurity=False).hexdigest()

    def value(property, number):
        return dict(namespace=namespace, property=property, type="LONG", value=number)

    def callback(event, writes, asset="", failed=False):
        result = dict(callback=event, state="failed" if failed else "completed", edt=True,
                      needsInit=event == "onFirstInit", contextObserved=bool(asset),
                      resolverRestored=True, linkedAssetKey=asset, writes=writes)
        if direct_javascript:
            result["language"] = "javascript" if asset else "mtscript"
            if asset:
                result["resource"] = "public/init.js"
        return result

    with tempfile.TemporaryDirectory(prefix="headless-repeat-fixture-") as inputs:
        for name, source in ((prefix + "-campaigns", files[resource]),
                             (prefix + "-failure", failure)):
            fixture = Path(inputs) / (name + ".mtlib")
            with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
                for path, text in (files | {resource: source}).items():
                    archive.writestr(zipfile.ZipInfo(path), text.encode())
            sha = digest(fixture).upper()
            asset = md5(fixture.read_bytes())
            linked_asset = md5(source.encode())
            args = ["--mode", "application", "--library-input", str(fixture), "--library-sha256", sha,
                    "--library-namespace", namespace, "--library-version", "1.0.0"]

            def prepare(peer, campaign_id):
                identity = dict(campaignId=campaign_id, sha256=sha, namespace=namespace, version="1.0.0")
                prepared = ok(peer, "prepare_library", **identity)
                assert prepared["assetKey"] == asset and prepared["storedMacros"] == ["first", "init"], prepared
                return identity | {"assetKey": asset}

            first = value("first", 7)
            first_callback = callback("onFirstInit", [first])

            def check(result, identity, runs, repeated=False):
                assert all(result[field] == expected for field, expected in identity.items()), result
                assert all(result[field] for field in ("registered", "contextCreated", "callbackEntered",
                                                       "nativeInitializationComplete")), result
                run = value("script" if direct_javascript else "runs", runs)
                events = [callback("onInit", [run], linked_asset)]
                data = [first, run]
                if direct_javascript:
                    seen = value("seen", runs)
                    events.append(callback("onInit", [seen]))
                    data.append(seen)
                if not repeated:
                    events.insert(0, first_callback)
                assert result["initialization"] == dict(callbacks=events, datastore=data,
                                                        contextRecreated=repeated), result

            with session(name, args, registration_probe="observe" if source == failure else "repeat-hold",
                         registration_namespace=namespace, scoped_asset_key=asset) as (peer, stage):
                ready = peer.next()
                assert ready["event"] == "ready", ready
                a = campaign(peer)
                bundled = ok(peer, "list_library_references")["builtInNamespaces"]
                functions = ok(peer, "list_functions", kind="javascript")
                identity = prepare(peer, a)
                error(peer, "reregister_prepared_library", "reregistration_unavailable", **identity)
                if source == failure:
                    details = error(peer, "register_prepared_library", "registration_failed", **identity)
                    assert details["failureType"] == "PolyglotException", details
                    assert details["nativeMessage"] == failure_marker, details
                    assert details["initialization"] == dict(
                        callbacks=[first_callback, callback("onInit", [], linked_asset, failed=True)],
                        datastore=[first], contextRecreated=False), details
                    assert ok(peer, "get_campaign_info")["id"] == a
                else:
                    registered = ok(peer, "register_prepared_library", **identity)
                    check(registered, identity, 1)
                    assert ok(peer, "register_prepared_library", **identity) == registered
                    error(peer, "reregister_prepared_library", "library_not_authorized",
                          **(identity | {"assetKey": "0" * 32}))
                    peer.send("repeat", "reregister_prepared_library", **identity)
                    held = peer.next()
                    assert held.get("event") == "test_registration_held", held
                    assert ok(peer, "get_status") == ready["data"]
                    error(peer, "create_campaign", "registration_in_progress", expectedCampaignId=a)
                    completed = peer.next()
                    assert completed["id"] == "repeat" and completed["success"], completed
                    repeated = completed["result"]
                    check(repeated, identity, 2, repeated=True)
                    assert ok(peer, "register_prepared_library", **identity) == repeated
                    b = campaign(peer, a)
                    assert b != a
                    assert ok(peer, "list_prepared_libraries") == []
                    error(peer, "reregister_prepared_library", "state_unavailable", **identity)
                    identity_b = prepare(peer, b)
                    check(ok(peer, "register_prepared_library", **identity_b), identity_b, 1)
                    assert ok(peer, "dispose_library", **identity_b)["state"] == "disposed"
                assert ok(peer, "list_prepared_libraries") == []
                assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                assert ok(peer, "list_library_references")["builtInNamespaces"] == bundled
                assert ok(peer, "list_functions", kind="javascript") == functions
                assert ok(peer, "get_status") == ready["data"]
                assert not list((stage / "data").glob("offline-library-*"))
                assert ok(peer, "shutdown") == {"accepted": True}
            diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
            removal = "DISPOSAL context=false resolver=true unrelated=true"
            if direct_javascript:
                isolation = "JS_ISOLATION generalContext=false resolverLeaked=false"
                assert diagnostics.count(isolation) == (1 if source == failure else 6), diagnostics
            if source == failure:
                assert diagnostics.count(removal) == 1, diagnostics
                assert f"org.graalvm.polyglot.PolyglotException {failure_marker}" in diagnostics
            else:
                assert diagnostics.count(removal) == 3, diagnostics
                assert diagnostics.count("REGISTRATION native=true context=true resolver=true flagCleared=true") == 3
                assert diagnostics.count("RETIRED namespace=true") == 1, diagnostics
                assert diagnostics.count("RETIRED namespace=false") == 2, diagnostics
                assert "REPLACED librarySame=true storeSame=true oldContextClosed=true" in diagnostics
                assert "REPLACED librarySame=false storeSame=false oldContextClosed=true" in diagnostics
                assert "FINAL contextClosed=true" in diagnostics


def javascript_first_initialization_sources():
    return {
        "library.json": "{\"name\":\"Reviewed JavaScript first init\",\"namespace\":\"org.headless.jsfirstinit\",\"version\":\"1.0.0\"}\n",
        "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"js\":\"public/init.js\",\"mts\":\"first\"},{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}\n",
        "library/mtscript/public/first.mts": "[h: observed = getLibProperty(\"jsFirst\", \"org.headless.jsfirstinit\")]\n[h: setLibProperty(\"mtsFirst\", observed + 1, \"org.headless.jsfirstinit\")]\n",
        "library/mtscript/public/init.mts": "[h: observed = getLibProperty(\"jsInit\", \"org.headless.jsfirstinit\")]\n[h: setLibProperty(\"mtsInit\", observed, \"org.headless.jsfirstinit\")]\n",
        "library/public/init.js": "{\n  const first = Number(MTScript.evalMacro('[r: getLibProperty(\"mtsFirst\", \"org.headless.jsfirstinit\")]')) === 0;\n  const next = first ? 11 : Number(MTScript.evalMacro('[r: getLibProperty(\"jsInit\", \"org.headless.jsfirstinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  if (first) {\n    MTScript.evalMacro('[h: setLibProperty(\"jsFirst\", next, \"org.headless.jsfirstinit\")]');\n  } else {\n    MTScript.evalMacro('[h: setLibProperty(\"jsInit\", next, \"org.headless.jsfirstinit\")]');\n  }\n}\n",
        "failure": "{\n  const first = Number(MTScript.evalMacro('[r: getLibProperty(\"mtsFirst\", \"org.headless.jsfirstinit\")]')) === 0;\n  const next = first ? 11 : Number(MTScript.evalMacro('[r: getLibProperty(\"jsInit\", \"org.headless.jsfirstinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  if (first) throw new Error(\"reviewed-js-first-init-failure\");\n  if (first) {\n    MTScript.evalMacro('[h: setLibProperty(\"jsFirst\", next, \"org.headless.jsfirstinit\")]');\n  } else {\n    MTScript.evalMacro('[h: setLibProperty(\"jsInit\", next, \"org.headless.jsfirstinit\")]');\n  }\n}\n"
    }


def campaign_javascript_first_initialization_cases(session, evidence):
    namespace = "org.headless.jsfirstinit"
    files = javascript_first_initialization_sources()
    resource = "library/public/init.js"
    failure = files.pop("failure")
    failure_marker = "reviewed-js-first-init-failure"

    def ok(peer, op, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["success"], reply
        return reply["result"]

    def error(peer, op, code, **parameters):
        reply = peer.request(op, op, **parameters)
        assert not reply["success"] and reply["error"]["code"] == code, reply
        return reply["error"]

    def campaign(peer, previous=None):
        parameters = {} if previous is None else dict(expectedCampaignId=previous)
        peer.send("campaign", "create_campaign", **parameters)
        event = peer.next()
        expected = "campaign_initialized" if previous is None else "campaign_changed"
        assert event["event"] == expected, event
        reply = peer.next()
        assert reply["id"] == "campaign" and reply["success"] and reply["result"] == event["data"], reply
        return reply["result"]["id"]

    def value(property, number):
        return dict(namespace=namespace, property=property, type="LONG", value=number)

    def callback(event, writes, asset="", failed=False):
        first = event == "onFirstInit"
        result = dict(callback=event, language="javascript" if asset else "mtscript",
                      state="failed" if failed else "completed", edt=True,
                      needsInit=first, needsInitAfter=first, contextObserved=bool(asset),
                      resolverRestored=True, linkedAssetKey=asset, writes=writes)
        if asset:
            result["resource"] = "public/init.js"
        return result

    with tempfile.TemporaryDirectory(prefix="headless-js-first-fixture-") as inputs:
        for name, source in (("javascript-first-campaigns", files[resource]),
                             ("javascript-first-failure", failure)):
            fixture = Path(inputs) / (name + ".mtlib")
            with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
                for path, text in (files | {resource: source}).items():
                    archive.writestr(zipfile.ZipInfo(path), text.encode())
            sha = digest(fixture).upper()
            asset = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()
            linked_asset = hashlib.md5(source.encode(), usedforsecurity=False).hexdigest()
            args = ["--mode", "application", "--library-input", str(fixture), "--library-sha256", sha,
                    "--library-namespace", namespace, "--library-version", "1.0.0"]

            def prepare(peer, campaign_id):
                identity = dict(campaignId=campaign_id, sha256=sha, namespace=namespace, version="1.0.0")
                prepared = ok(peer, "prepare_library", **identity)
                assert prepared["assetKey"] == asset and prepared["storedMacros"] == ["first", "init"], prepared
                return identity | {"assetKey": asset}

            first_js, first_mts = value("jsFirst", 11), value("mtsFirst", 12)

            def check(result, identity, runs, repeated=False):
                assert all(result[field] == expected for field, expected in identity.items()), result
                assert all(result[field] for field in ("registered", "contextCreated", "callbackEntered",
                                                       "nativeInitializationComplete")), result
                init_js, init_mts = value("jsInit", runs), value("mtsInit", runs)
                events = [callback("onInit", [init_js], linked_asset), callback("onInit", [init_mts])]
                if not repeated:
                    events[:0] = [callback("onFirstInit", [first_js], linked_asset),
                                  callback("onFirstInit", [first_mts])]
                assert result["initialization"] == dict(callbacks=events, needsInit=False,
                                                        datastore=[first_js, first_mts, init_js, init_mts],
                                                        contextRecreated=repeated), result

            def fail(peer, identity):
                details = error(peer, "register_prepared_library", "registration_failed", **identity)
                assert details["failureType"] == "PolyglotException" and details["nativeMessage"] == failure_marker
                assert details["initialization"] == dict(
                    callbacks=[callback("onFirstInit", [], linked_asset, failed=True)],
                    needsInit=True, datastore=[], contextRecreated=False), details
                assert ok(peer, "list_prepared_libraries") == []
                assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                error(peer, "reregister_prepared_library", "library_not_prepared", **identity)
                error(peer, "register_prepared_library", "library_not_prepared", **identity)

            probe = "first-js-failure" if source == failure else "repeat-hold"
            with session(name, args, registration_probe=probe, registration_namespace=namespace,
                         scoped_asset_key=asset) as (peer, stage):
                ready = peer.next()
                assert ready["event"] == "ready", ready
                a = campaign(peer)
                bundled = ok(peer, "list_library_references")["builtInNamespaces"]
                functions = ok(peer, "list_functions", kind="javascript")
                identity = prepare(peer, a)
                if source == failure:
                    fail(peer, identity)
                    fail(peer, prepare(peer, a))
                    b = campaign(peer, a)
                    error(peer, "register_prepared_library", "state_unavailable", **identity)
                    fail(peer, prepare(peer, b))
                else:
                    registered = ok(peer, "register_prepared_library", **identity)
                    check(registered, identity, 1)
                    assert ok(peer, "register_prepared_library", **identity) == registered
                    peer.send("repeat", "reregister_prepared_library", **identity)
                    held = peer.next()
                    assert held.get("event") == "test_registration_held", held
                    assert ok(peer, "get_status") == ready["data"]
                    error(peer, "create_campaign", "registration_in_progress", expectedCampaignId=a)
                    completed = peer.next()
                    assert completed["id"] == "repeat" and completed["success"], completed
                    check(completed["result"], identity, 2, repeated=True)
                    b = campaign(peer, a)
                    assert ok(peer, "list_prepared_libraries") == []
                    error(peer, "reregister_prepared_library", "state_unavailable", **identity)
                    identity_b = prepare(peer, b)
                    check(ok(peer, "register_prepared_library", **identity_b), identity_b, 1)
                    assert ok(peer, "dispose_library", **identity_b)["state"] == "disposed"
                assert b != a
                assert ok(peer, "get_campaign_info")["id"] == b
                assert ok(peer, "list_prepared_libraries") == []
                assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
                assert ok(peer, "list_library_references")["builtInNamespaces"] == bundled
                assert ok(peer, "list_functions", kind="javascript") == functions
                assert ok(peer, "get_status") == ready["data"]
                assert not list((stage / "data").glob("offline-library-*"))
                assert ok(peer, "shutdown") == {"accepted": True}
            diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
            assert diagnostics.count("DISPOSAL context=false resolver=true unrelated=true") == 3, diagnostics
            assert "FINAL contextClosed=true" in diagnostics, diagnostics
            isolation = "JS_ISOLATION generalContext=false resolverLeaked=false"
            if source == failure:
                assert diagnostics.count(isolation) == 3, diagnostics
                assert diagnostics.count(f"org.graalvm.polyglot.PolyglotException {failure_marker}") == 3
                assert diagnostics.count("FAILED_RETIRED contextClosed=true") == 2, diagnostics
                assert diagnostics.count("RETIRED namespace=false") == 3, diagnostics
                assert "REGISTRATION " not in diagnostics, diagnostics
            else:
                assert diagnostics.count(isolation) == 6, diagnostics
                assert diagnostics.count("REGISTRATION native=true context=true resolver=true flagCleared=true") == 3
                assert "REPLACED librarySame=true storeSame=true oldContextClosed=true" in diagnostics
                assert "REPLACED librarySame=false storeSame=false oldContextClosed=true" in diagnostics
                assert diagnostics.count("RETIRED namespace=false") == 2, diagnostics


def campaign_partial_initialization_cases(session, evidence, first_failure=False):
    namespace = "org.headless.jspartialinit"
    probe = "partial-init"
    marker = "reviewed-partial-init-failure"
    files = {
        "library.json": "{\"name\":\"Reviewed partial initialization\",\"namespace\":\"org.headless.jspartialinit\",\"version\":\"1.0.0\"}\n",
        "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"js\":\"public/init.js\",\"mts\":\"first\"},{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}\n",
        "library/mtscript/public/first.mts": "[h: observed = getLibProperty(\"jsFirst\", \"org.headless.jspartialinit\")]\n[h: setLibProperty(\"mtsFirst\", observed + 1, \"org.headless.jspartialinit\")]\n",
        "library/mtscript/public/init.mts": "[h: assert(headlessTestAllowFinalInit(), \"reviewed-partial-init-failure\", 0)]\n[h: observed = getLibProperty(\"jsInit\", \"org.headless.jspartialinit\")]\n[h: setLibProperty(\"mtsInit\", observed, \"org.headless.jspartialinit\")]\n",
        "library/public/init.js": "{\n  const first = Number(MTScript.evalMacro('[r: getLibProperty(\"mtsFirst\", \"org.headless.jspartialinit\")]')) === 0;\n  const next = first ? 11 : Number(MTScript.evalMacro('[r: getLibProperty(\"jsInit\", \"org.headless.jspartialinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  if (first) {\n    MTScript.evalMacro('[h: setLibProperty(\"jsFirst\", next, \"org.headless.jspartialinit\")]');\n  } else {\n    MTScript.evalMacro('[h: setLibProperty(\"jsInit\", next, \"org.headless.jspartialinit\")]');\n  }\n}\n"
    }

    def ok(peer, op, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["success"], reply
        return reply["result"]

    def error(peer, op, code, **parameters):
        reply = peer.request(op, op, **parameters)
        assert not reply["success"] and reply["error"]["code"] == code, reply
        return reply["error"]

    def campaign(peer, previous=None):
        parameters = {} if previous is None else dict(expectedCampaignId=previous)
        peer.send("campaign", "create_campaign", **parameters)
        event = peer.next()
        expected = "campaign_initialized" if previous is None else "campaign_changed"
        assert event["event"] == expected, event
        reply = peer.next()
        assert reply["id"] == "campaign" and reply["success"] and reply["result"] == event["data"], reply
        return reply["result"]["id"]

    def value(property, number):
        return dict(namespace=namespace, property=property, type="LONG", value=number)

    if first_failure:
        namespace = "org.headless.jspartialfirstinit"
        probe = "partial-first-init"
        marker = "reviewed-partial-first-init-failure"
        files = {
            "library.json": "{\"name\":\"Reviewed partial first initialization\",\"namespace\":\"org.headless.jspartialfirstinit\",\"version\":\"1.0.0\"}\n",
            "events.json": "{\"events\":[{\"name\":\"onFirstInit\",\"js\":\"public/init.js\",\"mts\":\"first\"},{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}\n",
            "library/mtscript/public/first.mts": "[h: assert(headlessTestAllowFirstInit(), \"reviewed-partial-first-init-failure\", 0)]\n[h: observed = getLibProperty(\"jsFirst\", \"org.headless.jspartialfirstinit\")]\n[h: setLibProperty(\"mtsFirst\", observed + 1, \"org.headless.jspartialfirstinit\")]\n",
            "library/mtscript/public/init.mts": "[h: observed = getLibProperty(\"jsInit\", \"org.headless.jspartialfirstinit\")]\n[h: setLibProperty(\"mtsInit\", observed, \"org.headless.jspartialfirstinit\")]\n",
            "library/public/init.js": "{\n  const first = Number(MTScript.evalMacro('[r: getLibProperty(\"mtsFirst\", \"org.headless.jspartialfirstinit\")]')) === 0;\n  const next = first ? 11 : Number(MTScript.evalMacro('[r: getLibProperty(\"jsInit\", \"org.headless.jspartialfirstinit\")]')) + 1;\n  MTScript.setVariable(\"next\", next);\n  if (Number(MTScript.getVariable(\"next\")) !== next) throw new Error(\"resolver mismatch\");\n  if (first) {\n    MTScript.evalMacro('[h: setLibProperty(\"jsFirst\", next, \"org.headless.jspartialfirstinit\")]');\n  } else {\n    MTScript.evalMacro('[h: setLibProperty(\"jsInit\", next, \"org.headless.jspartialfirstinit\")]');\n  }\n}\n"
        }
    name = probe + "-recovery"

    with tempfile.TemporaryDirectory(prefix="headless-partial-init-") as inputs:
        fixture = Path(inputs) / "partial-init.mtlib"
        with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
            for path, text in files.items():
                archive.writestr(zipfile.ZipInfo(path), text.encode())
        sha = digest(fixture).upper()
        asset = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()
        linked = hashlib.md5(files["library/public/init.js"].encode(), usedforsecurity=False).hexdigest()
        args = ["--mode", "application", "--library-input", str(fixture), "--library-sha256", sha,
                "--library-namespace", namespace, "--library-version", "1.0.0"]

        def prepare(peer, campaign_id):
            identity = dict(campaignId=campaign_id, sha256=sha, namespace=namespace, version="1.0.0")
            prepared = ok(peer, "prepare_library", **identity)
            assert prepared["state"] == "prepared" and not prepared["registered"], prepared
            assert prepared["assetKey"] == asset and prepared["storedMacros"] == ["first", "init"], prepared
            return identity | {"assetKey": asset}

        def callback(event, javascript, writes, failed=False):
            first = event == "onFirstInit"
            result = dict(callback=event, language="javascript" if javascript else "mtscript",
                          state="failed" if failed else "completed", edt=True,
                          needsInit=first, needsInitAfter=first, contextObserved=javascript,
                          resolverRestored=True, linkedAssetKey=linked if javascript else "",
                          writeSubmitted=bool(writes), writeCompleted=bool(writes), writes=writes)
            if javascript:
                result["resource"] = "public/init.js"
            return result

        first_js, first_mts = value("jsFirst", 11), value("mtsFirst", 12)

        def check_success(result, identity, count, repeated=False):
            assert all(result[field] == expected for field, expected in identity.items()), result
            assert result["state"] == "registered" and result["nativeInitializationComplete"], result
            assert not result["initialized"], result
            init_js, init_mts = value("jsInit", count), value("mtsInit", count)
            events = [callback("onInit", True, [init_js]), callback("onInit", False, [init_mts])]
            if not repeated:
                events[:0] = [callback("onFirstInit", True, [first_js]), callback("onFirstInit", False, [first_mts])]
            assert result["initialization"] == dict(state="initialized", callbacks=events, needsInit=False,
                                                    datastore=[first_js, first_mts, init_js, init_mts],
                                                    nativeRegistered=True, contextRecreated=repeated), result

        with session(name, args, registration_probe=probe, registration_namespace=namespace,
                     scoped_asset_key=asset) as (peer, stage):
            ready = peer.next()
            assert ready["event"] == "ready", ready
            a = campaign(peer)
            bundled = ok(peer, "list_library_references")["builtInNamespaces"]
            functions = ok(peer, "list_functions", kind="javascript")
            identity = prepare(peer, a)
            peer.send("partial", "register_prepared_library", **identity)
            held = peer.next()
            assert held.get("event") == "test_registration_held", held
            assert ok(peer, "get_status") == ready["data"]
            pending, = ok(peer, "list_prepared_libraries")
            assert pending["state"] == "registering" and pending["contextCreated"] and pending["callbackEntered"], pending
            assert not pending["registered"] and "nativeInitializationComplete" not in pending, pending
            if first_failure:
                for operation in ("register_prepared_library", "reregister_prepared_library", "dispose_library"):
                    error(peer, operation, "registration_in_progress", **identity)
            error(peer, "create_campaign", "registration_in_progress", expectedCampaignId=a)
            failure = peer.next()
            assert failure["id"] == "partial" and not failure["success"], failure
            details = failure["error"]
            assert details["code"] == "registration_failed" and details["registrationState"] == "disposed", details
            assert details["failureType"] == "AssertFunctionException", details
            assert details["nativeMessage"] == marker and details["library"] == identity, details
            applied = [first_js]
            callbacks = [callback("onFirstInit", True, [first_js])]
            if first_failure:
                callbacks.append(callback("onFirstInit", False, [], failed=True))
            else:
                init_js = value("jsInit", 1)
                applied.extend((first_mts, init_js))
                callbacks.extend((callback("onFirstInit", False, [first_mts]), callback("onInit", True, [init_js]),
                                  callback("onInit", False, [], failed=True)))
            assert details["initialization"] == dict(
                state="partially_initialized", needsInit=first_failure, nativeRegistered=True, contextRecreated=False,
                callbacks=callbacks, datastore=applied), details
            assert ok(peer, "list_prepared_libraries") == []
            assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
            error(peer, "reregister_prepared_library", "library_not_prepared", **identity)
            error(peer, "register_prepared_library", "library_not_prepared", **identity)

            identity = prepare(peer, a)
            check_success(ok(peer, "register_prepared_library", **identity), identity, 1)
            check_success(ok(peer, "reregister_prepared_library", **identity), identity, 2, repeated=True)
            b = campaign(peer, a)
            assert b != a and ok(peer, "list_prepared_libraries") == []
            error(peer, "register_prepared_library", "state_unavailable", **identity)
            identity_b = prepare(peer, b)
            check_success(ok(peer, "register_prepared_library", **identity_b), identity_b, 1)
            assert ok(peer, "dispose_library", **identity_b)["state"] == "disposed"
            assert ok(peer, "list_prepared_libraries") == []
            assert ok(peer, "list_macros", scope="addon", namespace=namespace)["macros"] == []
            assert ok(peer, "list_library_references")["builtInNamespaces"] == bundled
            assert ok(peer, "list_functions", kind="javascript") == functions
            assert ok(peer, "get_status") == ready["data"]
            assert not list((stage / "data").glob("offline-library-*"))
            assert ok(peer, "shutdown") == {"accepted": True}

    diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
    if first_failure:
        native_snapshot = ("PARTIAL_FIRST_BEFORE_ASSERT jsFirst=11 mtsFirstAbsent=true jsInitAbsent=true "
                           "mtsInitAbsent=true needsInit=true edt=true")
        assert diagnostics.count("PARTIAL_FIRST_ISOLATION unrelatedSentinel=149") == 4, diagnostics
    else:
        native_snapshot = "PARTIAL_BEFORE_ASSERT jsFirst=11 mtsFirst=12 jsInit=1 needsInit=false"
    assert diagnostics.count(native_snapshot) == 1, diagnostics
    assert f"net.rptools.maptool.client.functions.exceptions.AssertFunctionException {marker}" in diagnostics
    assert diagnostics.count("DISPOSAL context=false resolver=true unrelated=true") == 4, diagnostics
    assert diagnostics.count("REGISTRATION native=true context=true resolver=true flagCleared=true") == 3, diagnostics
    assert diagnostics.count("JS_ISOLATION generalContext=false resolverLeaked=false") == 7, diagnostics
    assert diagnostics.count("REPLACED librarySame=false storeSame=false oldContextClosed=true") == 2, diagnostics
    assert "REPLACED librarySame=true storeSame=true oldContextClosed=true" in diagnostics
    assert diagnostics.count("RETIRED namespace=false") == 3, diagnostics
    assert "FINAL contextClosed=true" in diagnostics, diagnostics


def campaign_resource_shutdown_cases(session, evidence):
    namespace = "org.headless.jsfirstinit"
    files = javascript_first_initialization_sources()
    files.pop("failure")
    resource = hashlib.md5(files["library/public/init.js"].encode(), usedforsecurity=False).hexdigest()

    def ok(peer, op, **parameters):
        reply = peer.request(op, op, **parameters)
        assert reply["success"], reply
        return reply["result"]

    with tempfile.TemporaryDirectory(prefix="headless-resource-drain-") as inputs:
        fixture = Path(inputs) / "reviewed-js-first.mtlib"
        with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
            for path, text in files.items():
                archive.writestr(zipfile.ZipInfo(path), text.encode())
        sha = digest(fixture).upper()
        asset = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()
        args = ["--mode", "application", "--library-input", str(fixture), "--library-sha256", sha,
                "--library-namespace", namespace, "--library-version", "1.0.0"]

        for name in ("resource-drain", "resource-eof", "resource-failure", "resource-settlement",
                     "resource-completed", "resource-deadline-kill", "resource-deadline-settle"):
            deadline = name.startswith("resource-deadline-")
            forced = name == "resource-deadline-kill"
            completed = name == "resource-completed"
            settlement = name == "resource-settlement"
            held_resource = not (completed or settlement)
            eof = name == "resource-eof"
            failing = name == "resource-failure"
            with session(name, args, registration_probe=name, registration_namespace=namespace,
                         scoped_asset_key=asset, resource_key=resource,
                         expected_exit=1 if deadline else 0, forced=forced) as (peer, stage):
                ready = peer.next()
                assert ready["event"] == "ready", ready
                peer.send("campaign", "create_campaign")
                event = peer.next()
                assert event["event"] == "campaign_initialized", event
                response = peer.next()
                assert response["id"] == "campaign" and response["result"] == event["data"], response
                identity = dict(campaignId=response["result"]["id"], sha256=sha, namespace=namespace, version="1.0.0")
                prepared = ok(peer, "prepare_library", **identity)
                assert prepared["assetKey"] == asset and prepared["storedMacros"] == ["first", "init"], prepared
                assert ok(peer, "list_library_references")["builtInNamespaces"]
                peer.send("registration", "register_prepared_library", **identity, assetKey=asset)
                if completed:
                    registered = peer.next()
                    assert registered["id"] == "registration" and registered["success"], registered
                    assert registered["result"]["nativeInitializationComplete"]
                else:
                    held = peer.next()
                    expected_hold = "test_registration_held" if settlement else "test_native_resource_held"
                    assert held["event"] == expected_hold, held
                    if settlement:
                        # The existing settlement gate releases on the next EDT IPC request. Status stays off EDT.
                        assert not any(json.loads(line).get("id") == "registration" for line in peer.observed)
                    else:
                        pending, = ok(peer, "list_prepared_libraries")
                        assert pending["state"] == "registering" and pending["contextCreated"], pending
                        assert not pending["callbackEntered"] and not pending["registered"], pending
                assert ok(peer, "get_status") == ready["data"]
                assert not list((stage / "data").glob("offline-library-*"))
                if eof:
                    peer.child.stdin.close()
                elif name == "resource-drain":
                    # Queue the duplicate in the same write before the first request closes admission.
                    peer.child.stdin.write("".join(json.dumps(dict(id=request, operation="shutdown", parameters={}))
                                                   + "\n" for request in ("shutdown", "duplicate")))
                    peer.child.stdin.flush()
                    reply = peer.next()
                    assert reply == dict(id="shutdown", success=True, result={"accepted": True}), reply
                else:
                    assert ok(peer, "shutdown") == {"accepted": True}

                if deadline:
                    assert peer.next() == {"event": "shutdown_incomplete", "version": 1,
                                           "data": {"reason": "registration_deadline_expired"}}
                    assert peer.child.poll() is None
                    peer.child.stdin.write("p")
                    peer.child.stdin.flush()
                    assert peer.next() == {"event": "test_deadline_ownership", "version": 1, "data": dict(
                        campaign=True, library=True, context=True, resolver=True, store=True, assets=True,
                        pending=True, networkChecks=0, protectedWrites=0)}
                    if forced:
                        assert peer.child.poll() is None
                        peer.child.kill()
                    else:
                        peer.child.stdin.write("r")
                        peer.child.stdin.flush()
                        assert peer.next() == {"event": "runtime_error", "version": 1, "data": {"reason": "TimeoutException"}}

            replies = [json.loads(line) for line in peer.observed]
            assert sum(reply.get("id") == "registration" for reply in replies) == int(completed), replies
            assert sum(reply.get("id") == "shutdown" for reply in replies) == int(not eof), replies
            assert all(reply.get("id") != "duplicate" for reply in replies), replies
            expected_events = ["ready", "campaign_initialized"]
            if not completed:
                expected_events.append("test_registration_held" if settlement else "test_native_resource_held")
            if deadline:
                expected_events += ["shutdown_incomplete", "test_deadline_ownership"]
                if not forced:
                    expected_events.append("runtime_error")
            assert [reply["event"] for reply in replies if "event" in reply] == expected_events, replies
            diagnostics = (evidence / f"{name}.stderr.log").read_text(encoding="utf-8")
            assert "RESOURCE_LOOKUP native=true edt=false draining=false" in diagnostics, diagnostics
            drain = (f"RESOURCE_DRAIN pending={str(held_resource).lower()} contextOwned=true "
                     f"campaignOwned=true storeOwned=true noFixtureWrite={str(held_resource).lower()}")
            assert drain in diagnostics, diagnostics
            if deadline:
                assert diagnostics.count("Shutdown deadline expired while native registration was outstanding") == 1
            if forced:
                assert all(marker not in diagnostics for marker in (
                    "RESOURCE_ACCESS", "RESOURCE_REMOVED", "DISPOSAL", "RESOURCE_OWNER_RELEASED",
                    "RESOURCE_CAMPAIGN_RELEASED", "RESOURCE_EXIT", "REGISTRATION native=")), diagnostics
                continue
            if failing:
                assert "RESOURCE_LOOKUP_FAILED draining=true" in diagnostics, diagnostics
                assert "Native registration failed before callback during shutdown: java.lang.IllegalStateException" in diagnostics
                assert "RESOURCE_ACCESS" not in diagnostics and "REGISTRATION native=" not in diagnostics
                removal = "RESOURCE_REMOVED draining=true needsInit=true first=undefined init=undefined gcClosed=false"
            else:
                access = (f"RESOURCE_ACCESS edt=true draining={str(held_resource).lower()} "
                          "scope=true disposed=false")
                assert diagnostics.count(access) == 2, diagnostics
                if held_resource:
                    assert diagnostics.index(drain) < diagnostics.index(access), diagnostics
                else:
                    assert diagnostics.rindex(access) < diagnostics.index(drain), diagnostics
                assert diagnostics.count("REGISTRATION native=true context=true resolver=true flagCleared=true") == 1
                removal = "RESOURCE_REMOVED draining=true needsInit=false first=11 init=1 gcClosed=false"
            assert diagnostics.count(removal) == 1, diagnostics
            assert diagnostics.count("DISPOSAL context=false resolver=true unrelated=true") == 1, diagnostics
            assert "disposed=true" not in diagnostics, diagnostics
            owner = "RESOURCE_OWNER_RELEASED campaignOwned=true resourceSettled=true"
            cleared = "RESOURCE_CAMPAIGN_RELEASED"
            exit_check = "RESOURCE_EXIT settled=true ownerReleased=true campaignReleased=true workers=0"
            assert all(diagnostics.count(marker) == 1 for marker in (owner, cleared, exit_check)), diagnostics
            assert diagnostics.index(drain) < diagnostics.index(removal) < diagnostics.index(owner)
            assert diagnostics.index(owner) < diagnostics.index(cleared) < diagnostics.index(exit_check)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ("classes", "standalone", "java-home", "evidence-dir"):
        parser.add_argument("--" + argument, type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--library-fixture", type=Path)
    mode.add_argument("--activation-fixture", type=Path)
    mode.add_argument("--application-only", action="store_true")
    mode.add_argument("--campaign-lifecycle", action="store_true")
    mode.add_argument("--blank-startup", action="store_true")
    mode.add_argument("--campaign-libraries", action="store_true")
    mode.add_argument("--campaign-registration", action="store_true")
    mode.add_argument("--campaign-linked-initialization", action="store_true")
    mode.add_argument("--campaign-repeated-initialization", action="store_true")
    mode.add_argument("--campaign-javascript-initialization", action="store_true")
    mode.add_argument("--campaign-javascript-first-initialization", action="store_true")
    mode.add_argument("--campaign-partial-initialization", action="store_true")
    mode.add_argument("--campaign-partial-first-initialization", action="store_true")
    mode.add_argument("--campaign-resource-shutdown", action="store_true")
    macro_mode = parser.add_mutually_exclusive_group()
    macro_mode.add_argument("--reviewed-macro", action="store_true")
    macro_mode.add_argument("--reviewed-macro-once", type=Path, help="Run input 7 once using the existing pinned archive.")
    parser.add_argument("--reviewed-datastore", action="store_true")
    parser.add_argument("--reviewed-inventory", action="store_true")
    args = parser.parse_args()
    run_cases(args.classes.resolve(), args.standalone.resolve(), args.java_home.resolve(), args.evidence_dir.resolve(),
              args.library_fixture.resolve() if args.library_fixture else None,
              args.activation_fixture.resolve() if args.activation_fixture else None, args.reviewed_macro,
              args.reviewed_macro_once.resolve() if args.reviewed_macro_once else None, args.reviewed_datastore,
              args.reviewed_inventory, args.application_only, args.campaign_lifecycle, args.campaign_libraries,
              args.campaign_registration, args.campaign_linked_initialization, args.campaign_repeated_initialization,
              args.campaign_javascript_initialization, args.campaign_javascript_first_initialization,
              args.campaign_partial_initialization, args.campaign_partial_first_initialization,
              args.campaign_resource_shutdown, args.blank_startup)


if __name__ == "__main__":
    main()
