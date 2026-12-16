package dev.projectileaura;

import net.minecraft.core.BlockPos;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** Optional reflective bridge; the addon remains usable without Baritone installed. */
final class BaritonePathfinder {
    private static Object pathingBehavior;

    private BaritonePathfinder() {
    }

    static boolean start(BlockPos destination) {
        try {
            Class<?> api = Class.forName("baritone.api.BaritoneAPI");
            Object provider = api.getMethod("getProvider").invoke(null);
            Object baritone = provider.getClass().getMethod("getPrimaryBaritone").invoke(provider);

            Class<?> goalClass = Class.forName("baritone.api.pathing.goals.GoalNear");
            Constructor<?> constructor = goalClass.getConstructor(BlockPos.class, int.class);
            Object goal = constructor.newInstance(destination, 2);

            Object process = baritone.getClass().getMethod("getCustomGoalProcess").invoke(baritone);
            Method setGoalAndPath = findMethod(process.getClass(), "setGoalAndPath");
            setGoalAndPath.invoke(process, goal);

            pathingBehavior = baritone.getClass().getMethod("getPathingBehavior").invoke(baritone);
            return true;
        } catch (ReflectiveOperationException | LinkageError exception) {
            pathingBehavior = null;
            return false;
        }
    }

    static boolean isActive() {
        if (pathingBehavior == null) return false;
        try {
            if (Boolean.TRUE.equals(pathingBehavior.getClass().getMethod("isPathing").invoke(pathingBehavior))) return true;
            if (Boolean.TRUE.equals(pathingBehavior.getClass().getMethod("hasPath").invoke(pathingBehavior))) return true;
            Object progress = pathingBehavior.getClass().getMethod("getInProgress").invoke(pathingBehavior);
            return progress instanceof java.util.Optional<?> optional && optional.isPresent();
        } catch (ReflectiveOperationException | LinkageError exception) {
            return false;
        }
    }

    static void cancel() {
        if (pathingBehavior == null) return;
        try {
            pathingBehavior.getClass().getMethod("cancelEverything").invoke(pathingBehavior);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Baritone can disappear during a disconnect.
        } finally {
            pathingBehavior = null;
        }
    }

    private static Method findMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 1) return method;
        }
        throw new NoSuchMethodException(name);
    }
}
