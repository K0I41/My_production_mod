package com.koi41.visualcopy.client;

import com.koi41.visualcopy.network.ToolStatusPacket;

public final class ClientPacketHandlers {
    private ClientPacketHandlers() {
    }

    public static void handleToolStatus(ToolStatusPacket packet) {
        VisualCopyClient.setClipboard(packet.clipboardSize());
        VisualCopyClient.overlay(packet.message());
    }
}
