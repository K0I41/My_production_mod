package com.koi41.visualcopy.network;

import com.koi41.visualcopy.VisualCopyMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record PasteClipboardPacket(BlockPos origin, int rotationSteps, boolean includeAir) {
    public static void encode(PasteClipboardPacket packet, FriendlyByteBuf buf) {
        buf.writeBlockPos(packet.origin);
        buf.writeVarInt(packet.rotationSteps);
        buf.writeBoolean(packet.includeAir);
    }

    public static PasteClipboardPacket decode(FriendlyByteBuf buf) {
        return new PasteClipboardPacket(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean());
    }

    public static void handle(PasteClipboardPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) {
                VisualCopyMod.pasteClipboard(player, packet.origin, packet.rotationSteps, packet.includeAir);
            }
        });
        context.setPacketHandled(true);
    }
}
