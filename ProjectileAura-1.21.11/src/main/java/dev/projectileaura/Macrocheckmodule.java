
package dev.projectileaura;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;

import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MacroCheckModule extends Module {

    private static final Pattern CODE_PATTERN =
        Pattern.compile("\\b(\\d{6})\\b");

    private boolean awaitingSubtitle = false;

    public MacroCheckModule() {
        super(
            ProjectileAuraAddon.UTILITIES,
            "macro-check-listener",
            "Detects server macro verification challenges from incoming packets."
        );
    }

    @Override
    public void onActivate() {
        awaitingSubtitle = false;
    }

    @Override
    public void onDeactivate() {
        awaitingSubtitle = false;
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {

        if (event.packet instanceof ClientboundSetTitleTextPacket packet) {
            String title = packet.text().getString();

            if (title.toUpperCase().contains("MACRO CHECK")) {
                awaitingSubtitle = true;

                mc.execute(() ->
                    ChatUtils.info("Macro check detected! Waiting for code...")
                );

                // Sometimes the code may also be in the title.
                extractCode(title);
            }
        }

        if (event.packet instanceof ClientboundSetSubtitleTextPacket packet) {
            if (!awaitingSubtitle) return;

            extractCode(packet.text().getString());
        }
    }

    private void extractCode(String text) {
        Matcher matcher = CODE_PATTERN.matcher(text);

        if (matcher.find()) {
            String code = matcher.group(1);
            awaitingSubtitle = false;

            mc.execute(() ->
                ChatUtils.info("Macro Check Code: " + code)
            );
        }
    }
}
