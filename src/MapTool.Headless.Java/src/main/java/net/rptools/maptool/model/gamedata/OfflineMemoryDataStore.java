// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.model.gamedata;

/** Creates an independent native store without initializing the connected datastore manager. */
public final class OfflineMemoryDataStore {
    private OfflineMemoryDataStore() {}

    public static MemoryDataStore create() {
        return new MemoryDataStore();
    }

    public static void disposeNamespace(MemoryDataStore store, String propertyType, String namespace) {
        store.disposeOfflineNamespace(propertyType, namespace);
    }
}
