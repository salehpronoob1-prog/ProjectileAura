package dev.projectileaura;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

final class OffhandAutoFishing {
    private static final int SEARCH_RADIUS = 16;
    private static final int SEARCH_HEIGHT = 4;
    private static final double MAX_RANGE_SQUARED = 32.0 * 32.0;

    private int recastCooldown;
    private int hookAge;
    private boolean hadHook;

    void reset() {
        recastCooldown = 0;
        hookAge = 0;
        hadHook = false;
    }

    void tick(Minecraft mc, boolean enabled, int recastDelay, double biteThreshold) {
        if (!enabled || mc.player == null || mc.level == null
            || mc.gameMode == null || mc.getConnection() == null
            || !mc.player.getOffhandItem().is(Items.FISHING_ROD)) {
            reset();
            return;
        }

        if (recastCooldown > 0) recastCooldown--;

        var hook = mc.player.fishing;

        if (hook == null) {
            hookAge = 0;

            if (hadHook) {
                hadHook = false;
                recastCooldown = Math.max(recastCooldown, recastDelay);
            }

            if (recastCooldown == 0 && mc.screen == null) {
                castAtWater(mc);
                recastCooldown = 10;
            }

            return;
        }

        hadHook = true;
        hookAge++;

        if (hookAge >= 20 && recastCooldown == 0
            && hook.isInWater()
            && hook.getDeltaMovement().y < -biteThreshold
            && mc.screen == null) {

            // Reel in without changing rotation.
            useOffhandRod(mc);

            hookAge = 0;
            recastCooldown = Math.max(2, recastDelay);
        }
    }

    private static void castAtWater(Minecraft mc) {
        var player = mc.player;
        var level = mc.level;

        Vec3 eye = player.getEyePosition();
        BlockPos origin = player.blockPosition();

        BlockPos bestWater = null;
        double bestDistance = Double.MAX_VALUE;

        for (int x = -SEARCH_RADIUS; x <= SEARCH_RADIUS; x++) {
            for (int z = -SEARCH_RADIUS; z <= SEARCH_RADIUS; z++) {
                for (int y = -SEARCH_HEIGHT; y <= SEARCH_HEIGHT; y++) {
                    BlockPos pos = origin.offset(x, y, z);

                    if (!level.getFluidState(pos).is(FluidTags.WATER)) {
                        continue;
                    }

                    Vec3 target = new Vec3(
                        pos.getX() + 0.5,
                        pos.getY() + 0.5,
                        pos.getZ() + 0.5
                    );

                    double distance = eye.distanceToSqr(target);

                    if (distance > MAX_RANGE_SQUARED
                        || distance >= bestDistance) {
                        continue;
                    }

                    // Ignore water that is blocked by solid terrain.
                    HitResult hit = level.clip(new ClipContext(
                        eye,
                        target,
                        ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE,
                        player
                    ));

                    if (hit.getType() != HitResult.Type.MISS) {
                        continue;
                    }

                    bestDistance = distance;
                    bestWater = pos;
                }
            }
        }

        // Don't throw the rod if no reachable water was found.
        if (bestWater == null) return;

        Vec3 target = new Vec3(
            bestWater.getX() + 0.5,
            bestWater.getY() + 0.5,
            bestWater.getZ() + 0.5
        );

        Vec3 direction = target.subtract(eye);

        float originalYaw = player.getYRot();
        float originalPitch = player.getXRot();

        float yaw = (float) (Math.toDegrees(
            Math.atan2(direction.z, direction.x)
        ) - 90.0);

        float pitch = (float) -Math.toDegrees(
            Math.atan2(
                direction.y,
                Math.sqrt(direction.x * direction.x
                    + direction.z * direction.z)
            )
        );

        try {
            // Temporarily aim at the selected water block.
            player.setYRot(yaw);
            player.setXRot(pitch);

            // Send rotation to the server before casting.
            mc.getConnection().send(
                new ServerboundMovePlayerPacket.Rot(
                    yaw, pitch, player.onGround(), player.horizontalCollision
                )
            );

            useOffhandRod(mc);

        } finally {
            // Restore the original rotation immediately.
            player.setYRot(originalYaw);
            player.setXRot(originalPitch);

            mc.getConnection().send(
                new ServerboundMovePlayerPacket.Rot(
                    originalYaw,
                    originalPitch,
                    player.onGround(),
                    player.horizontalCollision
                )
            );
        }
    }

    private static void useOffhandRod(Minecraft mc) {
        mc.gameMode.useItem(mc.player, InteractionHand.OFF_HAND);
    }
}
