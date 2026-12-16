package dev.projectileaura;

import net.minecraft.core.BlockPos;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Optional reflective Baritone bridge. Baritone is used only to calculate a
 * route; Entity Follow's flight controller follows the returned waypoints.
 */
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

    /**
     * Returns the remaining calculated Baritone path, or an empty list while
     * Baritone is still calculating / has no usable path.
     */
    static List<BlockPos> getPathPositions() {
        if (pathingBehavior == null) return List.of();

        try {
            Object optionalObject = pathingBehavior.getClass().getMethod("getPath").invoke(pathingBehavior);
            if (!(optionalObject instanceof Optional<?> optional) || optional.isEmpty()) return List.of();

            Object path = optional.get();
            Object positionsObject = path.getClass().getMethod("positions").invoke(path);
            if (!(positionsObject instanceof List<?> positions) || positions.size() < 2) return List.of();

            int currentIndex = 0;
            Object executor = pathingBehavior.getClass().getMethod("getCurrent").invoke(pathingBehavior);
            if (executor != null) {
                Object index = executor.getClass().getMethod("getPosition").invoke(executor);
                if (index instanceof Number number) currentIndex = Math.max(0, number.intValue());
            }

            List<BlockPos> result = new ArrayList<>();
            for (int i = Math.min(currentIndex + 1, positions.size() - 1); i < positions.size(); i++) {
                Object position = positions.get(i);
                int x = ((Number) position.getClass().getMethod("getX").invoke(position)).intValue();
                int y = ((Number) position.getClass().getMethod("getY").invoke(position)).intValue();
                int z = ((Number) position.getClass().getMethod("getZ").invoke(position)).intValue();
                result.add(new BlockPos(x, y, z));
            }
            return result;
        } catch (ReflectiveOperationException | LinkageError exception) {
            return List.of();
        }
    }

    static boolean isActive() {
        if (pathingBehavior == null) return false;
        try {
            if (Boolean.TRUE.equals(pathingBehavior.getClass().getMethod("isPathing").invoke(pathingBehavior))) return true;
            if (Boolean.TRUE.equals(pathingBehavior.getClass().getMethod("hasPath").invoke(pathingBehavior))) return true;
            Object progress = pathingBehavior.getClass().getMethod("getInProgress").invoke(pathingBehavior);
            return progress instanceof Optional<?> optional && optional.isPresent();
        } catch (ReflectiveOperationException | LinkageError exception) {
            return false;
        }
    }

    static void cancel() {
        if (pathingBehavior == null) return;
        try {
            pathingBehavior.getClass().getMethod("cancelEverything").invoke(pathingBehavior);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Baritone may disappear during a disconnect.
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
