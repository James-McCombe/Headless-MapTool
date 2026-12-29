// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.model.gamedata;

/** Test-only access to the pinned native store's package-private constructor. */
public final class OfflineProbeDataStore {
    private OfflineProbeDataStore() {}

    public static MemoryDataStore create() {
        return new MemoryDataStore();
    }
}
