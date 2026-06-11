package com.koi41.visualcopy.client;

import com.koi41.visualcopy.VisualCopyMod;
import com.koi41.visualcopy.network.ClearToolStatePacket;
import com.koi41.visualcopy.network.CopySelectionPacket;
import com.koi41.visualcopy.network.GenerateStylePacket;
import com.koi41.visualcopy.network.PasteClipboardPacket;
import com.koi41.visualcopy.network.UndoLastPastePacket;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public final class VisualCopyClient {
    private static final KeyMapping FIRST_CORNER_KEY = key("key.visualcopy.first_corner", GLFW.GLFW_KEY_Z);
    private static final KeyMapping SECOND_CORNER_KEY = key("key.visualcopy.second_corner", GLFW.GLFW_KEY_X);
    private static final KeyMapping COPY_KEY = key("key.visualcopy.copy", GLFW.GLFW_KEY_C);
    private static final KeyMapping PASTE_KEY = key("key.visualcopy.paste", GLFW.GLFW_KEY_V);
    private static final KeyMapping UNDO_KEY = key("key.visualcopy.undo", GLFW.GLFW_KEY_U);
    private static final KeyMapping ROTATE_KEY = key("key.visualcopy.rotate", GLFW.GLFW_KEY_R);
    private static final KeyMapping TOGGLE_AIR_KEY = key("key.visualcopy.toggle_air", GLFW.GLFW_KEY_G);
    private static final KeyMapping TOGGLE_PREVIEW_KEY = key("key.visualcopy.toggle_preview", GLFW.GLFW_KEY_P);
    private static final KeyMapping CLEAR_KEY = key("key.visualcopy.clear", GLFW.GLFW_KEY_N);
    private static final KeyMapping STYLE_ASSIST_KEY = key("key.visualcopy.style_assist", GLFW.GLFW_KEY_B);

    private static BlockPos firstCorner;
    private static BlockPos secondCorner;
    private static Vec3i clipboardSize;
    private static int rotationSteps;
    private static boolean includeAir = true;
    private static boolean previewEnabled = true;

    private VisualCopyClient() {
    }

    public static void init(IEventBus modEventBus) {
        modEventBus.addListener(VisualCopyClient::registerKeys);
        MinecraftForge.EVENT_BUS.addListener(VisualCopyClient::tick);
        MinecraftForge.EVENT_BUS.addListener(VisualCopyClient::render);
        MinecraftForge.EVENT_BUS.addListener(VisualCopyClient::renderHud);
        MinecraftForge.EVENT_BUS.addListener(VisualCopyClient::handleInteractionKey);
    }

    private static KeyMapping key(String translationKey, int key) {
        return new KeyMapping(
                translationKey,
                InputConstants.Type.KEYSYM,
                key,
                "category.visualcopy"
        );
    }

    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(FIRST_CORNER_KEY);
        event.register(SECOND_CORNER_KEY);
        event.register(COPY_KEY);
        event.register(PASTE_KEY);
        event.register(UNDO_KEY);
        event.register(ROTATE_KEY);
        event.register(TOGGLE_AIR_KEY);
        event.register(TOGGLE_PREVIEW_KEY);
        event.register(CLEAR_KEY);
        event.register(STYLE_ASSIST_KEY);
    }

    public static void setClipboard(Vec3i size) {
        clipboardSize = size;
    }

    private static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null || client.screen != null) {
            return;
        }

        if (!hasTerrainWand(client)) {
            clearKeyClicks();
            return;
        }

        while (FIRST_CORNER_KEY.consumeClick()) {
            BlockPos target = targetedPosition(client);
            if (target == null) {
                overlay("Aim at a block or air point first.");
                continue;
            }
            firstCorner = target;
            overlay("First corner: " + format(target) + selectionSummary());
        }

        while (SECOND_CORNER_KEY.consumeClick()) {
            BlockPos target = targetedPosition(client);
            if (target == null) {
                overlay("Aim at a block or air point first.");
                continue;
            }
            secondCorner = target;
            overlay("Second corner: " + format(target) + selectionSummary());
        }

        while (COPY_KEY.consumeClick()) {
            copySelection();
        }

        while (PASTE_KEY.consumeClick()) {
            pasteClipboard(client);
        }

        while (UNDO_KEY.consumeClick()) {
            VisualCopyMod.NETWORK.sendToServer(new UndoLastPastePacket());
        }

        while (ROTATE_KEY.consumeClick()) {
            rotationSteps = (rotationSteps + 1) % 4;
            overlay("Paste rotation: " + rotationLabel());
        }

        while (TOGGLE_AIR_KEY.consumeClick()) {
            includeAir = !includeAir;
            overlay(includeAir ? "Paste air enabled." : "Paste air disabled.");
        }

        while (TOGGLE_PREVIEW_KEY.consumeClick()) {
            previewEnabled = !previewEnabled;
            overlay(previewEnabled ? "Paste preview enabled." : "Paste preview disabled.");
        }

        while (STYLE_ASSIST_KEY.consumeClick()) {
            openStyleAssist(client);
        }

        while (CLEAR_KEY.consumeClick()) {
            clearToolState();
            VisualCopyMod.NETWORK.sendToServer(new ClearToolStatePacket());
        }
    }

    private static void copySelection() {
        if (firstCorner == null || secondCorner == null) {
            overlay("Set both selection corners first.");
            return;
        }

        VisualCopyMod.NETWORK.sendToServer(new CopySelectionPacket(firstCorner, secondCorner));
    }

    private static void pasteClipboard(Minecraft client) {
        if (clipboardSize == null) {
            overlay("Clipboard is empty.");
            return;
        }

        BlockPos target = targetedPosition(client);
        if (target == null) {
            overlay("Aim at the paste origin block first.");
            return;
        }

        VisualCopyMod.NETWORK.sendToServer(new PasteClipboardPacket(target, rotationSteps, includeAir));
    }

    private static void handleInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft client = Minecraft.getInstance();
        if (!event.isUseItem() || client.player == null || client.level == null || client.screen != null) {
            return;
        }

        if (!hasTerrainWand(client) || !client.player.isShiftKeyDown()) {
            return;
        }

        copySelection();
        event.setSwingHand(false);
        event.setCanceled(true);
    }

    private static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null || !hasTerrainWand(client)) {
            return;
        }

        PoseStack matrices = event.getPoseStack();
        Vec3 camera = event.getCamera().getPosition();
        MultiBufferSource.BufferSource bufferSource = client.renderBuffers().bufferSource();
        VertexConsumer lines = bufferSource.getBuffer(RenderType.lines());
        BlockPos target = targetedPosition(client);

        if (firstCorner != null && secondCorner != null) {
            drawBox(matrices, lines, selectionBox(firstCorner, secondCorner), camera, 1.0F, 0.82F, 0.15F, 1.0F);
        } else if (firstCorner != null) {
            BlockPos previewCorner = target == null ? firstCorner : target;
            drawBox(matrices, lines, selectionBox(firstCorner, previewCorner), camera, 1.0F, 0.82F, 0.15F, 1.0F);
        } else if (secondCorner != null) {
            drawBox(matrices, lines, selectionBox(secondCorner, secondCorner), camera, 1.0F, 0.82F, 0.15F, 1.0F);
        }

        if (previewEnabled && clipboardSize != null && target != null) {
            Vec3i previewSize = rotatedClipboardSize();
            BlockPos previewEnd = target.offset(
                    previewSize.getX() - 1,
                    previewSize.getY() - 1,
                    previewSize.getZ() - 1
            );
            drawBox(matrices, lines, selectionBox(target, previewEnd), camera, 0.1F, 0.85F, 1.0F, 1.0F);
        }

        bufferSource.endBatch(RenderType.lines());
    }

    private static void renderHud(RenderGuiEvent.Post event) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.options.hideGui || !hasTerrainWand(client)) {
            return;
        }

        List<String> lines = new ArrayList<>();
        Vec3i selectionSize = activeSelectionSize(client);
        if (selectionSize != null) {
            lines.add("Selection: " + formatSize(selectionSize) + " (" + volume(selectionSize) + " blocks)");
        }

        if (clipboardSize != null) {
            Vec3i pasteSize = rotatedClipboardSize();
            lines.add("Clipboard: " + formatSize(clipboardSize) + " | Paste: " + formatSize(pasteSize));
        }

        lines.add("Rotation: " + rotationLabel() + " | Air: " + (includeAir ? "on" : "off"));

        GuiGraphics graphics = event.getGuiGraphics();
        int y = 8;
        for (String line : lines) {
            graphics.drawString(client.font, line, 8, y, 0xE6FFFFFF, true);
            y += 10;
        }

        drawControlGuide(client, graphics);
    }

    private static void drawBox(PoseStack matrices, VertexConsumer lines, AABB box, Vec3 camera, float red, float green, float blue, float alpha) {
        LevelRenderer.renderLineBox(matrices, lines, box.move(-camera.x, -camera.y, -camera.z), red, green, blue, alpha);
    }

    private static AABB selectionBox(BlockPos first, BlockPos second) {
        int minX = Math.min(first.getX(), second.getX());
        int minY = Math.min(first.getY(), second.getY());
        int minZ = Math.min(first.getZ(), second.getZ());
        int maxX = Math.max(first.getX(), second.getX()) + 1;
        int maxY = Math.max(first.getY(), second.getY()) + 1;
        int maxZ = Math.max(first.getZ(), second.getZ()) + 1;
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static BlockPos targetedPosition(Minecraft client) {
        if (client.hitResult instanceof BlockHitResult hitResult && hitResult.getType() == HitResult.Type.BLOCK) {
            return hitResult.getBlockPos();
        }

        if (client.player == null || client.gameMode == null) {
            return null;
        }

        Vec3 eye = client.player.getEyePosition();
        Vec3 look = client.player.getViewVector(1.0F);
        double reach = Math.max(5.0D, client.gameMode.getPickRange());
        Vec3 end = eye.add(look.scale(reach));
        return BlockPos.containing(end);
    }

    private static String format(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private static boolean hasTerrainWand(Minecraft client) {
        return client.player != null
                && (VisualCopyMod.isTerrainWand(client.player.getMainHandItem()) || VisualCopyMod.isTerrainWand(client.player.getOffhandItem()));
    }

    private static void clearKeyClicks() {
        while (FIRST_CORNER_KEY.consumeClick()) {
        }
        while (SECOND_CORNER_KEY.consumeClick()) {
        }
        while (COPY_KEY.consumeClick()) {
        }
        while (PASTE_KEY.consumeClick()) {
        }
        while (UNDO_KEY.consumeClick()) {
        }
        while (ROTATE_KEY.consumeClick()) {
        }
        while (TOGGLE_AIR_KEY.consumeClick()) {
        }
        while (TOGGLE_PREVIEW_KEY.consumeClick()) {
        }
        while (CLEAR_KEY.consumeClick()) {
        }
        while (STYLE_ASSIST_KEY.consumeClick()) {
        }
    }

    private static void openStyleAssist(Minecraft client) {
        if (firstCorner == null || secondCorner == null) {
            overlay("Set both selection corners first.");
            return;
        }

        client.setScreen(new StyleAssistScreen(firstCorner, secondCorner));
    }

    private static void clearToolState() {
        firstCorner = null;
        secondCorner = null;
        clipboardSize = null;
        rotationSteps = 0;
        includeAir = true;
        previewEnabled = true;
        overlay("Cleared tool state.");
    }

    private static String selectionSummary() {
        Vec3i size = selectionSize();
        if (size == null) {
            return "";
        }
        return " | Selection " + formatSize(size) + " (" + volume(size) + " blocks)";
    }

    private static Vec3i selectionSize() {
        if (firstCorner == null || secondCorner == null) {
            return null;
        }

        return sizeBetween(firstCorner, secondCorner);
    }

    private static Vec3i activeSelectionSize(Minecraft client) {
        if (firstCorner == null) {
            return null;
        }

        if (secondCorner != null) {
            return sizeBetween(firstCorner, secondCorner);
        }

        BlockPos target = targetedPosition(client);
        if (target == null) {
            return new Vec3i(1, 1, 1);
        }

        return sizeBetween(firstCorner, target);
    }

    private static Vec3i sizeBetween(BlockPos first, BlockPos second) {
        return new Vec3i(
                Math.abs(first.getX() - second.getX()) + 1,
                Math.abs(first.getY() - second.getY()) + 1,
                Math.abs(first.getZ() - second.getZ()) + 1
        );
    }

    private static Vec3i rotatedClipboardSize() {
        if (clipboardSize == null || rotationSteps % 2 == 0) {
            return clipboardSize;
        }

        return new Vec3i(clipboardSize.getZ(), clipboardSize.getY(), clipboardSize.getX());
    }

    private static long volume(Vec3i size) {
        return (long) size.getX() * size.getY() * size.getZ();
    }

    private static String formatSize(Vec3i size) {
        return size.getX() + " x " + size.getY() + " x " + size.getZ();
    }

    private static String rotationLabel() {
        return (rotationSteps * 90) + " deg";
    }

    private static void drawControlGuide(Minecraft client, GuiGraphics graphics) {
        String guideLine1 = "Z: 1\u70b9\u76ee  X: 2\u70b9\u76ee  C: \u30b3\u30d4\u30fc  V: \u8cbc\u308a\u4ed8\u3051";
        String guideLine2 = "Shift+\u53f3\u30af\u30ea\u30c3\u30af: \u30b3\u30d4\u30fc";
        String guideLine3 = "B: \u5efa\u7bc9\u88dc\u5b8c  U: Undo  R: \u56de\u8ee2  G: \u7a7a\u6c17  P: Preview  N: \u30af\u30ea\u30a2";
        int centerX = client.getWindow().getGuiScaledWidth() / 2;
        int y = client.getWindow().getGuiScaledHeight() - 74;
        int width = Math.max(Math.max(client.font.width(guideLine1), client.font.width(guideLine2)), client.font.width(guideLine3)) + 16;

        graphics.fill(centerX - width / 2, y - 4, centerX + width / 2, y + 32, 0x66000000);
        graphics.drawCenteredString(client.font, guideLine1, centerX, y, 0xFFFFFFFF);
        graphics.drawCenteredString(client.font, guideLine2, centerX, y + 10, 0xFFE6F6FF);
        graphics.drawCenteredString(client.font, guideLine3, centerX, y + 20, 0xFFE6F6FF);
    }

    public static void overlay(String message) {
        Minecraft client = Minecraft.getInstance();
        if (client.gui != null) {
            client.gui.setOverlayMessage(Component.literal(message), false);
        }
    }

    private static final class StyleAssistScreen extends Screen {
        private final BlockPos first;
        private final BlockPos second;
        private EditBox promptBox;

        private StyleAssistScreen(BlockPos first, BlockPos second) {
            super(Component.literal("Build Style Assist"));
            this.first = first;
            this.second = second;
        }

        @Override
        protected void init() {
            int panelWidth = 260;
            int left = (this.width - panelWidth) / 2;
            int top = this.height / 2 - 70;

            this.promptBox = new EditBox(this.font, left, top + 30, panelWidth, 20, Component.literal("Style prompt"));
            this.promptBox.setValue("\u548c\u98a8");
            this.addRenderableWidget(this.promptBox);
            this.setInitialFocus(this.promptBox);

            int presetY = top + 58;
            addPreset(left, presetY, "\u548c\u98a8");
            addPreset(left + 66, presetY, "\u57ce");
            addPreset(left + 132, presetY, "\u6d0b\u9928");
            addPreset(left + 198, presetY, "\u5de5\u696d");

            this.addRenderableWidget(Button.builder(Component.literal("\u751f\u6210"), button -> generate())
                    .bounds(left, top + 92, 126, 20)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("\u9589\u3058\u308b"), button -> onClose())
                    .bounds(left + 134, top + 92, 126, 20)
                    .build());
        }

        private void addPreset(int x, int y, String value) {
            this.addRenderableWidget(Button.builder(Component.literal(value), button -> this.promptBox.setValue(value))
                    .bounds(x, y, 58, 20)
                    .build());
        }

        private void generate() {
            String prompt = this.promptBox.getValue().trim();
            if (prompt.isEmpty()) {
                prompt = "\u548c\u98a8";
            }

            VisualCopyMod.NETWORK.sendToServer(new GenerateStylePacket(this.first, this.second, prompt));
            this.onClose();
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                generate();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            this.renderBackground(graphics);
            int centerX = this.width / 2;
            int top = this.height / 2 - 70;
            graphics.drawCenteredString(this.font, "\u5efa\u7bc9\u30b9\u30bf\u30a4\u30eb\u88dc\u5b8c", centerX, top, 0xFFFFFFFF);
            graphics.drawString(this.font, "\u5165\u529b\u4f8b: \u548c\u98a8 / \u57ce / \u6d0b\u9928 / \u5de5\u696d / \u30ac\u30e9\u30b9", centerX - 130, top + 16, 0xFFE6F6FF, true);
            graphics.drawString(this.font, "Enter\u3067\u751f\u6210\u3002\u7bc4\u56f2\u5185\u3060\u3051\u7f6e\u304d\u63db\u3048\u307e\u3059\u3002", centerX - 130, top + 120, 0xFFB8C7D9, true);
            super.render(graphics, mouseX, mouseY, partialTick);
        }
    }
}
