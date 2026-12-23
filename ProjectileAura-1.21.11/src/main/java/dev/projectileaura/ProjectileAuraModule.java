package dev.projectileaura;

import meteordevelopment.meteorclient.events.entity.EntityRemovedEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;

/** Projectile combat with ordered name priorities and closest-first selection within each priority. */
public class ProjectileAuraModule extends Module {
    private final SettingGroup physics = settings.getDefaultGroup();
    private final SettingGroup targeting = settings.createGroup("Targeting");
    private final SettingGroup rotation = settings.createGroup("Rotation");
    private final SettingGroup attack = settings.createGroup("Attack");
    // Slider ranges are for quick adjustment. Typed numeric values may extend
    // beyond those ranges, subject to physical safety checks in Ballistics.
    private final Setting<Double> speed = physics.add(new DoubleSetting.Builder()
        .name("arrow-speed").description("Arrow launch speed in blocks/tick. Precise values can be typed.")
        .defaultValue(1.5).min(0.0001).sliderRange(0.1, 10.0)
        .decimalPlaces(5).onSliderRelease().build());

    private final Setting<Double> gravity = physics.add(new DoubleSetting.Builder()
        .name("gravity").description("Gravity per tick. Vanilla arrows typically use 0.05.")
        .defaultValue(0.05).sliderRange(-0.1, 0.3)
        .decimalPlaces(5).onSliderRelease().build());

    private final Setting<Double> drag = physics.add(new DoubleSetting.Builder()
        .name("drag").description("Velocity retention per tick. Vanilla arrows use about 0.99.")
        .defaultValue(0.99).min(0.0001).sliderRange(0.8, 1.2)
        .decimalPlaces(6).onSliderRelease().build());

    private final Setting<Set<EntityType<?>>> entities = targeting.add(new EntityTypeListSetting.Builder()
        .name("entities").description("Select the types of entities to target.")
        .onlyAttackable().defaultValue(EntityType.SKELETON).build());

    // Retain the old setting only to migrate existing saved configurations.
    private final Setting<String> legacyNameContains = targeting.add(new StringSetting.Builder()
        .name("name-contains").description("Legacy name filter; migrated automatically.")
        .defaultValue("").visible(() -> false).build());

    private final Setting<List<String>> namePriorities = targeting.add(new StringListSetting.Builder()
        .name("name-contains-priority")
        .description("Matches names on the entity and all nested passengers. More specific variants should be placed above general names (Raging Ghost above Ghost).")
        .defaultValue(new ArrayList<>(List.of("Raging Ghost", "Ghost"))).build());

    private final Setting<Boolean> addKilledName = targeting.add(new BoolSetting.Builder()
        .name("add-killed-name")
        .description("Automatically learn custom passenger nametags from nearby selected mob types and add newly discovered variants to Name Contains Priority.")
        .defaultValue(true).build());

    private final Setting<Double> range = targeting.add(new DoubleSetting.Builder()
        .name("target-range").description("Maximum target distance; type numbers beyond slider range.")
        .defaultValue(24).min(0.1).sliderRange(1, 128).decimalPlaces(2)
        .onSliderRelease().build());

    private final Setting<Double> aimHeight = targeting.add(new DoubleSetting.Builder()
        .name("aim-height").description("Aim at a fraction of target height (0 feet, 1 head).")
        .defaultValue(0.65).sliderRange(0, 1).decimalPlaces(4)
        .onSliderRelease().build());

    private final Setting<Double> extraHeight = targeting.add(new DoubleSetting.Builder()
        .name("vertical-offset").description("Additional vertical offset in blocks.")
        .defaultValue(0).sliderRange(-2, 2).decimalPlaces(4)
        .onSliderRelease().build());

    private final Setting<Boolean> lead = targeting.add(new BoolSetting.Builder()
        .name("lead-moving-targets").description("Lead moving targets using smoothed entity velocity.")
        .defaultValue(true).build());

    private final Setting<Boolean> requireSight = targeting.add(new BoolSetting.Builder()
        .name("require-line-of-sight").description("Avoid locking onto entities hidden behind walls.")
        .defaultValue(true).build());
    private final Setting<Boolean> highestHpPriority = targeting.add(new BoolSetting.Builder()
    .name("highest-hp-priority")
    .description("Prioritize entities with the highest current HP over closer entities.")
    .defaultValue(false).build());

    private final Setting<Boolean> aim = rotation.add(new BoolSetting.Builder()
        .name("auto-aim").description("Turn toward the calculated projectile intercept.")
        .defaultValue(true).build());

    private final Setting<Double> rotationSpeed = rotation.add(new DoubleSetting.Builder()
        .name("rotation-speed").description("Maximum degrees per tick; 180 is almost instant.")
        .defaultValue(12).min(0.01).sliderRange(1, 180).decimalPlaces(2)
        .onSliderRelease().build());

    public enum AutoShiftMode {
        Packet,
        Normal
    }

    private final Setting<Boolean> autoShift = attack.add(new BoolSetting.Builder()
        .name("auto-shift")
        .description("Automatically sneak while ProjectileAura is active.")
        .defaultValue(false).build());

    private final Setting<AutoShiftMode> autoShiftMode = attack.add(new EnumSetting.Builder<AutoShiftMode>()
        .name("auto-shift-mode")
        .description("Packet sends a player-input packet with sneak enabled or disabled. Normal forces Minecraft's local sneak key state and animation.")
        .defaultValue(AutoShiftMode.Packet)
        .visible(autoShift::get)
        .build());

    private final Setting<Boolean> autoFire = attack.add(new BoolSetting.Builder()
        .name("auto-fire").description("Automatically left-click when correctly aimed at the highest-priority valid enemy.")
        .defaultValue(true).build());

    private final Setting<Boolean> fireInGuis = attack.add(new BoolSetting.Builder()
        .name("fire-in-guis")
        .description("Keep firing while inventory and other client screens are open. Can interact with menus depending on the server.")
        .defaultValue(true).visible(autoFire::get).build());

    private final Setting<Boolean> oneClickPerTarget = attack.add(new BoolSetting.Builder()
        .name("one-click-per-target")
        .description("When enabled, sends exactly one left-click for each target UUID instead of repeating auto-fire. This does not guarantee a kill.")
        .defaultValue(false).visible(autoFire::get).build());

    private final Setting<Integer> fireInterval = attack.add(new IntSetting.Builder()
        .name("fire-interval-ticks").description("Minimum client ticks between left clicks (20 ticks = about 1 second).")
        .defaultValue(5).min(1).sliderRange(1, 40)
        .visible(autoFire::get).build());

    private final Setting<Double> fireTolerance = attack.add(new DoubleSetting.Builder()
        .name("fire-aim-tolerance").description("Maximum yaw and pitch error, in degrees, before firing.")
        .defaultValue(2.0).min(0.01).sliderRange(0.25, 15.0)
        .decimalPlaces(2).onSliderRelease().visible(autoFire::get).build());

    private static volatile long lastAutoFireNanos;
    private static volatile boolean routePriorityActive;
    private final Set<UUID> oneClickTargets = new HashSet<>();
    private boolean normalShiftForced;
    private boolean previousShiftState;
    private boolean packetShiftForced;
    private Input lastPlayerInput = new Input(false, false, false, false, false, false, false);

    public static boolean hasRoutePriority() {
        return routePriorityActive;
    }

    public static long getLastAutoFireNanos() {
        return lastAutoFireNanos;
    }

    public boolean matchesSelectedEntity(LivingEntity entity) {
        if (entity == null || !entity.isAlive() || !entities.get().contains(entity.getType())) return false;
        return namePriority(entity, normalizedNamePriorities()) != Integer.MAX_VALUE;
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

    @EventHandler
    private void onEntityRemoved(EntityRemovedEvent event) {
        if (!isActive() || !addKilledName.get() || !(event.entity instanceof LivingEntity living)) return;
        if (living == mc.player || !living.isDeadOrDying()) return;

        // Learn the visible custom name from the carrier or any nested passenger.
        List<String> capturedNames = new ArrayList<>();
        collectPassengerNames(living, capturedNames, new java.util.HashSet<>(), 0);
        if (capturedNames.isEmpty()) return;

        List<String> updated = new ArrayList<>(namePriorities.get());
        boolean changed = false;
        for (String capturedName : capturedNames) {
            boolean exists = updated.stream().anyMatch(s -> s != null
                && s.trim().equalsIgnoreCase(capturedName));
            if (!exists) {
                // Newly discovered variants go above broad defaults such as "Ghost".
                updated.add(0, capturedName);
                changed = true;
                info("Learned mob variant: %s", capturedName);
            }
        }
        if (changed) namePriorities.set(updated);
    }

    private static int namePriority(LivingEntity entity, List<String> filters) {
        if (filters.isEmpty()) return 0;

        List<String> names = new ArrayList<>();
        collectPassengerNames(entity, names, new java.util.HashSet<>(), 0);
        if (names.isEmpty()) {
            collectDisplayNames(entity, names, new java.util.HashSet<>(), 0);
        }
        if (names.isEmpty()) return Integer.MAX_VALUE;

        // List order defines priority. Put "Raging Ghost" above "Ghost".
        for (int i = 0; i < filters.size(); i++) {
            String filter = normalizeVariantName(filters.get(i));
            if (filter.isEmpty()) continue;
            for (String name : names) {
                if (containsWholePhrase(name, filter)) return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Collects custom names recursively. Server minions often put the real
     * display name on an invisible Area Effect Cloud passenger instead of
     * on the visible carrier entity.
     */
    private static void collectPassengerNames(Entity entity, List<String> names,
                                              Set<java.util.UUID> visited, int depth) {
        if (entity == null || depth > 8 || !visited.add(entity.getUUID())) return;

        if (entity.getCustomName() != null) {
            String normalized = normalizeVariantName(entity.getCustomName().getString());
            if (!normalized.isEmpty() && !names.contains(normalized)) names.add(normalized);
        }

        for (Entity passenger : entity.getPassengers()) {
            collectPassengerNames(passenger, names, visited, depth + 1);
        }
    }

    private static void collectDisplayNames(Entity entity, List<String> names,
                                            Set<java.util.UUID> visited, int depth) {
        if (entity == null || depth > 8 || !visited.add(entity.getUUID())) return;
        String display = normalizeVariantName(entity.getDisplayName().getString());
        if (!display.isEmpty() && !names.contains(display)) names.add(display);
        for (Entity passenger : entity.getPassengers()) {
            collectDisplayNames(passenger, names, visited, depth + 1);
        }
    }

    /**
     * Removes formatting-only symbols and trailing health counters, turning
     * e.g. "Ghost ۞ 65.97B/66.66B ❤" into "Ghost".
     */
    private static String normalizeVariantName(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String value = raw.replaceAll("(?i)\\s*[0-9][0-9,.]*\\s*[KMBTQ]?\\s*/\\s*[0-9][0-9,.]*\\s*[KMBTQ]?.*$", "");
        value = value.replaceAll("[^\\p{L}\\p{N}\\s'’-]", " ");
        value = value.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        return value;
    }

    private static boolean containsWholePhrase(String text, String phrase) {
        int from = 0;
        while ((from = text.indexOf(phrase, from)) >= 0) {
            int end = from + phrase.length();
            boolean leftBoundary = from == 0 || !Character.isLetterOrDigit(text.codePointBefore(from));
            boolean rightBoundary = end == text.length() || !Character.isLetterOrDigit(text.codePointAt(end));
            if (leftBoundary && rightBoundary) return true;
            from = end;
        }
        return false;
    }

    private static final long SAFETY_RESCAN_NANOS = 30_000_000_000L;
    private long nextSafetyRescan;
    private int fireTimer;
    private LivingEntity lockedTarget;
    private Vec3 smoothedMotion = Vec3.ZERO;

    public ProjectileAuraModule() {
        super(ProjectileAuraAddon.CATEGORY, "projectile-aura",
            "Stable aiming for custom arrow weapons, with adjustable projectile physics.");
    }

    @Override public Module fromTag(CompoundTag tag) {
        // Settings absent from old profiles must not inherit another profile's names.
        legacyNameContains.set("");
        namePriorities.set(new ArrayList<>());
        super.fromTag(tag);
        String oldFilter = legacyNameContains.get().trim();
        if (namePriorities.get().isEmpty()) {
            if (!oldFilter.isEmpty()) {
                namePriorities.set(new ArrayList<>(List.of(oldFilter)));
            } else {
                // Seed existing profiles as well as fresh installs with the
                // known variants, with the more specific one first.
                namePriorities.set(new ArrayList<>(List.of("Raging Ghost", "Ghost")));
            }
        }
        legacyNameContains.set("");
        return this;
    }

    @Override public void onActivate() {
        routePriorityActive = false;
        oneClickTargets.clear();
        resetTarget();
        nextSafetyRescan = System.nanoTime() + SAFETY_RESCAN_NANOS;
    }

    @Override public void onDeactivate() {
        routePriorityActive = false;
        oneClickTargets.clear();
        restoreNormalShift();
        releasePacketShift();
        resetTarget();
    }

    private void updateNormalShift() {
        boolean shouldForce = autoShift.get() && autoShiftMode.get() == AutoShiftMode.Normal;
        if (shouldForce && !normalShiftForced) {
            previousShiftState = mc.options.keyShift.isDown();
            normalShiftForced = true;
        }

        if (shouldForce) {
            mc.options.keyShift.setDown(true);
        } else {
            restoreNormalShift();
        }
    }

    // Sneak is part of the player-input packet in Minecraft 1.21.11.
    // Send a fresh input packet when Packet mode changes state instead of waiting
    // for vanilla to emit the next input update.
    private void updatePacketShift() {
        boolean shouldForce = autoShift.get() && autoShiftMode.get() == AutoShiftMode.Packet;
        if (shouldForce == packetShiftForced) return;
        if (mc.player == null || mc.getConnection() == null) {
            packetShiftForced = false;
            return;
        }

        Input input = lastPlayerInput;
        mc.getConnection().send(new ServerboundPlayerInputPacket(new Input(
            input.forward(), input.backward(), input.left(), input.right(),
            input.jump(), shouldForce, input.sprint()
        )));
        packetShiftForced = shouldForce;
    }

    private void releasePacketShift() {
        if (packetShiftForced && mc.player != null && mc.getConnection() != null) {
            Input input = lastPlayerInput;
            mc.getConnection().send(new ServerboundPlayerInputPacket(new Input(
                input.forward(), input.backward(), input.left(), input.right(),
                input.jump(), false, input.sprint()
            )));
        }
        packetShiftForced = false;
    }

    private void restoreNormalShift() {
        if (!normalShiftForced || mc.options == null) return;
        mc.options.keyShift.setDown(previousShiftState);
        normalShiftForced = false;
    }

    private void resetTarget() {
        lockedTarget = null;
        smoothedMotion = Vec3.ZERO;
        fireTimer = 0;
    }

    private boolean validTarget(LivingEntity entity, double limitSquared) {
        if (entity == mc.player || !entity.isAlive() || !entities.get().contains(entity.getType())) return false;
        if (mc.player.distanceToSqr(entity) > limitSquared) return false;
        if (entity instanceof Player player && (player.isCreative() || !Friends.get().shouldAttack(player))) return false;
        return !requireSight.get() || PlayerUtils.canSeeEntity(entity);
    }

    /**
     * Scan once per tick. List order wins over distance; within the same
     * priority, choose the nearest valid entity with a deterministic tie-break.
     */
   
private LivingEntity selectPriorityTarget(List<String> filters, double limitSquared) {
    LivingEntity nearest = null;
    int bestPriority = Integer.MAX_VALUE;
    double bestDistance = Double.POSITIVE_INFINITY;
    float bestHealth = Float.NEGATIVE_INFINITY;

    for (var entity : mc.level.entitiesForRendering()) {
        if (!(entity instanceof LivingEntity living)) continue;
        if (living == mc.player || !living.isAlive() || !entities.get().contains(living.getType())) continue;

        int priority = namePriority(living, filters);
        if (priority == Integer.MAX_VALUE || priority > bestPriority) continue;

        double distance = mc.player.distanceToSqr(living);
        if (!Double.isFinite(distance) || distance > limitSquared) continue;
        if (!validTarget(living, limitSquared)) continue;

        float health = living.getHealth();

        boolean better;

        if (priority < bestPriority) {
            better = true;
        } else if (highestHpPriority.get() && health > bestHealth) {
            better = true;
        } else if ((!highestHpPriority.get() || health == bestHealth)
            && (distance < bestDistance - 1e-7
            || (Math.abs(distance - bestDistance) <= 1e-7
            && (nearest == null || living.getId() < nearest.getId())))) {
            better = true;
        } else {
            better = false;
        }

        if (!better) continue;

        nearest = living;
        bestPriority = priority;
        bestDistance = distance;
        bestHealth = health;
    }

    return nearest;
}


    private void learnVisibleVariants() {
        if (!addKilledName.get() || mc.level == null) return;
        List<String> discovered = new ArrayList<>();
        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living == mc.player) continue;
            if (!entities.get().contains(living.getType())) continue;
            collectPassengerNames(living, discovered, new java.util.HashSet<>(), 0);
        }
        if (discovered.isEmpty()) return;

        List<String> updated = new ArrayList<>(namePriorities.get());
        boolean changed = false;
        for (String name : discovered) {
            boolean exists = updated.stream().anyMatch(s -> s != null
                && normalizeVariantName(s).equalsIgnoreCase(name));
            if (!exists) {
                updated.add(0, name);
                changed = true;
                info("Discovered mob variant: %s", name);
            }
        }
        if (changed) namePriorities.set(updated);
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (!isActive() || !autoShift.get() || autoShiftMode.get() != AutoShiftMode.Packet) return;
        if (!(event.packet instanceof ServerboundPlayerInputPacket packet)) return;

        Input input = packet.input();
        lastPlayerInput = input;
        event.packet = new ServerboundPlayerInputPacket(new Input(
            input.forward(),
            input.backward(),
            input.left(),
            input.right(),
            input.jump(),
            true,
            input.sprint()
        ));
    }

    @EventHandler private void onTick(TickEvent.Pre event) {
        updatePacketShift();
        if (mc.player == null || mc.level == null) {
            routePriorityActive = false;
            resetTarget();
            return;
        }

        // Normal mode uses Minecraft's actual local sneak state and animation.
        // Preserve and restore the key state that was active before forcing it.
        updateNormalShift();

        learnVisibleVariants();
        List<String> filters = normalizedNamePriorities();
        double limitSquared = range.get() * range.get();
        if (!Double.isFinite(limitSquared)) { resetTarget(); return; }

        // At least every 30 real seconds invalidate the cached target reference.
        // Selection already scans every tick, including when NO target is found.
        // Keep motion smoothing for a reacquired identical entity to avoid aim jumps.
        LivingEntity previousTarget = lockedTarget;
        long now = System.nanoTime();
        if (nextSafetyRescan == 0L || now - nextSafetyRescan >= 0L) {
            lockedTarget = null;
            nextSafetyRescan = now + SAFETY_RESCAN_NANOS;
        }

        LivingEntity target = selectPriorityTarget(filters, limitSquared);
        if (target != previousTarget) {
            smoothedMotion = Vec3.ZERO;
            fireTimer = 0;
        }
        lockedTarget = target;
        routePriorityActive = target != null && aim.get();

        // Always update target selection even with auto-aim disabled.
        if (target == null || !aim.get()) return;

        Vec3 raw = target.getDeltaMovement();
        if (Double.isFinite(raw.x) && Double.isFinite(raw.y) && Double.isFinite(raw.z)
            && raw.lengthSqr() < 100) {
            smoothedMotion = smoothedMotion.scale(0.75).add(raw.scale(0.25));
        }

        Vec3 origin = mc.player.getEyePosition();
        double relativeY = target.getBbHeight() * aimHeight.get() + extraHeight.get();
        if (!Double.isFinite(relativeY)) return;

        Vec3 targetPos = target.position().add(0, relativeY, 0);
        Vec3 motion = lead.get() ? smoothedMotion : Vec3.ZERO;
        Vec3 direction = Ballistics.solve(origin, targetPos, motion,
            speed.get(), gravity.get(), drag.get());
        if (direction == null) return;

        double horizontal = Math.hypot(direction.x, direction.z);
        if (horizontal < 1e-8) return;

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
        float desiredPitch = (float) -Math.toDegrees(Math.atan2(direction.y, horizontal));
        if (!Float.isFinite(desiredYaw) || !Float.isFinite(desiredPitch)) return;

        float step = (float) Math.min(rotationSpeed.get(), 180.0);
        if (!Float.isFinite(step) || step <= 0) return;
        float yawDelta = (float) Math.IEEEremainder(desiredYaw - mc.player.getYRot(), 360.0);
        float pitchDelta = desiredPitch - mc.player.getXRot();

        mc.player.setYRot(mc.player.getYRot() + clamp(yawDelta, step));
        mc.player.setXRot(Math.max(-90, Math.min(90,
            mc.player.getXRot() + clamp(pitchDelta, step))));

        // Optionally run while screens are open, as requested for inventory use.
        // Meteor's Utils.leftClick invokes the in-game attack action directly.
        if (!autoFire.get() || (mc.screen != null && !fireInGuis.get())) return;
        if (oneClickPerTarget.get() && oneClickTargets.contains(target.getUUID())) return;
        fireTimer++;
        if (fireTimer < fireInterval.get()) return;

        double yawError = Math.abs(Math.IEEEremainder(desiredYaw - mc.player.getYRot(), 360.0));
        double pitchError = Math.abs(desiredPitch - mc.player.getXRot());
        if (yawError <= fireTolerance.get() && pitchError <= fireTolerance.get()) {
            Utils.leftClick();
            if (oneClickPerTarget.get()) oneClickTargets.add(target.getUUID());
            lastAutoFireNanos = System.nanoTime();
            fireTimer = 0;
        }
    }

    private static float clamp(float delta, float cap) {
        return Math.max(-cap, Math.min(cap, delta));
    }

    @Override public String getInfoString() {
        if (lockedTarget == null) return null;
        List<String> names = new ArrayList<>();
        collectPassengerNames(lockedTarget, names, new java.util.HashSet<>(), 0);
        return names.isEmpty() ? lockedTarget.getDisplayName().getString() : names.get(0);
    }
}
