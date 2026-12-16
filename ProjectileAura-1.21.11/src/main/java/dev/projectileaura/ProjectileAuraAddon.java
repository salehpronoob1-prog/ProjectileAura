package dev.projectileaura;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class ProjectileAuraAddon extends MeteorAddon {
    public static final Category CATEGORY = new Category("ProjectileAura");
    public static final Category UTILITIES = new Category("BattlePet Utilities");

    @Override public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
        Modules.registerCategory(UTILITIES);
    }

    @Override public void onInitialize() {
        Modules.get().add(new ProjectileAuraModule());
        Modules.get().add(new EntityFollowModule());
        Modules.get().add(new PacketSneakModule());
        Modules.get().add(new PetBattleModule());
        Modules.get().add(new AutoSlayerModule());
        Modules.get().add(new MiningAuraModule());

        Modules.get().add(new OffhandAutoFishModule());
        Modules.get().add(new SpawnReturnModule());
        Modules.get().add(new DisconnectModule());
        Modules.get().add(new AutoSackModule());
        Modules.get().add(new GuiDumperModule());
        Modules.get().add(new SafeFlightModule());
        Modules.get().add(new CloseGuiModule());
        Modules.get().add(new MacroCheckModule());
    }

    @Override public String getPackage() { return "dev.projectileaura"; }
}
