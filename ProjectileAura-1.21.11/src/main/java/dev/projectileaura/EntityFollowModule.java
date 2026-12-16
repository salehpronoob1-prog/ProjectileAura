package dev.projectileaura;

import meteordevelopment.meteorclient.events.entity.EntityRemovedEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ground-based entity follower powered by Baritone's real path executor.
 * Optional KillAura attacks the selected target once it is within reach.
 */
public final class EntityFollowModule extends Module {
    public enum SpeedMode {
        Walk,
        Sprint
    }

    private final SettingGroup targeting = settings.createGroup("Targeting");
    private final SettingGroup movement = settings.createGroup("Movement");
    private final SettingGroup combat = settings.createGroup("Kill Aura");

    private final Setting<Set<EntityType<?>>> entities = targeting.add(new EntityTypeListSetting.Builder()
        .name("entities").description("Select exactly which entity types can be followed and attacked.")
        .defaultValue(Set.of(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.CREEPER,
            EntityType.SPIDER, EntityType.ENDERMAN, EntityType.WITCH, EntityType.SLIME,
            EntityType.PHANTOM, EntityType.BLAZE, EntityType.DROWNED, EntityType.HUSK,
            EntityType.STRAY, EntityType.PILLAGER, EntityType.VINDICATOR, EntityType.EVOKER,
            EntityType.RAVAGER, EntityType.WITHER_SKELETON, EntityType.GHAST,
            EntityType.MAGMA_CUBE)).build());

    private final Setting<List<String>> namePriorities = targeting.add(new StringListSetting.Builder()
        .name("name-priority").description("Ordered nametag text filters. First entry has highest priority; empty means any selected entity.")
        .defaultValue(new ArrayList<>()).build());

    private final Setting<Boolean> requireSight = targeting.add(new BoolSetting.Builder()
        .name("require-line-of-sight").description("Only select targets currently visible without blocks obstructing the view. Disable to path around walls.")
        .defaultValue(false).build());

    private final Setting<Double> range = targeting.add(new DoubleSetting.Builder()
        .name("range").description("Maximum distance to acquire a target.")
        .defaultValue(30).min(1).sliderRange(1, 128).decimalPlaces(1).build());

    private final Setting<SpeedMode> speedMode = movement.add(new EnumSetting.Builder<SpeedMode>()
        .name("speed").description("Baritone walking pace: normal walking or sprinting.")
        .defaultValue(SpeedMode.Sprint).build());

    private final Setting<Boolean> killAura = combat.add(new BoolSetting.Builder()
        .name("kill-aura").description("Automatically attack the selected target when it is within reach and visible.")
        .defaultValue(true).build());

    private final Setting<Double> attackRange = combat.add(new DoubleSetting.Builder()
        .name("attack-range").description("Maximum distance for KillAura attacks.")
        .defaultValue(3.2).min(1).sliderRange(1, 6).decimalPlaces(1).visible(killAura::get).build());

    private final Setting<Integer> attackDelay = combat.add(new IntSetting.Builder()
        .name("attack-delay-ticks").description("Minimum client ticks between attack attempts.")
        .defaultValue(2).min(1).sliderRange(1, 20).visible(killAura::get).build());

    private final Setting<Boolean> rotateToTarget = combat.add(new BoolSetting.Builder()
        .name("rotate-to-target").description("Turn toward the target before attacking.")
        .defaultValue(true).visible(killAura::get).build());

    private final Setting<Boolean> addKilledName = targeting.add(new BoolSetting.Builder()
        .name("add-killed-name").description("Append a killed entity's displayed nametag text to Name Priority.")
        .defaultValue(false).build());

    private LivingEntity target;
    private int attackTimer;
    private int pathRetryTimer;
    private boolean baritoneUnavailableWarned;
    private BlockPos lastGoal;

    public EntityFollowModule() {
        super(ProjectileAuraAddon.CATEGORY, "entity-follow",
            "Follows selected entities on foot using Baritone pathfinding, with optional KillAura.");
    }

    @Override
    public void onActivate() {
        target = null;
        attackTimer = 0;
        pathRetryTimer = 0;
        baritoneUnavailableWarned = false;
        lastGoal = null;
    }

    @Override
    public void onDeactivate() {
        stopFollowing();
        target = null;
        attackTimer = 0;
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
        String displayName = entity.getDisplayName().getString().toLowerCase(Locale.ROOT);
        for (int i = 0; i < filters.size(); i++) {
            if (displayName.contains(filters.get(i))) return i;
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

    private void stopFollowing() {
        if (BaritoneFollowController.isControlling()) {
            BaritoneFollowController.cancel();
        }
        lastGoal = null;
        pathRetryTimer = 0;
    }

    private void updateBaritoneTarget(LivingEntity living) {
        BlockPos destination = living.blockPosition();
        boolean goalMoved = lastGoal == null || lastGoal.distSqr(destination) > 4.0;

        if (pathRetryTimer > 0) {
            pathRetryTimer--;
            return;
        }

        if (!goalMoved && BaritoneFollowController.isControlling()) {
            if (BaritoneFollowController.isPathActive()) return;

            // A completed GoalNear should already leave us close to the entity.
            // If still far away, cancel the stale process and request a new goal.
            if (mc.player.distanceTo(living) <= 3.0) {
                pathRetryTimer = 20;
                return;
            }
            BaritoneFollowController.cancel();
            lastGoal = null;
        }

        if (BaritoneFollowController.follow(destination, speedMode.get() == SpeedMode.Sprint)) {
            lastGoal = destination;
            pathRetryTimer = 5;
            baritoneUnavailableWarned = false;
        } else {
            pathRetryTimer = 40;
            if (!baritoneUnavailableWarned) {
                error("Baritone was not found or its API could not be loaded. Install the Fabric Baritone 1.21.11 build.");
                baritoneUnavailableWarned = true;
            }
        }
    }

    private void attackTarget(LocalPlayer player, LivingEntity living) {
        if (!killAura.get() || player.distanceTo(living) > attackRange.get()) return;
        if (!PlayerUtils.canSeeEntity(living)) return;

        attackTimer++;
        if (attackTimer < attackDelay.get()) return;

        if (rotateToTarget.get()) {
            Vec3 direction = living.getBoundingBox().getCenter().subtract(player.getEyePosition());
            double horizontal = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
            float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
            float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, horizontal));
            player.setYRot(yaw);
            player.setYHeadRot(yaw);
            player.setXRot(pitch);
        }

        if (mc.gameMode != null) {
            mc.gameMode.attack(player, living);
            player.swing(InteractionHand.MAIN_HAND);
        }
        attackTimer = 0;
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
            info("Added killed entity nametag to Name Priority: %s", killedName);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.gameMode == null) {
            stopFollowing();
            target = null;
            attackTimer = 0;
            return;
        }

        LivingEntity previousTarget = target;
        target = findTarget();
        if (target != previousTarget) stopFollowing();

        if (target == null) {
            stopFollowing();
            attackTimer = 0;
            return;
        }

        double distance = player.distanceTo(target);
        if (killAura.get() && distance <= attackRange.get() && PlayerUtils.canSeeEntity(target)) {
            stopFollowing();
            attackTarget(player, target);
            return;
        }

        if (!killAura.get() && distance <= 2.5) {
            stopFollowing();
            return;
        }

        attackTimer = 0;
        updateBaritoneTarget(target);
    }

    @Override
    public String getInfoString() {
        return target == null ? null : target.getDisplayName().getString();
    }
}
