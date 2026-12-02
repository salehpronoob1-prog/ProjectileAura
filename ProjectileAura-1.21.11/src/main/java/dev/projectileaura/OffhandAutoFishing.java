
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
    private static final double MAX_RANGE_SQUARED = 32.0 * 32.0;

    private int recastCooldown;
    private int hookAge;
    private boolean hadHook;

    void reset() {
        recastCooldown = 0;
        hookAge = 0;
        hadHook = false;
    }

    void tick(
        Minecraft mc,
        boolean enabled,
        int recastDelay,
        double biteThreshold,
        int searchRadius,
        int searchHeight
    ) {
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
                castAtWater(mc, searchRadius, searchHeight);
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

            useOffhandRod(mc);

            hookAge = 0;
            recastCooldown = Math.max(2, recastDelay);
        }
    }

    private static void castAtWater(
        Minecraft mc,
        int searchRadius,
        int searchHeight
    ) {
        var player = mc.player;
        var level = mc.level;

        Vec3 eye = player.getEyePosition();
        BlockPos origin = player.blockPosition();

        BlockPos bestWater = null;
        double bestDistance = Double.MAX_VALUE;

        for (int x = -searchRadius; x <= searchRadius; x++) {
            for (int z = -searchRadius; z <= searchRadius; z++) {
                for (int y = -searchHeight; y <= searchHeight; y++) {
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
            player.setYRot(yaw);
            player.setXRot(pitch);

            mc.getConnection().send(
                new ServerboundMovePlayerPacket.Rot(
                    yaw, pitch, player.onGround(), player.horizontalCollision
                )
            );

            useOffhandRod(mc);

        } finally {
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
