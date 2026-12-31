// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.util.Set;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.HexGridHorizontal;
import net.rptools.maptool.model.HexGridVertical;
import net.rptools.maptool.model.IsometricGrid;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Zone;
import net.rptools.parser.ParserException;

/** Runs pinned unrestricted waypoint legs with the detached walker's search budget. */
public final class CoordinateMeasurement {
    private CoordinateMeasurement() {}

    public static double distance(Zone zone, Set<CellPoint> starts, CellPoint goal,
                                  WalkerMetric metric, boolean vblBlocksMovement) throws ParserException {
        try {
            checkCell(goal);
            PathPreview.limit(starts.size() <= PathPreview.MAX_FOOTPRINT_CELLS, "footprint_cells");
            for (var start : starts) checkCell(start);

            var budget = new PathPreview.Budget(PathPreview.MAX_TIMEOUT_MILLIS,
                    PathPreview.MAX_EXPANDED_NODES, System::nanoTime);
            try (var walker = walker(zone, metric, budget)) {
                walker.prepareMeasurement(vblBlocksMovement);
                double distance = Double.MAX_VALUE;
                for (var start : starts) {
                    walker.setWaypoints(start, goal);
                    distance = Math.min(distance, walker.getDistance());
                }
                return distance;
            }
        } catch (PathPreview.Abort failure) {
            var resource = failure.resource == null ? "" : " (" + failure.resource + ")";
            throw new ParserException("Headless getDistanceToXY search " + failure.status + resource);
        }
    }

    private static PreviewAbstractAStarWalker walker(Zone zone, WalkerMetric metric,
                                                      PathPreview.Budget budget) throws ParserException {
        return switch (zone.getGrid()) {
            case IsometricGrid ignored -> new PreviewAStarSquareEuclideanWalker(zone, metric, budget, null);
            case SquareGrid ignored -> new PreviewAStarSquareEuclideanWalker(zone, metric, budget, null);
            case HexGridHorizontal ignored -> new PreviewAStarHorizHexEuclideanWalker(zone, budget);
            case HexGridVertical ignored -> new PreviewAStarVertHexEuclideanWalker(zone, budget);
            default -> throw new ParserException("Unsupported Headless getDistanceToXY grid");
        };
    }

    private static void checkCell(CellPoint point) {
        int max = PathPreview.MAX_CELL_COORDINATE;
        PathPreview.limit(point.x >= -max && point.x <= max && point.y >= -max && point.y <= max,
                "cell_coordinate");
    }
}
