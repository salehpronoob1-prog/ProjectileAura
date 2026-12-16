package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Autonomous flight that follows a selected living entity from above.
 * Targeting and movement are independent of ProjectileAura.
 */
public final class EntityFollowModule extends Module {
    public enum Priority {
        Nearest,
        LowestHealth,
        HighestHealth
    }

    private final SettingGroup targeting = settings.createGroup("Targeting");
    private final SettingGroup movement = settings.createGroup("Flight");

    private final Setting<Boolean> hostile = targeting.add(new BoolSetting.Builder()
        .name("hostile-mobs").description("Allow hostile mobs as targets.")
        .defaultValue(true).build());
    private final Setting<Boolean> passive = targeting.add(new BoolSetting.Builder()
        .name("passive-mobs").description("Allow passive non-player, non-hostile mobs.")
        .defaultValue(false).build());
    private final Setting<Boolean> animals = targeting.add(new BoolSetting.Builder()
        .name("animals").description("Allow animals as targets.")
        .defaultValue(false).build());
    private final Setting<Boolean> players = targeting.add(new BoolSetting.Builder()
        .name("players").description("Allow other players as targets.")
        .defaultValue(false).build());
    private final Setting<Boolean> allLiving = targeting.add(new BoolSetting.Builder()
        .name("all-living").description("Allow every living entity; overrides the category toggles.")
        .defaultValue(false).build());
    private final Setting<Double> range = targeting.add(new DoubleSetting.Builder()
        .name("range").description("Maximum target detection distance in blocks.")
        .defaultValue(30).min(1).sliderRange(1, 128).decimalPlaces(1).build());
    private final Setting<Priority> priority = targeting.add(new EnumSetting.Builder<Priority>()
        .name("priority").description("How to choose between valid targets.")
        .defaultValue(Priority.Nearest).build());

    private final Setting<Double> heightOffset = movement.add(new DoubleSetting.Builder()
        .name("height-offset").description("Desired height above the target's feet.")
        .defaultValue(30).min(0).sliderRange(0, 100).decimalPlaces(1).build());
    private final Setting<Double> speed = movement.add(new DoubleSetting.Builder()
        .name("speed").description("Maximum follow movement in blocks per tick.")
        .defaultValue(0.5).min(0.05).sliderRange(0.05, 3).decimalPlaces(2).build());
    private final Setting<Double> arrivalDistance = movement.add(new DoubleSetting.Builder()
        .name("arrival-distance").description("Stop moving when this close to the desired position.")
        .defaultValue(0.5).min(0.05).sliderRange(0.05, 3).decimalPlaces(2).build());

    private LocalPlayer owner;
    private boolean oldMayFly;
    private boolean oldFlying;
    private float oldFlyingSpeed;
    private LivingEntity target;

    public EntityFollowModule() {
        super(ProjectileAuraAddon.CATEGORY, "entity-follow",
            "Automatically flies above and follows a selected living entity.");
    }

    @Override
    public void onActivate() {
        target = null;
        forgetOwner();
    }

    @Override
    public void onDeactivate() {
        restoreFlight();
        target = null;
    }

    private boolean allowed(LivingEntity entity) {
        if (entity == null || entity == mc.player || !entity.isAlive() || entity.isRemoved()) return false;
        if (entity instanceof Player player) {
            if (!allLiving.get() && !players.get()) return false;
            if (player.isSpectator() || player.isCreative()) return false;
        } else if (allLiving.get()) {
            return true;
        } else {
            boolean isHostile = entity instanceof Monster;
            boolean isAnimal = entity instanceof Animal;
            boolean isPassive = !isHostile && !(entity instanceof Player);
            if (!(hostile.get() && isHostile)
                && !(animals.get() && isAnimal)
                && !(passive.get() && isPassive)) return false;
        }
        return true;
    }

    private LivingEntity findTarget() {
        if (mc.level == null || mc.player == null) return null;

        LivingEntity best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        float bestHealth = priority.get() == Priority.LowestHealth
            ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        double maxDistanceSquared = range.get() * range.get();

        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !allowed(living)) continue;

            double distance = mc.player.distanceToSqr(living);
            if (!Double.isFinite(distance) || distance > maxDistanceSquared) continue;

            float health = living.getHealth();
            boolean better;
            if (best == null) better = true;
            else better = switch (priority.get()) {
                case Nearest -> distance < bestDistance;
                case LowestHealth -> health < bestHealth
                    || (health == bestHealth && distance < bestDistance);
                case HighestHealth -> health > bestHealth
                    || (health == bestHealth && distance < bestDistance);
            };

            if (better) {
                best = living;
                bestDistance = distance;
                bestHealth = health;
            }
        }

        return best;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            restoreFlight();
            target = null;
            return;
        }

        if (owner != player) {
            restoreFlight();
            owner = player;
            Abilities abilities = player.getAbilities();
            oldMayFly = abilities.mayfly;
            oldFlying = abilities.flying;
            oldFlyingSpeed = abilities.getFlyingSpeed();
        }

        if (player.isSpectator() || player.isDeadOrDying() || player.isPassenger()) {
            restoreFlight();
            target = null;
            return;
        }

        target = findTarget();
        if (target == null) {
            player.setDeltaMovement(Vec3.ZERO);
            return;
        }

        // Enable creative-style flight locally while this module is active.
        Abilities abilities = player.getAbilities();
        abilities.mayfly = true;
        abilities.flying = true;
        abilities.setFlyingSpeed(0.05f);

        Vec3 destination = new Vec3(
            target.getX(),
            target.getY() + heightOffset.get(),
            target.getZ()
        );
        Vec3 difference = destination.subtract(player.position());
        double distance = difference.length();
        if (!Double.isFinite(distance) || distance <= arrivalDistance.get()) {
            player.setDeltaMovement(Vec3.ZERO);
            return;
        }

        double step = Math.min(speed.get(), distance);
        player.setDeltaMovement(difference.scale(step / distance));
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
        return target == null ? null : target.getName().getString();
    }
}
