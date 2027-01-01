// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.isolatedhost;

import net.rptools.maptool.headless.IsolatedNetworkGuard;

/** Allows one guarded loopback connection before entering the production application IPC. */
public final class IsolatedApplicationConnect {
    private IsolatedApplicationConnect() {}

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.allowClientConnection();
        Class.forName("net.rptools.maptool.headless.NativeAdapter")
                .getMethod("main", String[].class).invoke(null, (Object) args);
    }
}
