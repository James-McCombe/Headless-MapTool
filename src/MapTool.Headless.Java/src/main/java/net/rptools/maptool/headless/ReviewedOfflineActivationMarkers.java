// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.logging.log4j.LogManager;
import org.graalvm.polyglot.HostAccess;

/** The digest-pinned fixture can only append its reviewed markers to the owning datastore. */
public final class ReviewedOfflineActivationMarkers {
    private final String namespace;
    private OfflineLibraryActivation owner;

    ReviewedOfflineActivationMarkers(String namespace) {
        this.namespace = namespace;
    }

    void bind(OfflineLibraryActivation owner) {
        this.owner = owner;
    }

    @HostAccess.Export
    public void append(String marker, boolean first) throws Exception {
        owner.requireMarkerAccess(owner.callbackLibrary(), "order");
        if (!(first ? "first-js" : "init-js").equals(marker))
            throw new IllegalArgumentException("Unexpected reviewed marker");
        var store = owner.datastore();
        var flag = store.getProperty("addon:", namespace, "internal:needsInit").get(5, TimeUnit.SECONDS);
        if (flag.asBoolean() != first) throw new IllegalStateException("Unexpected initialization flag");
        var prior = store.getProperty("addon:", namespace, "order").get(5, TimeUnit.SECONDS);
        owner.requireMarkerAccess(owner.callbackLibrary(), "order");
        store.setStringProperty("addon:", namespace, "order",
                prior.isUndefined() ? marker : prior.asString() + "|" + marker).get(5, TimeUnit.SECONDS);
    }

    boolean verifyCompletion() throws InterruptedException, ExecutionException {
        try {
            var store = owner.datastore();
            var order = store.getProperty("addon:", namespace, "order").get(5, TimeUnit.SECONDS);
            var flag = store.getProperty("addon:", namespace, "internal:needsInit").get(5, TimeUnit.SECONDS);
            if (order.isUndefined() || flag.isUndefined() || flag.asBoolean()
                    || !"first-js|first-mts|init-js|init-mts".equals(order.asString())) return false;
            LogManager.getLogger(ReviewedOfflineActivationMarkers.class)
                    .info("Reviewed native callback order: {}", order.asString());
            return true;
        } catch (TimeoutException failure) {
            throw new ExecutionException(failure);
        }
    }

    @HostAccess.Export
    public boolean fail() {
        owner.callbackLibrary();
        return false;
    }
}
