package com.koi41.visualcopy.network;

import com.koi41.visualcopy.VisualCopyMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record UndoLastPastePacket() {
    public static void encode(UndoLastPastePacket packet, FriendlyByteBuf buf) {
    }

    public static UndoLastPastePacket decode(FriendlyByteBuf buf) {
        return new UndoLastPastePacket();
    }

    public static void handle(UndoLastPastePacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) {
                VisualCopyMod.undoLastPaste(player);
            }
        });
        context.setPacketHandled(true);
    }
}
