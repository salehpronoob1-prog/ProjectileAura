package dev.projectileaura;

import net.minecraft.core.BlockPos;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Optional reflective bridge to Baritone's real ground path executor.
 * No Baritone classes are linked at addon load time.
 */
final class BaritoneFollowController {
    private static Object pathingBehavior;
    private static Object customGoalProcess;
    private static Object allowSprintSetting;
    private static Field allowSprintValueField;
    private static Boolean previousAllowSprint;
    private static BlockPos activeGoal;
    private static boolean controlling;

    private BaritoneFollowController() {
    }

    static boolean follow(BlockPos destination, boolean sprint) {
        if (destination == null) return false;

        try {
            ensureInitialized();
            setSprint(sprint);

            boolean goalChanged = activeGoal == null
                || activeGoal.distSqr(destination) > 4.0;
            if (goalChanged || !isPathActive()) {
                Class<?> goalInterface = Class.forName("baritone.api.pathing.goals.Goal");
                Class<?> goalNearClass = Class.forName("baritone.api.pathing.goals.GoalNear");
                Constructor<?> constructor = goalNearClass.getConstructor(BlockPos.class, int.class);
                Object goal = constructor.newInstance(destination, 2);

                Class<?> processInterface = Class.forName("baritone.api.process.ICustomGoalProcess");
                Method setGoalAndPath = processInterface.getMethod("setGoalAndPath", goalInterface);
                setGoalAndPath.invoke(customGoalProcess, goal);
                activeGoal = destination;
            }

            controlling = true;
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            return false;
        }
    }

    static boolean isControlling() {
        return controlling;
    }

    static boolean isPathActive() {
        if (!controlling || pathingBehavior == null) return false;

        try {
            Class<?> behaviorInterface = Class.forName("baritone.api.behavior.IPathingBehavior");
            if (Boolean.TRUE.equals(behaviorInterface.getMethod("hasPath").invoke(pathingBehavior))) {
                return true;
            }
            Object inProgress = behaviorInterface.getMethod("getInProgress").invoke(pathingBehavior);
            return inProgress instanceof Optional<?> optional && optional.isPresent();
        } catch (ReflectiveOperationException | LinkageError exception) {
            return false;
        }
    }

    static void cancel() {
        try {
            if (controlling && pathingBehavior != null) {
                Class<?> behaviorInterface = Class.forName("baritone.api.behavior.IPathingBehavior");
                behaviorInterface.getMethod("cancelEverything").invoke(pathingBehavior);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Baritone may be unloading during disconnect.
        } finally {
            restoreSprint();
            pathingBehavior = null;
            customGoalProcess = null;
            activeGoal = null;
            controlling = false;
        }
    }

    private static void ensureInitialized() throws ReflectiveOperationException {
        if (pathingBehavior != null && customGoalProcess != null) return;

        Class<?> apiClass = Class.forName("baritone.api.BaritoneAPI");
        Object provider = apiClass.getMethod("getProvider").invoke(null);

        Class<?> providerInterface = Class.forName("baritone.api.IBaritoneProvider");
        Object baritone = providerInterface.getMethod("getPrimaryBaritone").invoke(provider);

        Class<?> baritoneInterface = Class.forName("baritone.api.IBaritone");
        customGoalProcess = baritoneInterface.getMethod("getCustomGoalProcess").invoke(baritone);
        pathingBehavior = baritoneInterface.getMethod("getPathingBehavior").invoke(baritone);

        // Sprint is an optional Baritone setting: pathing must still work if
        // another Baritone build exposes a different settings implementation.
        try {
            Object settings = apiClass.getMethod("getSettings").invoke(null);
            allowSprintSetting = settings.getClass().getField("allowSprint").get(settings);
            allowSprintValueField = allowSprintSetting.getClass().getField("value");
        } catch (ReflectiveOperationException | LinkageError ignored) {
            allowSprintSetting = null;
            allowSprintValueField = null;
        }
    }

    private static void setSprint(boolean enabled) {
        if (allowSprintSetting == null || allowSprintValueField == null) return;

        try {
            Object current = allowSprintValueField.get(allowSprintSetting);
            if (previousAllowSprint == null && current instanceof Boolean value) {
                previousAllowSprint = value;
            }
            allowSprintValueField.set(allowSprintSetting, enabled);
        } catch (IllegalAccessException ignored) {
            // Pathfinding still works with Baritone's current sprint preference.
        }
    }

    private static void restoreSprint() {
        if (allowSprintSetting == null || allowSprintValueField == null || previousAllowSprint == null) {
            previousAllowSprint = null;
            return;
        }

        try {
            allowSprintValueField.set(allowSprintSetting, previousAllowSprint);
        } catch (IllegalAccessException ignored) {
            // Do not prevent module shutdown if Baritone is unloading.
        } finally {
            previousAllowSprint = null;
        }
    }
}
