package dev.projectileaura;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.player.Input;

/**
 * Forces the sneak flag in outgoing player-input packets without changing
 * the local keyboard state or player input.
 */
public class PacketSneakModule extends Module {
    public PacketSneakModule() {
        super(Categories.Player, "packet-sneak",
            "Forces the serverbound sneak input flag without holding the local sneak key.");
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!(event.packet instanceof ServerboundPlayerInputPacket packet)) return;

        Input input = packet.input();

        // Preserve every other input flag and avoid replacing packets that
        // already report sneaking (for example, when the physical key is held).
        if (input.shift()) return;

        event.cancel();
        event.sendSilently(new ServerboundPlayerInputPacket(
            new Input(
                input.forward(),
                input.backward(),
                input.left(),
                input.right(),
                input.jump(),
                true,
                input.sprint()
            )
        ));
    }
}
