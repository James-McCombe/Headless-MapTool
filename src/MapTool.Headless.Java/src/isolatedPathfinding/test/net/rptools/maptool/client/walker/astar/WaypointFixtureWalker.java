// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.util.Map;
import java.util.Set;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.client.walker.ZoneWalker;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;

/** Native waypoint edits backed by the existing windowless A* on the empty fixture map. */
public final class WaypointFixtureWalker {
    private WaypointFixtureWalker() {}

    public static ZoneWalker create(Zone zone, Token token) {
        var budget = new PathPreview.Budget(4000, 10_000, System::nanoTime);
        var walker = new PreviewAStarSquareEuclideanWalker(zone, WalkerMetric.ONE_ONE_ONE, budget, Map.of());
        walker.prepareReachability(token.getFootprint(zone.getGrid()),
                Set.of(Token.TerrainModifierOperation.NONE), Map.of());
        return walker;
    }
}
