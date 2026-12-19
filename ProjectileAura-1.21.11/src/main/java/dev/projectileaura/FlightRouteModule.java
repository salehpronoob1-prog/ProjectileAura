package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Records a 3D flight path and follows it in either direction without using
 * yaw, pitch, or keyboard-relative movement.
 */
public final class FlightRouteModule extends Module {
    private final SettingGroup route = settings.getDefaultGroup();

    private final Setting<Boolean> recording = route.add(new BoolSetting.Builder()
        .name("record")
        .description("Record your current 3D position as you fly. Disable to finish recording.")
        .defaultValue(false).build());

    private final Setting<Boolean> playback = route.add(new BoolSetting.Builder()
        .name("play")
        .description("Fly the saved route back and forth. Disable to stop.")
        .defaultValue(false).build());

    private final Setting<Boolean> clearRoute = route.add(new BoolSetting.Builder()
        .name("clear-route")
        .description("Clear all recorded points. Automatically resets after use.")
        .defaultValue(false).build());

    private final Setting<Boolean> loop = route.add(new BoolSetting.Builder()
        .name("loop")
        .description("Reverse at each endpoint and repeat indefinitely.")
        .defaultValue(true).build());

    private final Setting<Boolean> pauseDuringProjectileAura = route.add(new BoolSetting.Builder()
        .name("pause-during-projectile-aura")
        .description("Pause route movement while ProjectileAura has a valid target. Disable to keep following the route during combat.")
        .defaultValue(true).build());

    private final Setting<Double> speed = route.add(new DoubleSetting.Builder()
        .name("speed")
        .description("Flight speed in blocks per tick. Movement is independent of yaw.")
        .defaultValue(0.35).min(0.01).sliderRange(0.05, 1.5).decimalPlaces(3).build());

    private final Setting<Double> pointSpacing = route.add(new DoubleSetting.Builder()
        .name("record-spacing")
        .description("Minimum distance between recorded route points.")
        .defaultValue(0.75).min(0.1).sliderRange(0.1, 3.0).decimalPlaces(2).build());

    private final Setting<Double> waypointRadius = route.add(new DoubleSetting.Builder()
        .name("waypoint-radius")
        .description("Distance at which the next recorded point becomes active.")
        .defaultValue(0.45).min(0.05).sliderRange(0.1, 2.0).decimalPlaces(2).build());

    // Stored in Meteor's module configuration so the route survives restarts.
    private final Setting<List<String>> routeData = route.add(new StringListSetting.Builder()
        .name("recorded-points")
        .description("Internal saved XYZ route data.")
        .defaultValue(new ArrayList<>()).visible(() -> false).build());

    private final List<Vec3> points = new ArrayList<>();
    private boolean wasRecording;
    private boolean wasPlaying;
    private boolean wasCleared;
    private int waypoint;
    private int direction = 1;
    private Vec3 smoothedVelocity = Vec3.ZERO;

    private static volatile boolean controlling;
    private static volatile Vec3 desiredVelocity = Vec3.ZERO;

    public FlightRouteModule() {
        super(ProjectileAuraAddon.UTILITIES, "flight-route",
            "Records and automatically flies a 3D route, reversing at each endpoint.");
    }

    public static boolean isControlling() {
        return controlling;
    }

    public static Vec3 getDesiredVelocity() {
        return desiredVelocity;
    }

    @Override
    public void onActivate() {
        loadPoints();
        wasRecording = false;
        wasPlaying = false;
        controlling = false;
        desiredVelocity = Vec3.ZERO;
        smoothedVelocity = Vec3.ZERO;
    }

    @Override
    public void onDeactivate() {
        controlling = false;
        desiredVelocity = Vec3.ZERO;
        smoothedVelocity = Vec3.ZERO;
        if (mc.player != null) mc.player.setDeltaMovement(Vec3.ZERO);
    }

    private void loadPoints() {
        points.clear();
        for (String encoded : routeData.get()) {
            if (encoded == null) continue;
            String[] parts = encoded.split(",");
            if (parts.length != 3) continue;
            try {
                double x = Double.parseDouble(parts[0]);
                double y = Double.parseDouble(parts[1]);
                double z = Double.parseDouble(parts[2]);
                if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
                    points.add(new Vec3(x, y, z));
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed entries rather than breaking module activation.
            }
        }
    }

    private void savePoints() {
        List<String> encoded = new ArrayList<>(points.size());
        for (Vec3 point : points) {
            encoded.add(String.format(Locale.ROOT, "%.4f,%.4f,%.4f", point.x, point.y, point.z));
        }
        routeData.set(encoded);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) {
            controlling = false;
            desiredVelocity = Vec3.ZERO;
            return;
        }

        if (clearRoute.get() && !wasCleared) {
            points.clear();
            savePoints();
            recording.set(false);
            playback.set(false);
            waypoint = 0;
            smoothedVelocity = Vec3.ZERO;
            info("Route cleared.");
        }
        wasCleared = clearRoute.get();
        if (clearRoute.get()) clearRoute.set(false);

        if (recording.get()) {
            if (playback.get()) playback.set(false);
            Vec3 current = mc.player.position();
            if (!wasRecording || points.isEmpty()
                || current.distanceToSqr(points.get(points.size() - 1)) >= pointSpacing.get() * pointSpacing.get()) {
                points.add(current);
                savePoints();
            }
        } else if (wasRecording) {
            savePoints();
            info("Recording finished: %d points.", points.size());
        }
        wasRecording = recording.get();

        if (!playback.get()) {
            wasPlaying = false;
            controlling = false;
            desiredVelocity = Vec3.ZERO;
            smoothedVelocity = Vec3.ZERO;
            return;
        }

        if (recording.get()) {
            playback.set(false);
            return;
        }

        if (points.size() < 2) {
            playback.set(false);
            warning("Record at least two points before playing a route.");
            return;
        }

        if (!wasPlaying) initializePlayback(mc.player.position());
        wasPlaying = true;
        controlling = true;

        // ProjectileAura owns movement while it has a valid target to aim at.
        // Keep the current waypoint unchanged so playback resumes where it paused.
        if (pauseDuringProjectileAura.get() && ProjectileAuraModule.hasRoutePriority()) {
            desiredVelocity = Vec3.ZERO;
            smoothedVelocity = Vec3.ZERO;
            mc.player.setDeltaMovement(Vec3.ZERO);
            return;
        }

        Vec3 current = mc.player.position();
        Vec3 destination = points.get(waypoint);
        Vec3 difference = destination.subtract(current);
        double distanceSquared = difference.lengthSqr();

        if (!Double.isFinite(distanceSquared)) {
            desiredVelocity = Vec3.ZERO;
            mc.player.setDeltaMovement(Vec3.ZERO);
            return;
        }

        double radius = waypointRadius.get();
        if (distanceSquared <= radius * radius) {
            if (!advanceWaypoint()) {
                playback.set(false);
                wasPlaying = false;
                controlling = false;
                desiredVelocity = Vec3.ZERO;
                smoothedVelocity = Vec3.ZERO;
                mc.player.setDeltaMovement(Vec3.ZERO);
                return;
            }
            destination = points.get(waypoint);
            difference = destination.subtract(current);
            distanceSquared = difference.lengthSqr();
        }

        if (distanceSquared < 1.0e-8) {
            desiredVelocity = Vec3.ZERO;
            mc.player.setDeltaMovement(Vec3.ZERO);
            return;
        }

        Vec3 wanted = difference.normalize().scale(speed.get());
        // Mild velocity smoothing avoids abrupt changes at corners without
        // making the route lag behind its waypoints.
        smoothedVelocity = smoothedVelocity.scale(0.35).add(wanted.scale(0.65));
        double maxSpeed = speed.get();
        if (smoothedVelocity.lengthSqr() > maxSpeed * maxSpeed) {
            smoothedVelocity = smoothedVelocity.normalize().scale(maxSpeed);
        }
        desiredVelocity = smoothedVelocity;
        mc.player.setDeltaMovement(desiredVelocity);
    }

    private void initializePlayback(Vec3 current) {
        double first = current.distanceToSqr(points.getFirst());
        double last = current.distanceToSqr(points.getLast());
        if (first <= last) {
            direction = 1;
            waypoint = 1;
        } else {
            direction = -1;
            waypoint = points.size() - 2;
        }
        smoothedVelocity = Vec3.ZERO;
    }

    private boolean advanceWaypoint() {
        int next = waypoint + direction;
        if (next < 0 || next >= points.size()) {
            if (!loop.get()) return false;
            direction = -direction;
            next = waypoint + direction;
        }
        waypoint = next;
        return true;
    }

    @Override
    public String getInfoString() {
        if (recording.get()) return "Recording " + points.size();
        if (playback.get()) return "Playing " + points.size();
        return points.size() + " points";
    }
}
