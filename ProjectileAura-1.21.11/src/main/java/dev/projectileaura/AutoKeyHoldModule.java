package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;

/**
 * Holds the vanilla jump key while enabled.
 *
 * The module stays enabled while the player disconnects. It releases the key
 * when no world is loaded (or a screen is open), then reapplies it after the
 * player joins a world again.
 */
public class AutoKeyHoldModule extends Module {
    public AutoKeyHoldModule() {
        super(ProjectileAuraAddon.UTILITIES, "auto-key-hold",
            "Continuously hold Space, including after reconnecting to a server.");
    }

    @Override
    public void onDeactivate() {
        releaseKey();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.options == null) return;

        // Avoid leaving a key logically pressed on disconnect or while a GUI is open.
        boolean shouldHold = mc.player != null && mc.level != null && mc.screen == null;
        mc.options.keyJump.setDown(shouldHold);
    }

    private void releaseKey() {
        if (mc.options != null) mc.options.keyJump.setDown(false);
    }
}
