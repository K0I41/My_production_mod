package com.koi41.visualcopy.network;

import com.koi41.visualcopy.VisualCopyMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record ClearToolStatePacket() {
    public static void encode(ClearToolStatePacket packet, FriendlyByteBuf buf) {
    }

    public static ClearToolStatePacket decode(FriendlyByteBuf buf) {
        return new ClearToolStatePacket();
    }

    public static void handle(ClearToolStatePacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) {
                VisualCopyMod.clearToolState(player);
            }
        });
        context.setPacketHandled(true);
    }
}
