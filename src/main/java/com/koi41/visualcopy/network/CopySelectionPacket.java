package com.koi41.visualcopy.network;

import com.koi41.visualcopy.VisualCopyMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record CopySelectionPacket(BlockPos first, BlockPos second) {
    public static void encode(CopySelectionPacket packet, FriendlyByteBuf buf) {
        buf.writeBlockPos(packet.first);
        buf.writeBlockPos(packet.second);
    }

    public static CopySelectionPacket decode(FriendlyByteBuf buf) {
        return new CopySelectionPacket(buf.readBlockPos(), buf.readBlockPos());
    }

    public static void handle(CopySelectionPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) {
                VisualCopyMod.copySelection(player, packet.first, packet.second);
            }
        });
        context.setPacketHandled(true);
    }
}
