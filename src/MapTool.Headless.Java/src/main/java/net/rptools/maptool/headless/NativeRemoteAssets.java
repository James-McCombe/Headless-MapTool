// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.io.UncheckedIOException;
import net.rptools.maptool.client.AssetTransferHandler;
import net.rptools.maptool.client.AppUtil;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.server.proto.AssetChunkDto;
import net.rptools.maptool.server.proto.AssetDto;
import net.rptools.maptool.server.proto.AssetTransferHeaderDto;
import net.rptools.maptool.transfer.AssetConsumer;
import net.rptools.maptool.transfer.AssetHeader;
import net.rptools.maptool.transfer.AssetTransferManager;

/** Native Desktop asset transfer path for ordinary remote campaign images. */
final class NativeRemoteAssets {
    private static final AssetTransferManager transfers = new AssetTransferManager();

    static {
        transfers.addConsumerListener(new AssetTransferHandler());
    }

    private NativeRemoteAssets() {}

    static void header(AssetTransferHeaderDto header) {
        transfers.addConsumer(new AssetConsumer(AppUtil.getTmpDir(), AssetHeader.fromDto(header)));
    }

    static void chunk(AssetChunkDto chunk) {
        try {
            transfers.update(chunk);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static void put(AssetDto asset) {
        AssetManager.putAsset(Asset.fromDto(asset));
    }

    static void close() { transfers.flush(); }
}
