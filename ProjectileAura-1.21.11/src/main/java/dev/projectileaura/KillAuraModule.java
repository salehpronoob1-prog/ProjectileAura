package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Selects and attacks living targets while delegating navigation to the
 * Baritone instance already loaded in the client. Baritone is only given a
 * moving GoalNear; all player aiming and attacks remain in this module.
 */
public final class KillAuraModule extends Module {
    private final SettingGroup targeting = settings.getDefaultGroup();
    private final SettingGroup combat = settings.createGroup("Combat");
    private final SettingGroup navigation = settings.createGroup("Baritone");

    private final Setting<Set<EntityType<?>>> entities = targeting.add(
        new EntityTypeListSetting.Builder()
            .name("entities").description("Entity types KillAura may target.")
            .onlyAttackable().defaultValue(EntityType.ZOMBIE).build());

    private final Setting<List<String>> namePriorities = targeting.add(
        new StringListSetting.Builder()
            .name("name-priority")
            .description("Ordered name filters. Earlier entries always win; leave empty to target any selected entity type.")
            .defaultValue(new ArrayList<>()).build());

    private final Setting<Double> targetRange = targeting.add(
        new DoubleSetting.Builder().name("target-range")
            .description("Maximum distance for acquiring targets.")
            .defaultValue(48).min(1).sliderRange(4, 128).build());

    private final Setting<Double> attackRange = combat.add(
        new DoubleSetting.Builder().name("attack-range")
            .description("Maximum distance at which KillAura attacks.")
            .defaultValue(3.2).min(1).sliderRange(1, 6).build());

    private final Setting<Integer> attackDelay = combat.add(
        new IntSetting.Builder().name("attack-delay-ticks")
            .description("Minimum ticks between attacks.")
            .defaultValue(1).min(1).sliderRange(1, 20).build());

    private final Setting<Boolean> rotate = combat.add(
        new BoolSetting.Builder().name("rotate")
            .description("Aim the player's view at the selected target. Baritone itself never controls rotation.")
            .defaultValue(true).build());

    private final Setting<Double> rotationSpeed = combat.add(
        new DoubleSetting.Builder().name("rotation-speed")
            .description("Maximum yaw/pitch change per tick.")
            .defaultValue(180).min(1).sliderRange(1, 180).build());

    private final Setting<Boolean> requireSight = combat.add(
        new BoolSetting.Builder().name("require-line-of-sight")
            .description("Only attack targets visible to the player.")
            .defaultValue(false).build());

    private final Setting<Boolean> useBaritone = navigation.add(
        new BoolSetting.Builder().name("use-baritone")
            .description("Use the already-installed Baritone instance to path toward the selected target.")
            .defaultValue(true).build());

    private final Setting<Integer> approachDistance = navigation.add(
        new IntSetting.Builder().name("approach-distance")
            .description("Stop Baritone this many blocks from the target.")
            .defaultValue(2).min(1).sliderRange(1, 6).build());

    private final Setting<Integer> repathDistance = navigation.add(
        new IntSetting.Builder().name("repath-distance")
            .description("Update the moving Baritone goal after the target moves this many blocks.")
            .defaultValue(2).min(1).sliderRange(1, 8).build());

    private LivingEntity target;
    private UUID targetId;
    private BlockPos lastGoal;
    private int attackTimer;
    private boolean baritoneAvailable;

    public KillAuraModule() {
        super(ProjectileAuraAddon.CATEGORY, "kill-aura",
            "Prioritized melee targeting with independent view rotation and Baritone navigation.");
    }

    @Override public void onActivate() {
        target = null;
        targetId = null;
        lastGoal = null;
        attackTimer = 0;
        baritoneAvailable = isBaritoneAvailable();
    }

    @Override public void onDeactivate() {
        clearBaritoneGoal();
        target = null;
        targetId = null;
        lastGoal = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            clearBaritoneGoal();
            target = null;
            targetId = null;
            lastGoal = null;
            return;
        }

        target = selectTarget();
        if (target == null) {
            targetId = null;
            lastGoal = null;
            clearBaritoneGoal();
            attackTimer = 0;
            return;
        }

        if (!target.getUUID().equals(targetId)) {
            targetId = target.getUUID();
            lastGoal = null;
            attackTimer = 0;
        }

        if (useBaritone.get()) updateBaritoneGoal(target);
        else clearBaritoneGoal();

        if (rotate.get()) rotateToward(target);

        if (mc.player.distanceTo(target) <= attackRange.get()
            && (!requireSight.get() || PlayerUtils.canSeeEntity(target))) {
            attackTimer++;
            if (attackTimer >= attackDelay.get()) {
                mc.gameMode.attack(mc.player, target);
                mc.player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                attackTimer = 0;
            }
        } else {
            attackTimer = 0;
        }
    }

    private LivingEntity selectTarget() {
        List<String> filters = normalizedPriorities();
        LivingEntity best = null;
        int bestPriority = Integer.MAX_VALUE;
        double bestDistance = Double.POSITIVE_INFINITY;
        double maxSquared = targetRange.get() * targetRange.get();

        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living == mc.player
                || !living.isAlive() || !entities.get().contains(living.getType())) continue;
            if (living instanceof Player player
                && (player.isCreative() || !Friends.get().shouldAttack(player))) continue;

            double distance = mc.player.distanceToSqr(living);
            if (!Double.isFinite(distance) || distance > maxSquared) continue;

            int priority = namePriority(living, filters);
            if (priority == Integer.MAX_VALUE) continue;

            if (priority < bestPriority || (priority == bestPriority && distance < bestDistance)) {
                best = living;
                bestPriority = priority;
                bestDistance = distance;
            }
        }
        return best;
    }

    private List<String> normalizedPriorities() {
        List<String> result = new ArrayList<>();
        for (String value : namePriorities.get()) {
            if (value != null && !value.isBlank()) result.add(value.trim().toLowerCase(Locale.ROOT));
        }
        return result;
    }

    private static int namePriority(LivingEntity entity, List<String> filters) {
        if (filters.isEmpty()) return 0;
        List<String> names = new ArrayList<>();
        collectNames(entity, names, new java.util.HashSet<>(), 0);
        if (names.isEmpty()) names.add(normalizeName(entity.getDisplayName().getString()));
        for (int i = 0; i < filters.size(); i++) {
            String filter = normalizeName(filters.get(i));
            for (String name : names) {
                if (!filter.isEmpty() && containsWholePhrase(name, filter)) return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    private static void collectNames(net.minecraft.world.entity.Entity entity, List<String> names,
                                     Set<UUID> visited, int depth) {
        if (entity == null || depth > 8 || !visited.add(entity.getUUID())) return;
        if (entity.getCustomName() != null) {
            String name = normalizeName(entity.getCustomName().getString());
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        for (net.minecraft.world.entity.Entity passenger : entity.getPassengers()) {
            collectNames(passenger, names, visited, depth + 1);
        }
    }

    private static String normalizeName(String raw) {
        if (raw == null) return "";
        String value = raw.replaceAll("(?i)\\\\s*[0-9][0-9,.]*\\\\s*[KMBTQ]?\\\\s*/\\\\s*[0-9][0-9,.]*\\\\s*[KMBTQ]?.*$", "");
        return value.replaceAll("[^\\\\p{L}\\\\p{N}\\\\s'’-]", " ")
            .replaceAll("\\\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static boolean containsWholePhrase(String text, String phrase) {
        int from = 0;
        while ((from = text.indexOf(phrase, from)) >= 0) {
            int end = from + phrase.length();
            boolean left = from == 0 || !Character.isLetterOrDigit(text.codePointBefore(from));
            boolean right = end == text.length() || !Character.isLetterOrDigit(text.codePointAt(end));
            if (left && right) return true;
            from = end;
        }
        return false;
    }

    private void rotateToward(LivingEntity entity) {
        var eye = mc.player.getEyePosition();
        var point = entity.getBoundingBox().getCenter();
        double dx = point.x - eye.x;
        double dy = point.y - eye.y;
        double dz = point.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        float cap = (float) Math.min(180, rotationSpeed.get());
        float yawDelta = (float) Math.IEEEremainder(yaw - mc.player.getYRot(), 360);
        float pitchDelta = pitch - mc.player.getXRot();
        mc.player.setYRot(mc.player.getYRot() + clamp(yawDelta, cap));
        mc.player.setYHeadRot(mc.player.getYRot());
        mc.player.setXRot(Math.max(-90, Math.min(90, mc.player.getXRot() + clamp(pitchDelta, cap))));
    }

    private static float clamp(float value, float cap) {
        return Math.max(-cap, Math.min(cap, value));
    }

    private void updateBaritoneGoal(LivingEntity entity) {
        BlockPos destination = entity.blockPosition();
        if (lastGoal != null && lastGoal.distSqr(destination) < (long) repathDistance.get() * repathDistance.get()) {
            return;
        }
        try {
            Class<?> api = Class.forName("baritone.api.BaritoneAPI");
            Object provider = api.getMethod("getProvider").invoke(null);
            Class<?> providerApi = Class.forName("baritone.api.IBaritoneProvider");
            Object baritone = providerApi.getMethod("getPrimaryBaritone").invoke(provider);
            Class<?> goalNear = Class.forName("baritone.api.pathing.goals.GoalNear");
            Constructor<?> constructor = goalNear.getConstructor(BlockPos.class, int.class);
            Object goal = constructor.newInstance(destination, approachDistance.get());
            Class<?> baritoneApi = Class.forName("baritone.api.IBaritone");
            Object process = baritoneApi.getMethod("getCustomGoalProcess").invoke(baritone);
            Class<?> processApi = Class.forName("baritone.api.process.ICustomGoalProcess");
            Method setGoalAndPath = findMethod(processApi, "setGoalAndPath", 1);
            if (setGoalAndPath == null) throw new NoSuchMethodException("setGoalAndPath");
            setGoalAndPath.invoke(process, goal);
            lastGoal = destination;
            baritoneAvailable = true;
        } catch (ReflectiveOperationException | LinkageError exception) {
            if (baritoneAvailable) warning("Baritone navigation unavailable: %s", exception.getClass().getSimpleName());
            baritoneAvailable = false;
        }
    }

    private void clearBaritoneGoal() {
        if (lastGoal == null) return;
        try {
            Class<?> api = Class.forName("baritone.api.BaritoneAPI");
            Object provider = api.getMethod("getProvider").invoke(null);
            Class<?> providerApi = Class.forName("baritone.api.IBaritoneProvider");
            Object baritone = providerApi.getMethod("getPrimaryBaritone").invoke(provider);
            Class<?> baritoneApi = Class.forName("baritone.api.IBaritone");
            Object pathing = baritoneApi.getMethod("getPathingBehavior").invoke(baritone);
            Class<?> pathingApi = Class.forName("baritone.api.behavior.IPathingBehavior");
            Method cancel = findMethod(pathingApi, "cancelEverything", 0);
            if (cancel != null) cancel.invoke(pathing);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Baritone may have been unloaded during disconnect or shutdown.
        }
        lastGoal = null;
    }

    private static boolean isBaritoneAvailable() {
        try {
            Class.forName("baritone.api.BaritoneAPI");
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static Method findMethod(Class<?> type, String name, int parameters) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) return method;
        }
        return null;
    }

    @Override public String getInfoString() {
        return target == null ? (baritoneAvailable ? "Searching" : "No Baritone") : target.getName().getString();
    }
}
