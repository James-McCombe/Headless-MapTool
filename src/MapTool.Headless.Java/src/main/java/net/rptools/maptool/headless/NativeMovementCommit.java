// SPDX-License-Identifier: AGPL-3.0-or-later
// Movement commit extracted from MapTool 1.18.9 ZoneRenderer (RPTools).
package net.rptools.maptool.headless;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.rptools.lib.CodeTimer;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.functions.TokenMoveFunctions;
import net.rptools.maptool.model.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Native initiating-client model commit after the caller settles its route on the EDT. */
public final class NativeMovementCommit {
  private static final Logger log = LogManager.getLogger(NativeMovementCommit.class);

  private NativeMovementCommit() {}

  /** The caller owns route admission, selection, and any gesture presentation. */
  public static void commit(Zone zone, Token keyToken, Set<GUID> selectionSet,
      Path<? extends AbstractPoint> path, boolean validPath, Consumer<Token> flush,
      Runnable updateTokenTree) {
    commit(zone, keyToken, selectionSet, path, validPath, flush, updateTokenTree, null);
  }

  static boolean commit(Zone zone, Token keyToken, Set<GUID> selectionSet,
      Path<? extends AbstractPoint> path, boolean validPath, Consumer<Token> flush,
      Runnable updateTokenTree, NativeTokenDeltas.MovementPropertyApproval approval) {
    var leader = new Token(keyToken, true);
    var vetoed = new java.util.concurrent.atomic.AtomicBoolean();
    if (validPath) {
      CodeTimer.using(
          "ZoneRenderer.commitMoveSelectionSet",
          moveTimer -> {
            moveTimer.setThreshold(1);

            moveTimer.start("setup");

            var changedMaskTopologyTypes = EnumSet.noneOf(Zone.TopologyType.class);

            // Jamz: add final path render here?

            List<GUID> filteredTokens = new ArrayList<>();
            moveTimer.stop("setup");

            moveTimer.start("each-token");
            for (GUID tokenGUID : selectionSet) {
              Token token = zone.getToken(tokenGUID);
              // If the token has been deleted, the GUID will still be in the
              // set but getToken() will return null.
              if (token == null) {
                continue;
              }

              var tokenPath = path.derive(zone.getGrid(), leader, token);
              token.setLastPath(tokenPath);

              // This is the last *anchor* point.
              var lastPoint = tokenPath.getWayPointList().getLast();
              var endPoint =
                  switch (lastPoint) {
                    case CellPoint cp -> {
                      // Anchor at the cell center.
                      var grid = zone.getGrid();
                      var zp = grid.convert(cp);
                      var centerOffset = grid.getCenterOffset();
                      zp.x += (int) centerOffset.x;
                      zp.y += (int) centerOffset.y;
                      yield zp;
                    }
                    case ZonePoint zp -> zp;
                  };
              token.moveDragAnchorTo(zone, endPoint);
              log.debug("Token end pos: {}, {}", token.getX(), token.getY());

              flush.accept(token);
              MapTool.serverCommand().putToken(zone.getId(), token);

              // Only add certain tokens to the list to process in the move Macro function(s).
              if (token.getLayer().supportsWalker() && token.isVisible()) {
                filteredTokens.add(tokenGUID);
              }

              changedMaskTopologyTypes.addAll(token.getMaskTopologyTypes());
            }
            moveTimer.stop("each-token");

            moveTimer.start("onTokenMove");
            if (!filteredTokens.isEmpty()) {
              // give onTokenMove a chance to reject each token's movement.
              // to avoid re-scanning for handlers on each token we pass in all the tokens at once
              List<Token> tokensToCheck =
                  filteredTokens.stream().map(zone::getToken).collect(Collectors.toList());
              List<Token> tokensDenied =
                  tokensToCheck.size() == 1 && selectionSet.size() == 1
                      ? NativeTokenDeltas.duringMovementVeto(zone, tokensToCheck.getFirst(), approval,
                          () -> TokenMoveFunctions.callForIndividualTokenMoveVetoes(path, tokensToCheck))
                      : TokenMoveFunctions.callForIndividualTokenMoveVetoes(path, tokensToCheck);
              vetoed.set(!tokensDenied.isEmpty());
              for (Token token : tokensDenied) {
                denyMovement(zone, token, flush);
              }
            }
            moveTimer.stop("onTokenMove");

            moveTimer.start("onMultipleTokensMove");
            // Multiple tokens, the list of tokens, and call onMultipleTokensMove() macro function.
            if (filteredTokens.size() > 1) {
              // now determine if the macro returned false and if so, revert each token's move to
              // the last path.
              boolean moveDenied = TokenMoveFunctions.callForMultiTokenMoveVeto(filteredTokens);
              if (moveDenied) {
                vetoed.set(true);
                for (GUID tokenGUID : filteredTokens) {
                  Token token = zone.getToken(tokenGUID);
                  denyMovement(zone, token, flush);
                }
              }
            }
            moveTimer.stop("onMultipleTokensMove");

            moveTimer.start("updateTokenTree");
            updateTokenTree.run();
            moveTimer.stop("updateTokenTree");

            if (!changedMaskTopologyTypes.isEmpty()) {
              zone.tokenMaskTopologyChanged(changedMaskTopologyTypes);
            }
          });
    } else {
      for (GUID tokenGUID : selectionSet) {
        denyMovement(zone, zone.getToken(tokenGUID), flush);
      }
    }
    if (approval != null) approval.requireComplete();
    return vetoed.get();
  }

  /**
   * Undo the last movement.
   *
   * @param token the token for which we undo the movement
   */
  private static void denyMovement(Zone zone, Token token, Consumer<Token> flush) {
    Path<?> path = token.getLastPath();
    if (path != null) {
      ZonePoint zp;
      if (path.getCellPath().getFirst() instanceof CellPoint) {
        zp = zone.getGrid().convert((CellPoint) path.getCellPath().getFirst());
      } else {
        zp = (ZonePoint) path.getCellPath().getFirst();
      }
      // Relocate
      token.setX(zp.x);
      token.setY(zp.y);

      // Do it again to cancel out the last move position
      token.setX(zp.x);
      token.setY(zp.y);

      // No more last path
      token.setLastPath(null);
      MapTool.serverCommand().putToken(zone.getId(), token);

      // Cache clearing
      flush.accept(token);
    }
  }

}
