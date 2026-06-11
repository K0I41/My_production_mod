package com.koi41.visualcopy.network;

import com.koi41.visualcopy.VisualCopyMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record GenerateStylePacket(BlockPos first, BlockPos second, String prompt) {
    public static void encode(GenerateStylePacket packet, FriendlyByteBuf buf) {
        buf.writeBlockPos(packet.first);
        buf.writeBlockPos(packet.second);
        buf.writeUtf(packet.prompt, 80);
    }

    public static GenerateStylePacket decode(FriendlyByteBuf buf) {
        return new GenerateStylePacket(buf.readBlockPos(), buf.readBlockPos(), buf.readUtf(80));
    }

    public static void handle(GenerateStylePacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) {
                VisualCopyMod.generateStyleBuild(player, packet.first, packet.second, packet.prompt);
            }
        });
        context.setPacketHandled(true);
    }
}
