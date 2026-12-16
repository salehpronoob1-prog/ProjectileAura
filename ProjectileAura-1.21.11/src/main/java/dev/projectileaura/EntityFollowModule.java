package dev.projectileaura;

import meteordevelopment.meteorclient.events.entity.EntityRemovedEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Autonomous flight that follows a selected entity from above.
 * Uses virtual-ground A* route planning and a collision-aware flight controller.
 */
public final class EntityFollowModule extends Module {
    private final SettingGroup targeting = settings.createGroup("Targeting");
    private final SettingGroup movement = settings.createGroup("Flight");
    private final SettingGroup automation = settings.createGroup("Automation");

    private final Setting<Set<EntityType<?>>> entities = targeting.add(new EntityTypeListSetting.Builder()
        .name("entities").description("Select exactly which entity types can be followed.")
        .defaultValue(Set.of(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.CREEPER,
            EntityType.SPIDER, EntityType.ENDERMAN, EntityType.WITCH, EntityType.SLIME,
            EntityType.PHANTOM, EntityType.BLAZE, EntityType.DROWNED, EntityType.HUSK,
            EntityType.STRAY, EntityType.PILLAGER, EntityType.VINDICATOR, EntityType.EVOKER,
            EntityType.RAVAGER, EntityType.WITHER_SKELETON, EntityType.GHAST,
            EntityType.MAGMA_CUBE)).build());

    private final Setting<List<String>> namePriorities = targeting.add(new StringListSetting.Builder()
        .name("name-priority").description("Ordered name filters. First entry has highest priority; empty means any selected entity.")
        .defaultValue(new ArrayList<>()).build());

    private final Setting<Boolean> requireSight = targeting.add(new BoolSetting.Builder()
        .name("require-line-of-sight").description("Only select entities that are currently visible without blocks obstructing the view.")
        .defaultValue(true).build());

    private final Setting<Double> range = targeting.add(new DoubleSetting.Builder()
        .name("range").description("Maximum target detection distance in blocks.")
        .defaultValue(30).min(1).sliderRange(1, 128).decimalPlaces(1).build());

    private final Setting<Double> heightOffset = movement.add(new DoubleSetting.Builder()
        .name("height-offset").description("Desired height above the target's feet.")
        .defaultValue(30).min(0).sliderRange(0, 100).decimalPlaces(1).build());

    private final Setting<Double> speed = movement.add(new DoubleSetting.Builder()
        .name("speed").description("Maximum follow movement in blocks per tick.")
        .defaultValue(0.5).min(0.05).sliderRange(0.05, 3).decimalPlaces(2).build());

    private final Setting<Double> arrivalDistance = movement.add(new DoubleSetting.Builder()
        .name("arrival-distance").description("Stop moving when this close to the desired position.")
        .defaultValue(0.5).min(0.05).sliderRange(0.05, 3).decimalPlaces(2).build());

    private final Setting<Boolean> lockYaw = movement.add(new BoolSetting.Builder()
        .name("lock-yaw").description("Keep your horizontal facing direction fixed while following.")
        .defaultValue(true).build());

    private final Setting<Boolean> usePathfinding = movement.add(new BoolSetting.Builder()
        .name("use-pathfinding").description("Search a virtual-ground 3D route around obstacles and follow it while flying.")
        .defaultValue(true).build());

    private final Setting<Boolean> autoClick = automation.add(new BoolSetting.Builder()
        .name("auto-click").description("Automatically left-click while a valid follow target exists.")
        .defaultValue(false).build());

    private final Setting<Integer> clickInterval = automation.add(new IntSetting.Builder()
        .name("click-interval-ticks").description("Ticks between clicks (1 tick is about 50 ms).")
        .defaultValue(4).min(1).sliderRange(1, 40).visible(autoClick::get).build());

    private final Setting<Boolean> addKilledName = automation.add(new BoolSetting.Builder()
        .name("add-killed-name").description("Add the display name of a killed entity to Name Priority when it is removed.")
        .defaultValue(false).build());

    private LocalPlayer owner;
    private boolean oldMayFly;
    private boolean oldFlying;
    private float oldFlyingSpeed;
    private float lockedYaw;
    private LivingEntity target;
    private int clickTimer;
    private int stuckTicks;
    private Vec3 lastPosition;
    private int pathRetryTicks;
    private final List<Vec3> flightWaypoints = new ArrayList<>();
    private int waypointIndex;
    private Vec3 routeTarget;

    public EntityFollowModule() {
        super(ProjectileAuraAddon.CATEGORY, "entity-follow",
            "Automatically flies above and follows selected entities, avoiding blocks.");
    }

    @Override
    public void onActivate() {
        target = null;
        clickTimer = 0;
        stuckTicks = 0;
        lastPosition = null;
        pathRetryTicks = 0;
        clearRoute();
        forgetOwner();
        if (mc.player != null) lockedYaw = mc.player.getYRot();
    }

    @Override
    public void onDeactivate() {
        clearRoute();
        restoreFlight();
        target = null;
        clickTimer = 0;
    }

    private List<String> normalizedNamePriorities() {
        List<String> filters = new ArrayList<>();
        for (String entry : namePriorities.get()) {
            if (entry == null) continue;
            String filter = entry.trim().toLowerCase(Locale.ROOT);
            if (!filter.isEmpty()) filters.add(filter);
        }
        return filters;
    }

    private int namePriority(LivingEntity entity, List<String> filters) {
        if (filters.isEmpty()) return 0;
        String name = entity.getDisplayName().getString().toLowerCase(Locale.ROOT);
        for (int i = 0; i < filters.size(); i++) {
            if (name.contains(filters.get(i))) return i;
        }
        return Integer.MAX_VALUE;
    }

    private boolean allowed(LivingEntity entity, List<String> filters) {
        if (entity == null || entity == mc.player || !entity.isAlive() || entity.isRemoved()) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if (requireSight.get() && !PlayerUtils.canSeeEntity(entity)) return false;
        return namePriority(entity, filters) != Integer.MAX_VALUE;
    }

    private LivingEntity findTarget() {
        if (mc.level == null || mc.player == null) return null;
        List<String> filters = normalizedNamePriorities();
        LivingEntity best = null;
        int bestPriority = Integer.MAX_VALUE;
        double bestDistance = Double.POSITIVE_INFINITY;
        double maxDistanceSquared = range.get() * range.get();

        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !allowed(living, filters)) continue;
            double distance = mc.player.distanceToSqr(living);
            if (!Double.isFinite(distance) || distance > maxDistanceSquared) continue;

            int priority = namePriority(living, filters);
            if (priority < bestPriority || (priority == bestPriority && distance < bestDistance)) {
                best = living;
                bestPriority = priority;
                bestDistance = distance;
            }
        }
        return best;
    }

    private boolean isFlightSegmentClear(LocalPlayer player, Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double distance = delta.length();
        if (!Double.isFinite(distance)) return false;

        int samples = Math.max(1, (int) Math.ceil(distance / 0.25));
        AABB startBox = player.getBoundingBox().move(from.subtract(player.position()));
        for (int i = 1; i <= samples; i++) {
            double fraction = (double) i / samples;
            if (!mc.level.noCollision(player, startBox.move(delta.scale(fraction)))) return false;
        }
        return true;
    }

    private void clearRoute() {
        flightWaypoints.clear();
        waypointIndex = 0;
        routeTarget = null;
    }

    /**
     * Uses a persistent A* route only while direct flight is obstructed.
     * The pathfinder's virtual navigation grid is offset one block upward;
     * collision checks always use the actual player hitbox.
     */
    private Vec3 getSteeringPoint(LocalPlayer player, Vec3 destination) {
        Vec3 current = player.position();

        if (isFlightSegmentClear(player, current, destination)) {
            clearRoute();
            pathRetryTicks = 0;
            return destination;
        }

        if (!usePathfinding.get()) return current;

        if (!flightWaypoints.isEmpty()
            && (routeTarget == null || routeTarget.distanceToSqr(target.position()) > 9.0)) {
            clearRoute();
        }

        while (waypointIndex < flightWaypoints.size()
            && current.distanceTo(flightWaypoints.get(waypointIndex)) <= 0.8) {
            waypointIndex++;
        }
        if (waypointIndex >= flightWaypoints.size()) clearRoute();

        if (flightWaypoints.isEmpty()) {
            if (pathRetryTicks > 0) {
                pathRetryTicks--;
                return current;
            }

            List<Vec3> route = FlightPathfinder.findPath(mc.level, player, destination);
            if (route.isEmpty()) {
                // A failed search is not permission to push into the obstacle.
                pathRetryTicks = 10;
                return current;
            }

            flightWaypoints.addAll(route);
            waypointIndex = 0;
            routeTarget = target.position();
        }

        Vec3 waypoint = flightWaypoints.get(waypointIndex);
        if (!isFlightSegmentClear(player, current, waypoint)) {
            // The world or player position changed since planning. Replan
            // rather than repeatedly applying velocity into a blocked segment.
            clearRoute();
            pathRetryTicks = 0;
            return current;
        }

        return waypoint;
    }

    private void detectStuck(LocalPlayer player, Vec3 requestedMovement) {
        Vec3 position = player.position();
        if (lastPosition != null && requestedMovement.lengthSqr() > 0.04
            && position.distanceToSqr(lastPosition) < 0.0064) {
            stuckTicks++;
        } else {
            stuckTicks = 0;
        }
        lastPosition = position;

        if (stuckTicks >= 12) {
            stuckTicks = 0;
            clearRoute();
            pathRetryTicks = 0;
        }
    }

    @EventHandler
    private void onEntityRemoved(EntityRemovedEvent event) {
        if (!isActive() || !addKilledName.get() || !(event.entity instanceof LivingEntity living)) return;
        if (living == mc.player || !living.isDeadOrDying()) return;

        String killedName = living.getDisplayName().getString().trim();
        if (killedName.isEmpty()) return;

        List<String> updated = new ArrayList<>(namePriorities.get());
        boolean exists = updated.stream().anyMatch(s -> s != null
            && s.trim().equalsIgnoreCase(killedName));
        if (!exists) {
            updated.add(killedName);
            namePriorities.set(updated);
            info("Added killed entity name to Name Priority: %s", killedName);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            clearRoute();
            restoreFlight();
            target = null;
            return;
        }

        if (owner != player) {
            clearRoute();
            restoreFlight();
            owner = player;
            Abilities abilities = player.getAbilities();
            oldMayFly = abilities.mayfly;
            oldFlying = abilities.flying;
            oldFlyingSpeed = abilities.getFlyingSpeed();
            lockedYaw = player.getYRot();
        }

        if (player.isSpectator() || player.isDeadOrDying() || player.isPassenger()) {
            clearRoute();
            restoreFlight();
            target = null;
            return;
        }

        if (lockYaw.get()) {
            player.setYRot(lockedYaw);
            player.setYHeadRot(lockedYaw);
            player.setYBodyRot(lockedYaw);
        }

        target = findTarget();
        if (target == null) {
            clearRoute();
            player.setDeltaMovement(Vec3.ZERO);
            clickTimer = 0;
            return;
        }

        Abilities abilities = player.getAbilities();
        abilities.mayfly = true;
        abilities.flying = true;
        abilities.setFlyingSpeed(0.05f);

        Vec3 destination = new Vec3(target.getX(),
            target.getY() + heightOffset.get(), target.getZ());
        Vec3 steeringPoint = getSteeringPoint(player, destination);
        Vec3 difference = steeringPoint.subtract(player.position());
        double distance = difference.length();

        if (!Double.isFinite(distance) || distance <= arrivalDistance.get()) {
            player.setDeltaMovement(Vec3.ZERO);
        } else {
            double step = Math.min(speed.get(), distance);
            Vec3 movement = difference.scale(step / distance);
            detectStuck(player, movement);
            player.setDeltaMovement(movement);
        }

        if (autoClick.get()) {
            clickTimer++;
            if (clickTimer >= clickInterval.get()) {
                Utils.leftClick();
                clickTimer = 0;
            }
        } else {
            clickTimer = 0;
        }
    }

    private void restoreFlight() {
        if (owner != null && owner == mc.player && mc.level != null && !owner.isSpectator()) {
            Abilities abilities = owner.getAbilities();
            abilities.mayfly = oldMayFly;
            abilities.flying = oldFlying && oldMayFly;
            abilities.setFlyingSpeed(oldFlyingSpeed);
        }
        forgetOwner();
    }

    private void forgetOwner() {
        owner = null;
    }

    @Override
    public String getInfoString() {
        return target == null ? null : target.getDisplayName().getString();
    }
}
