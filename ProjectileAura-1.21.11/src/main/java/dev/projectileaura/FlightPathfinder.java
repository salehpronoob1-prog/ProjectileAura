package dev.projectileaura;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Small 3D A* pathfinder for Entity Follow.
 *
 * Navigation nodes are shifted one block upward from the real feet position.
 * This creates the "virtual support block below the navigator" reference
 * without modifying the world. Every candidate is still checked against the
 * real player's complete bounding box, so the virtual block never bypasses
 * actual collision.
 */
final class FlightPathfinder {
    private static final int MAX_EXPANSIONS = 10_000;
    private static final int HORIZONTAL_MARGIN = 12;
    private static final int VERTICAL_MARGIN = 8;
    private static final int[][] DIRECTIONS = {
        { 1, 0, 0 }, { -1, 0, 0 },
        { 0, 0, 1 }, { 0, 0, -1 },
        { 0, 1, 0 }, { 0, -1, 0 }
    };

    private FlightPathfinder() {
    }

    private record SearchNode(BlockPos position, double cost, double estimate) {
    }

    static List<Vec3> findPath(Level level, Player player, Vec3 destination) {
        if (level == null || player == null || destination == null) return List.of();

        BlockPos start = toNavigationPosition(player.position());
        BlockPos goal = toNavigationPosition(destination);
        if (start.equals(goal)) return List.of();

        int minX = Math.min(start.getX(), goal.getX()) - HORIZONTAL_MARGIN;
        int maxX = Math.max(start.getX(), goal.getX()) + HORIZONTAL_MARGIN;
        int minY = Math.min(start.getY(), goal.getY()) - VERTICAL_MARGIN;
        int maxY = Math.max(start.getY(), goal.getY()) + VERTICAL_MARGIN;
        int minZ = Math.min(start.getZ(), goal.getZ()) - HORIZONTAL_MARGIN;
        int maxZ = Math.max(start.getZ(), goal.getZ()) + HORIZONTAL_MARGIN;

        Comparator<SearchNode> order = Comparator
            .comparingDouble(SearchNode::estimate)
            .thenComparingDouble(SearchNode::cost);
        PriorityQueue<SearchNode> open = new PriorityQueue<>(order);
        Map<BlockPos, Double> costs = new HashMap<>();
        Map<BlockPos, BlockPos> parents = new HashMap<>();
        Set<BlockPos> closed = new HashSet<>();

        costs.put(start, 0.0);
        open.add(new SearchNode(start, 0.0, heuristic(start, goal)));

        int expanded = 0;
        boolean found = false;

        while (!open.isEmpty() && expanded < MAX_EXPANSIONS) {
            SearchNode current = open.poll();
            double bestKnown = costs.getOrDefault(current.position(), Double.POSITIVE_INFINITY);
            if (current.cost() > bestKnown + 1.0e-7) continue;
            if (!closed.add(current.position())) continue;

            if (current.position().equals(goal)) {
                found = true;
                break;
            }

            expanded++;
            Vec3 currentWorld = current.position().equals(start)
                ? player.position()
                : toWorldPosition(current.position());

            for (int[] direction : DIRECTIONS) {
                BlockPos next = current.position().offset(
                    direction[0], direction[1], direction[2]);

                if (next.getX() < minX || next.getX() > maxX
                    || next.getY() < minY || next.getY() > maxY
                    || next.getZ() < minZ || next.getZ() > maxZ
                    || closed.contains(next)) {
                    continue;
                }

                Vec3 nextWorld = toWorldPosition(next);
                if (!positionClear(level, player, nextWorld)
                    || !segmentClear(level, player, currentWorld, nextWorld)) continue;

                double stepCost = direction[1] == 0 ? 1.0 : 1.25;
                double candidateCost = current.cost() + stepCost;
                if (candidateCost + 1.0e-7 >= costs.getOrDefault(next, Double.POSITIVE_INFINITY)) {
                    continue;
                }

                costs.put(next, candidateCost);
                parents.put(next, current.position());
                open.add(new SearchNode(next, candidateCost,
                    candidateCost + heuristic(next, goal)));
            }
        }

        if (!found) return List.of();

        List<BlockPos> path = new ArrayList<>();
        BlockPos cursor = goal;
        path.add(cursor);
        while (!cursor.equals(start)) {
            cursor = parents.get(cursor);
            if (cursor == null) return List.of();
            path.add(cursor);
        }
        Collections.reverse(path);

        return smoothPath(level, player, path, destination);
    }

    /**
     * Shift the virtual navigator one block up. The corresponding physical
     * flight position is shifted back down in toWorldPosition().
     */
    private static BlockPos toNavigationPosition(Vec3 worldPosition) {
        return BlockPos.containing(
            worldPosition.x,
            worldPosition.y + 1.0,
            worldPosition.z
        );
    }

    private static Vec3 toWorldPosition(BlockPos navigationPosition) {
        return new Vec3(
            navigationPosition.getX() + 0.5,
            navigationPosition.getY() - 1.0,
            navigationPosition.getZ() + 0.5
        );
    }

    private static double heuristic(BlockPos from, BlockPos to) {
        return Math.abs(from.getX() - to.getX())
            + Math.abs(from.getZ() - to.getZ())
            + Math.abs(from.getY() - to.getY()) * 1.25;
    }

    private static boolean positionClear(Level level, Player player, Vec3 candidatePosition) {
        AABB candidateBox = player.getBoundingBox()
            .move(candidatePosition.subtract(player.position()));
        return level.noCollision(player, candidateBox);
    }

    private static boolean segmentClear(Level level, Player player, Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double distance = delta.length();
        if (!Double.isFinite(distance)) return false;

        int samples = Math.max(1, (int) Math.ceil(distance / 0.5));
        AABB startBox = player.getBoundingBox().move(from.subtract(player.position()));

        for (int i = 1; i <= samples; i++) {
            double fraction = (double) i / samples;
            if (!level.noCollision(player, startBox.move(delta.scale(fraction)))) return false;
        }
        return true;
    }

    /**
     * String-pull the voxel route: skip as many intermediate nodes as possible
     * while the complete player hitbox still has a collision-free segment.
     */
    private static List<Vec3> smoothPath(Level level, Player player,
                                         List<BlockPos> path, Vec3 exactDestination) {
        if (path.size() < 2) return List.of();

        List<Vec3> waypoints = new ArrayList<>();
        int anchorIndex = 0;
        Vec3 anchorWorld = player.position();

        while (anchorIndex < path.size() - 1) {
            int selectedIndex = anchorIndex + 1;

            for (int candidateIndex = path.size() - 1;
                 candidateIndex > anchorIndex; candidateIndex--) {
                Vec3 candidate = toWorldPosition(path.get(candidateIndex));
                if (segmentClear(level, player, anchorWorld, candidate)) {
                    selectedIndex = candidateIndex;
                    break;
                }
            }

            Vec3 selected = toWorldPosition(path.get(selectedIndex));
            waypoints.add(selected);
            anchorWorld = selected;
            anchorIndex = selectedIndex;
        }

        if (segmentClear(level, player, anchorWorld, exactDestination)
            && anchorWorld.distanceToSqr(exactDestination) > 0.04) {
            waypoints.add(exactDestination);
        }

        return waypoints;
    }
}
