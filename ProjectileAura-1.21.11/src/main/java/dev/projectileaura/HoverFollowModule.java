package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Hovers above selected entities using flight granted by the server.
 * Uses a bounded A* search to route around blocks when a direct path is obstructed.
 */
public final class HoverFollowModule extends Module {
    private final SettingGroup general = settings.getDefaultGroup();

    private final Setting<Set<EntityType<?>>> entities = general.add(new EntityTypeListSetting.Builder()
        .name("entities").description("Entity types to hover above.")
        .defaultValue(Set.of(EntityType.PLAYER)).build());

    private final Setting<Double> height = general.add(new DoubleSetting.Builder()
        .name("height").description("Blocks above the target's head.")
        .defaultValue(4).min(0).sliderRange(0, 20).decimalPlaces(1).build());

    private final Setting<Double> speed = general.add(new DoubleSetting.Builder()
        .name("speed").description("Movement speed in blocks per tick.")
        .defaultValue(0.5).min(0.05).sliderRange(0.05, 2).decimalPlaces(2).build());

    private final Setting<Double> range = general.add(new DoubleSetting.Builder()
        .name("range").description("Maximum target distance.")
        .defaultValue(64).min(4).sliderRange(4, 128).decimalPlaces(1).build());

    private final Setting<Integer> maxNodes = general.add(new IntSetting.Builder()
        .name("max-nodes").description("Pathfinding limit. Higher values allow longer detours but may cause lag.")
        .defaultValue(2000).min(500).sliderRange(500, 10000).build());

    private Entity target;
    private final List<Vec3> path = new ArrayList<>();
    private int targetCheckCooldown;

    private LocalPlayer owner;
    private boolean oldFlying;

    public HoverFollowModule() {
        super(ProjectileAuraAddon.CATEGORY, "hover-follow",
            "Hovers above the closest selected entity and routes around blocks. Requires server-granted flight.");
    }

    @Override
    public void onActivate() {
        target = null;
        path.clear();
        targetCheckCooldown = 0;
        capturePlayer();
    }

    @Override
    public void onDeactivate() {
        restorePlayer();
        target = null;
        path.clear();
        targetCheckCooldown = 0;
    }

    private void capturePlayer() {
        if (mc.player == null || owner == mc.player) return;
        restorePlayer();
        owner = mc.player;
        oldFlying = owner.getAbilities().flying;
    }

    private void restorePlayer() {
        if (owner != null && owner == mc.player && mc.level != null && !owner.isSpectator()) {
            Abilities abilities = owner.getAbilities();
            abilities.flying = oldFlying && abilities.mayfly;
            owner.setDeltaMovement(Vec3.ZERO);
        }
        owner = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            restorePlayer();
            target = null;
            path.clear();
            return;
        }

        if (owner != player) capturePlayer();

        if (!player.getAbilities().mayfly) {
            error("The server has not granted you flight. Hover Follow requires allow-flying permission.");
            toggle();
            return;
        }
        player.getAbilities().flying = true;

        // Pathfinding is expensive: rescan at most once every 10 ticks, not every tick.
        if (target == null || !valid(target) || --targetCheckCooldown <= 0) {
            Entity reachableTarget = findReachableTarget(player.position());
            if (reachableTarget != target) target = reachableTarget;
            targetCheckCooldown = 10;
        }

        if (target == null) {
            player.setDeltaMovement(Vec3.ZERO);
            path.clear();
            return;
        }

        Vec3 position = player.position();
        Vec3 goal = target.position().add(0, target.getBbHeight() + height.get(), 0);

        if (clear(position, goal)) {
            path.clear();
            fly(position, goal);
            return;
        }


        // Skip to the furthest waypoint reachable without crossing a block.
        for (int i = path.size() - 1; i > 0; i--) {
            if (clear(position, path.get(i))) {
                path.subList(0, i).clear();
                break;
            }
        }

        while (!path.isEmpty() && position.distanceTo(path.get(0)) < 0.3) {
            path.remove(0);
        }

        if (path.isEmpty()) player.setDeltaMovement(Vec3.ZERO);
        else fly(position, path.get(0));
    }

    private void fly(Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double distance = delta.length();
        mc.player.setDeltaMovement(distance < 0.1
            ? Vec3.ZERO
            : delta.scale(Math.min(speed.get(), distance) / distance));
    }

    private boolean valid(Entity entity) {
        return entity != mc.player && entity.isAlive() && !entity.isRemoved()
            && entities.get().contains(entity.getType())
            && mc.player.distanceTo(entity) <= range.get();
    }

    /** Tests candidates nearest-first and accepts only a complete collision-free route. */
    private Entity findReachableTarget(Vec3 from) {
        List<Entity> candidates = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (valid(entity)) candidates.add(entity);
        }
        candidates.sort(Comparator.comparingDouble(mc.player::distanceToSqr));

        // One shared expansion budget for the entire scan, regardless of candidate count.
        int[] remainingNodes = {maxNodes.get()};
        path.clear();
        for (Entity candidate : candidates) {
            Vec3 goal = candidate.position().add(0, candidate.getBbHeight() + height.get(), 0);
            if (clear(from, goal) || findPath(from, goal, remainingNodes)) return candidate;
            path.clear();
            if (remainingNodes[0] <= 0) break;
        }
        return null;
    }

    /** Checks whether the player's bounding box fits at this feet position. */
    private boolean fits(Vec3 position) {
        BlockPos blockPos = BlockPos.containing(position.x, position.y, position.z);
        if (!mc.level.hasChunkAt(blockPos)) return false;

        double halfWidth = mc.player.getBbWidth() / 2.0;
        AABB box = new AABB(
            position.x - halfWidth, position.y, position.z - halfWidth,
            position.x + halfWidth, position.y + mc.player.getBbHeight(), position.z + halfWidth
        );
        return mc.level.noCollision(mc.player, box);
    }

    private boolean clear(Vec3 from, Vec3 to) {
        int steps = (int) Math.ceil(from.distanceTo(to) / 0.3);
        for (int i = 1; i <= steps; i++) {
            if (!fits(from.lerp(to, (double) i / steps))) return false;
        }
        return true;
    }

    private record Node(BlockPos pos, Node parent, int g, double f) {}

    private static Vec3 center(BlockPos pos) {
        return new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Bounded A* search. Returns true only when the actual goal is reachable. */
    private boolean findPath(Vec3 from, Vec3 to, int[] remainingNodes) {
        path.clear();
        if (!fits(to)) return false;
        BlockPos start = BlockPos.containing(from.x, from.y, from.z);
        BlockPos end = BlockPos.containing(to.x, to.y, to.z);

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Set<BlockPos> seen = new HashSet<>();
        Node first = new Node(start, null, 0, 0);
        Node best = first;
        double bestDistance = start.distSqr(end);

        open.add(first);
        seen.add(start);

        boolean reached = false;
        while (!open.isEmpty() && remainingNodes[0] > 0) {
            remainingNodes[0]--;
            Node node = open.poll();
            double distance = node.pos().distSqr(end);
            if (distance < bestDistance) {
                best = node;
                bestDistance = distance;
            }
            if (node.pos().equals(end)) {
                if (!clear(center(end), to)) continue;
                best = node;
                reached = true;
                break;
            }

            for (Direction direction : Direction.values()) {
                BlockPos next = node.pos().relative(direction);
                if (!seen.add(next) || !fits(center(next))) continue;

                int cost = node.g() + 1;
                double heuristic = Math.sqrt(next.distSqr(end));
                open.add(new Node(next, node, cost, cost + 1.2 * heuristic));
            }
        }

        if (!reached) {
            path.clear();
            return false;
        }

        for (Node node = best; node != null; node = node.parent()) path.add(center(node.pos()));
        Collections.reverse(path);
        if (path.size() > 1) path.remove(0);
        return true;
    }

    @Override
    public String getInfoString() {
        if (mc.player == null || mc.level == null) return "Waiting";
        return target == null ? "Searching" : target.getName().getString();
    }
}
