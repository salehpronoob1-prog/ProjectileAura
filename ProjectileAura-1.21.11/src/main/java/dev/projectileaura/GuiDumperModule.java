package dev.projectileaura;

import meteordevelopment.meteorclient.events.entity.EntityRemovedEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.util.ProblemReporter;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.phys.EntityHitResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;

/**
 * Read-only GUI inventory dumper for browsing server catalogs.
 *
 * A capture session lasts from enabling this module until disabling it, even
 * across new GUI screen instances and inventory page transitions.
 * Every unique, stable page is appended to the accumulated text, saved on
 * disk, and copied to the clipboard. No commands or clicks are sent.
 */
public class GuiDumperModule extends Module {
    private final SettingGroup general = settings.getDefaultGroup();

    private final Setting<Boolean> includePlayerInventory = general.add(new BoolSetting.Builder()
        .name("include-player-inventory")
        .description("Include your own inventory slots at the bottom of container screens.")
        .defaultValue(false).build());

    private final Setting<Boolean> showComponents = general.add(new BoolSetting.Builder()
        .name("show-raw-components")
        .description("Also dump raw item components (may produce a very long dump).")
        .defaultValue(false).build());

    private final Setting<Boolean> autoCopy = general.add(new BoolSetting.Builder()
        .name("auto-copy-all-pages")
        .description("Copy the entire accumulated GUI dump to the clipboard after every new page.")
        .defaultValue(true).build());

    private final Setting<Boolean> saveToFile = general.add(new BoolSetting.Builder()
        .name("save-to-text-file")
        .description("Keep a full text backup in the Minecraft gui-dumps folder.")
        .defaultValue(true).build());

    private final Setting<Boolean> dumpKilledMobData = general.add(new BoolSetting.Builder()
        .name("dump-killed-mob-data")
        .description("Collect all client-accessible entity clues on death and automatically copy the full report to the clipboard.")
        .defaultValue(false).build());

    private final Setting<Boolean> dumpTargetScoreboard = general.add(new BoolSetting.Builder()
        .name("dump-target-scoreboard-data")
        .description("Collect a full report for the entity under your crosshair when it changes and copy it to your clipboard.")
        .defaultValue(false).build());

    private final Set<String> dumpedPages = new HashSet<>();
    private final StringBuilder allPages = new StringBuilder();
    private AbstractContainerScreen<?> currentScreen;
    private String candidateSnapshot;
    private int stableObservations;
    private int tickCounter;
    private int pageNumber;
    private Path outputFile;
    private String lastTargetDumped;

    public GuiDumperModule() {
        super(ProjectileAuraAddon.UTILITIES, "gui-dumper",
            "Read all item lore in an open GUI, automatically copying and saving every scanned page.");
    }

    @Override
    public void onActivate() {
        resetSession();
    }

    @Override
    public void onDeactivate() {
        // Text already copied to the clipboard and saved on disk remains intact.
        resetSession();
    }

    @EventHandler
    private void onTargetTick(TickEvent.Post event) {
        if (!isActive() || !dumpTargetScoreboard.get() || mc.player == null || mc.level == null) {
            lastTargetDumped = null;
            return;
        }
        if (!(mc.hitResult instanceof EntityHitResult hit)) {
            lastTargetDumped = null;
            return;
        }
        Entity target = hit.getEntity();
        String targetId = target.getUUID().toString();
        if (targetId.equals(lastTargetDumped)) return;
        lastTargetDumped = targetId;
        publishEntityReport(target, "LIVE TARGET");
    }

    @EventHandler
    private void onEntityRemoved(EntityRemovedEvent event) {
        if (!isActive() || !dumpKilledMobData.get()) return;
        if (!(event.entity instanceof LivingEntity living) || living instanceof Player) return;
        if (!living.isDeadOrDying()) return;
        publishEntityReport(living, "KILLED MOB");
    }

    private void publishEntityReport(Entity entity, String heading) {
        StringBuilder report = new StringBuilder(8192);
        line(report, "========== " + heading + " REPORT ==========");
        line(report, "Entity type: " + BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
        line(report, "Java class: " + entity.getClass().getName());
        line(report, "Entity ID: " + entity.getId());
        line(report, "UUID: " + entity.getUUID());
        line(report, "Custom name: " + (entity.getCustomName() == null ? "<null>" : entity.getCustomName().getString()));
        line(report, "Custom name component: " + entity.getCustomName());
        line(report, "Display name: " + entity.getDisplayName().getString());
        line(report, "Display component: " + entity.getDisplayName());
        line(report, "Entity name: " + entity.getName().getString());
        line(report, "Scoreboard name: " + entity.getScoreboardName());
        line(report, "Tags: " + entity.getTags());
        var team = entity.getTeam();
        if (team == null) line(report, "Scoreboard team: <none>");
        else {
            line(report, "Scoreboard team: " + team.getName());
            line(report, "Team prefix: " + team.getPlayerPrefix());
            line(report, "Team suffix: " + team.getPlayerSuffix());
            line(report, "Team color: " + team.getColor());
        }
        line(report, "Position: " + entity.position());
        line(report, "Block position: " + entity.blockPosition());
        line(report, "Velocity: " + entity.getDeltaMovement());
        line(report, "Rotation: yaw=" + entity.getYRot() + ", pitch=" + entity.getXRot());
        line(report, "Bounding box: " + entity.getBoundingBox());
        line(report, "Pose: " + entity.getPose());
        line(report, "On ground: " + entity.onGround());
        line(report, "Alive: " + entity.isAlive());
        line(report, "Invisible: " + entity.isInvisible());
        line(report, "Glowing: " + entity.isCurrentlyGlowing());
        line(report, "Silent: " + entity.isSilent());
        line(report, "No gravity: " + entity.isNoGravity());
        line(report, "Invulnerable: " + entity.isInvulnerable());
        line(report, "Vehicle: " + (entity.getVehicle() == null ? "<none>" : entity.getVehicle().getUUID()));
        line(report, "Passengers: " + entity.getPassengers().stream().map(p -> p.getType() + "/" + p.getUUID()).toList());
        if (entity instanceof LivingEntity living) {
            line(report, "Health: " + living.getHealth() + " / " + living.getMaxHealth());
            line(report, "Absorption: " + living.getAbsorptionAmount());
            line(report, "Armor value: " + living.getArmorValue());
            line(report, "Active effects: " + living.getActiveEffects());
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                ItemStack stack = living.getItemBySlot(slot);
                line(report, "Equipment " + slot + ": " + (stack.isEmpty() ? "<empty>" : stack.getHoverName().getString() + " x" + stack.getCount() + " | item=" + BuiltInRegistries.ITEM.getKey(stack.getItem()) + " | components=" + stack.getComponents()));
            }
            try {
                var values = living.getEntityData().getNonDefaultValues();
                line(report, "Synced entity data count: " + (values == null ? 0 : values.size()));
                if (values != null) for (var value : values) line(report, "Synced data: id=" + value.id() + " | serializer=" + value.serializer() + " | value=" + value.value());
            } catch (Exception exception) { line(report, "Synced entity data error: " + exception); }
        }
        try {
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, mc.level.registryAccess());
            entity.saveWithoutId(output);
            CompoundTag data = output.buildResult();
            line(report, "===== FULL SAVED ENTITY NBT (" + data.toString().length() + " chars) =====");
            line(report, data.toString());
        } catch (Exception exception) { line(report, "Saved entity NBT error: " + exception); }
        line(report, "========== END " + heading + " REPORT ==========");
        String result = report.toString();
        try {
            mc.keyboardHandler.setClipboard(result);
            info("%s report copied to clipboard (%d characters). Paste with Ctrl+V.", heading, result.length());
        } catch (Exception exception) { error("Could not copy %s report: %s", heading.toLowerCase(), exception.getMessage()); }
        int chunkSize = 180;
        for (int i = 0; i < result.length(); i += chunkSize) info("%s", result.substring(i, Math.min(result.length(), i + chunkSize)));
    }

    private static void line(StringBuilder output, String value) {
        output.append(value).append('\n');
    }
    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null
            || !(mc.screen instanceof AbstractContainerScreen<?> screen)
            || mc.player.containerMenu != screen.getMenu()) {
            clearCurrentScreen();
            return;
        }

        // Page navigation sometimes replaces the screen with another instance.
        // Keep all previous pages, only reset the stability check.
        if (screen != currentScreen) {
            clearCurrentScreen();
            currentScreen = screen;
        }

        // Three matching samples spaced five ticks apart to avoid incomplete updates.
        if (++tickCounter % 5 != 0) return;

        String snapshot = buildSnapshot(screen);
        if (!snapshot.equals(candidateSnapshot)) {
            candidateSnapshot = snapshot;
            stableObservations = 1;
            return;
        }

        if (++stableObservations < 3 || !dumpedPages.add(snapshot)) return;
        dumpScreen(screen);
    }

    private String buildSnapshot(AbstractContainerScreen<?> screen) {
        StringBuilder signature = new StringBuilder();
        signature.append(screen.getTitle().getString()).append('|');
        AbstractContainerMenu menu = screen.getMenu();
        signature.append(menu.slots.size()).append('|');

        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            if (skipSlot(slot)) continue;
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;
            signature.append(i).append(':')
                .append(BuiltInRegistries.ITEM.getKey(stack.getItem())).append(':')
                .append(stack.getCount()).append(':')
                .append(stack.getHoverName().getString()).append(':')
                .append(stack.getComponents()).append(';');
        }
        return signature.toString();
    }

    private boolean skipSlot(Slot slot) {
        return !includePlayerInventory.get()
            && slot.container == mc.player.getInventory();
    }

    private void dumpScreen(AbstractContainerScreen<?> screen) {
        pageNumber++;
        AbstractContainerMenu menu = screen.getMenu();
        String title = screen.getTitle().getString();

        String header = "===== GUI DUMP PAGE " + pageNumber + " | " + title + " =====";
        StringBuilder page = new StringBuilder(header).append('\n');
        info("%s", header);

        int count = 0;
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            if (skipSlot(slot)) continue;

            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;
            count++;

            StringBuilder entry = new StringBuilder();
            entry.append("Slot ").append(i)
                .append(" | ").append(stack.getHoverName().getString())
                .append(" | ").append(BuiltInRegistries.ITEM.getKey(stack.getItem()))
                .append(" x").append(stack.getCount());

            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore != null && !lore.lines().isEmpty()) {
                entry.append(" | Lore: ");
                boolean first = true;
                for (Component line : lore.lines()) {
                    if (!first) entry.append(" / ");
                    entry.append(line.getString().replace('\n', ' ').replace('\r', ' '));
                    first = false;
                }
            }

            String itemText = entry.toString();
            page.append(itemText).append('\n');
            info("%s", itemText);

            if (showComponents.get()) {
                String componentText = "  Components [" + i + "]: " + stack.getComponents();
                page.append(componentText).append('\n');
                info("%s", componentText);
            }
        }

        String footer = "===== END PAGE " + pageNumber + " (" + count + " items) =====";
        page.append(footer).append("\n\n");
        allPages.append(page);
        info("%s", footer);

        // Persist before copying so a system clipboard failure cannot lose data.
        if (saveToFile.get()) saveAccumulatedText();
        if (autoCopy.get()) {
            try {
                mc.keyboardHandler.setClipboard(allPages.toString());
                info("Copied all %d page(s) (%d characters) to clipboard. Paste with Ctrl+V.", pageNumber, allPages.length());
            } catch (Exception exception) {
                error("Couldn't copy GUI dump: %s", exception.getMessage());
            }
        }
    }

    private void saveAccumulatedText() {
        try {
            if (outputFile == null) {
                Path directory = mc.gameDirectory.toPath().resolve("gui-dumps");
                Files.createDirectories(directory);
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
                outputFile = directory.resolve("gui-dump-" + stamp + "-" + System.currentTimeMillis() + ".txt");
            }
            Files.writeString(outputFile, allPages.toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException exception) {
            error("Couldn't save GUI dump: %s", exception.getMessage());
        }
    }

    private void clearCurrentScreen() {
        currentScreen = null;
        candidateSnapshot = null;
        stableObservations = 0;
        tickCounter = 0;
    }

    private void resetSession() {
        dumpedPages.clear();
        allPages.setLength(0);
        clearCurrentScreen();
        pageNumber = 0;
        outputFile = null;
        lastTargetDumped = null;
    }

    @Override
    public String getInfoString() {
        return pageNumber > 0 ? pageNumber + " pages" : "Waiting for GUI";
    }
}
