package com.koi41.visualcopy.network;

import com.koi41.visualcopy.client.ClientPacketHandlers;
import net.minecraft.core.Vec3i;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public record ToolStatusPacket(String message, Vec3i clipboardSize, int clipboardVolume) {
    public static void encode(ToolStatusPacket packet, FriendlyByteBuf buf) {
        buf.writeUtf(packet.message);
        buf.writeBoolean(packet.clipboardSize != null);

        if (packet.clipboardSize != null) {
            buf.writeVarInt(packet.clipboardSize.getX());
            buf.writeVarInt(packet.clipboardSize.getY());
            buf.writeVarInt(packet.clipboardSize.getZ());
            buf.writeVarInt(packet.clipboardVolume);
        }
    }

    public static ToolStatusPacket decode(FriendlyByteBuf buf) {
        String message = buf.readUtf();
        boolean hasClipboard = buf.readBoolean();

        if (!hasClipboard) {
            return new ToolStatusPacket(message, null, 0);
        }

        Vec3i size = new Vec3i(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
        int volume = buf.readVarInt();
        return new ToolStatusPacket(message, size, volume);
    }

    public static void handle(ToolStatusPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketHandlers.handleToolStatus(packet)));
        context.setPacketHandled(true);
    }
}
