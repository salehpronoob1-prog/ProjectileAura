package dev.projectileaura;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;

/**
 * Independent Meteor module for fishing with the offhand rod.
 * Keeps the main hand free and temporarily aims at nearby water
 * when casting, restoring the player's original rotation immediately.
 */
public class OffhandAutoFishModule extends Module {
    private final SettingGroup general = settings.getDefaultGroup();

    private final Setting<Integer> recastDelay = general.add(new IntSetting.Builder()
        .name("recast-delay-ticks")
        .description("Ticks to wait after reeling in before casting again.")
        .defaultValue(12)
        .min(2)
        .sliderRange(2, 40)
        .build());

    private final Setting<Double> biteThreshold = general.add(new DoubleSetting.Builder()
        .name("bite-threshold")
        .description("Downward bobber velocity indicating a bite; lower values are more sensitive.")
        .defaultValue(0.08)
        .min(0.02)
        .sliderRange(0.02, 0.25)
        .build());
    private final Setting<Integer> searchRadius = general.add(
    new IntSetting.Builder()
        .name("water-search-radius")
        .description("Horizontal radius in blocks used to search for water.")
        .defaultValue(16)
        .min(1)
        .sliderRange(1, 64)
        .build()
);

private final Setting<Integer> searchHeight = general.add(
    new IntSetting.Builder()
        .name("water-search-height")
        .description("Vertical distance in blocks above and below you.")
        .defaultValue(4)
        .min(1)
        .sliderRange(1, 32)
        .build()
);

    private final OffhandAutoFishing fishing = new OffhandAutoFishing();

    public OffhandAutoFishModule() {
        super(
            ProjectileAuraAddon.UTILITIES,
            "offhand-auto-fish",
            "Fish using an offhand rod while keeping your main hand free."
        );
    }

    @Override
    public void onActivate() {
        fishing.reset();
    }

    @Override
    public void onDeactivate() {
        fishing.reset();
    }

   @EventHandler
private void onTick(TickEvent.Post event) {
    fishing.tick(
        mc,
        true,
        recastDelay.get(),
        biteThreshold.get(),
        searchRadius.get(),
        searchHeight.get()
    );
}
}
