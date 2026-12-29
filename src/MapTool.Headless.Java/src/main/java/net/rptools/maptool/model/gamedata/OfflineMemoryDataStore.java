// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.model.gamedata;

/** Creates an independent native store without initializing the connected datastore manager. */
public final class OfflineMemoryDataStore {
    private OfflineMemoryDataStore() {}

    public static DataStore create() {
        return new MemoryDataStore();
    }
}
