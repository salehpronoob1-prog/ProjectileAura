package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

public class CloseGuiModule extends Module {
    private static final long TIMEOUT_NANOS = 20_000_000_000L;

    private AbstractContainerScreen<?> trackedScreen;
    private long openedAt;

    public CloseGuiModule() {
        super(ProjectileAuraAddon.UTILITIES, "close-gui",
            "Automatically close inventory and server menus after 20 seconds.");
    }

    @Override
    public void onActivate() {
        reset();
    }

    @Override
    public void onDeactivate() {
        reset();
    }

    private void reset() {
        trackedScreen = null;
        openedAt = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null
            || !(mc.screen instanceof AbstractContainerScreen<?> screen)) {
            reset();
            return;
        }

        long now = System.nanoTime();
        if (screen != trackedScreen) {
            trackedScreen = screen;
            openedAt = now;
            return;
        }

        if (now - openedAt >= TIMEOUT_NANOS) {
            reset();
            screen.onClose();
        }
    }
}
