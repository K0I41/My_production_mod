package com.koi41.visualcopy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.koi41.visualcopy.client.VisualCopyClient;
import com.koi41.visualcopy.network.ClearToolStatePacket;
import com.koi41.visualcopy.network.CopySelectionPacket;
import com.koi41.visualcopy.network.GenerateStylePacket;
import com.koi41.visualcopy.network.PasteClipboardPacket;
import com.koi41.visualcopy.network.ToolStatusPacket;
import com.koi41.visualcopy.network.UndoLastPastePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Mod(VisualCopyMod.MOD_ID)
public final class VisualCopyMod {
    public static final String MOD_ID = "visualcopy";
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MOD_ID);
    public static final RegistryObject<Item> TERRAIN_WAND = ITEMS.register(
            "terrain_wand",
            () -> new Item(new Item.Properties().stacksTo(1))
    );

    private static final String PROTOCOL_VERSION = "1";
    public static final SimpleChannel NETWORK = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private static final int MAX_VOLUME = 32768;
    private static final int MAX_UNDOS = 10;
    private static final Map<UUID, Clipboard> CLIPBOARDS = new ConcurrentHashMap<>();
    private static final Map<UUID, Deque<UndoSnapshot>> UNDO_HISTORY = new ConcurrentHashMap<>();

    public VisualCopyMod() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(modEventBus);
        modEventBus.addListener(VisualCopyMod::addCreativeTabItems);

        registerNetwork();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> VisualCopyClient.init(modEventBus));
    }

    private static void addCreativeTabItems(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(TERRAIN_WAND);
        }
    }

    private static void registerNetwork() {
        int packetId = 0;
        NETWORK.registerMessage(
                packetId++,
                CopySelectionPacket.class,
                CopySelectionPacket::encode,
                CopySelectionPacket::decode,
                CopySelectionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        NETWORK.registerMessage(
                packetId++,
                PasteClipboardPacket.class,
                PasteClipboardPacket::encode,
                PasteClipboardPacket::decode,
                PasteClipboardPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        NETWORK.registerMessage(
                packetId++,
                ToolStatusPacket.class,
                ToolStatusPacket::encode,
                ToolStatusPacket::decode,
                ToolStatusPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );
        NETWORK.registerMessage(
                packetId++,
                UndoLastPastePacket.class,
                UndoLastPastePacket::encode,
                UndoLastPastePacket::decode,
                UndoLastPastePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        NETWORK.registerMessage(
                packetId++,
                ClearToolStatePacket.class,
                ClearToolStatePacket::encode,
                ClearToolStatePacket::decode,
                ClearToolStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        NETWORK.registerMessage(
                packetId,
                GenerateStylePacket.class,
                GenerateStylePacket::encode,
                GenerateStylePacket::decode,
                GenerateStylePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
    }

    public static void copySelection(ServerPlayer player, BlockPos first, BlockPos second) {
        if (!canUseTool(player)) {
            return;
        }

        ServerLevel world = player.serverLevel();
        BlockPos min = min(first, second);
        BlockPos max = max(first, second);
        int volume = volume(min, max);

        if (volume > MAX_VOLUME) {
            sendStatus(player, "Selection is too large: " + volume + " blocks. Max is " + MAX_VOLUME + ".", currentClipboard(player));
            return;
        }

        Vec3i size = new Vec3i(
                max.getX() - min.getX() + 1,
                max.getY() - min.getY() + 1,
                max.getZ() - min.getZ() + 1
        );
        List<CopiedBlock> blocks = new ArrayList<>(volume);

        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            BlockPos immutablePos = pos.immutable();
            BlockState state = world.getBlockState(immutablePos);
            CompoundTag blockEntityNbt = null;
            BlockEntity blockEntity = world.getBlockEntity(immutablePos);

            if (blockEntity != null) {
                blockEntityNbt = blockEntity.saveWithFullMetadata().copy();
            }

            Vec3i relative = new Vec3i(
                    immutablePos.getX() - min.getX(),
                    immutablePos.getY() - min.getY(),
                    immutablePos.getZ() - min.getZ()
            );
            blocks.add(new CopiedBlock(relative, state, blockEntityNbt));
        }

        Clipboard clipboard = new Clipboard(size, blocks);
        CLIPBOARDS.put(player.getUUID(), clipboard);
        sendStatus(player, "Copied " + volume + " blocks.", clipboard);
    }

    public static void pasteClipboard(ServerPlayer player, BlockPos origin, int rotationSteps, boolean includeAir) {
        if (!canUseTool(player)) {
            return;
        }

        Clipboard clipboard = currentClipboard(player);
        if (clipboard == null) {
            sendStatus(player, "Clipboard is empty.", null);
            return;
        }

        ServerLevel world = player.serverLevel();
        int placed = 0;
        List<SavedBlock> previousBlocks = new ArrayList<>();

        for (CopiedBlock copiedBlock : clipboard.blocks()) {
            if (!includeAir && copiedBlock.state().isAir()) {
                continue;
            }

            Vec3i relative = rotateRelative(copiedBlock.relativePos(), clipboard.size(), rotationSteps);
            BlockPos target = origin.offset(relative.getX(), relative.getY(), relative.getZ());
            if (target.getY() < world.getMinBuildHeight() || target.getY() >= world.getMaxBuildHeight()) {
                continue;
            }

            previousBlocks.add(saveBlock(world, target));
            applyBlock(world, target, rotateState(copiedBlock.state(), rotationSteps), copiedBlock.blockEntityNbt());

            placed++;
        }

        if (placed > 0) {
            pushUndo(player, new UndoSnapshot(world.dimension(), previousBlocks));
        }

        sendStatus(player, "Pasted " + placed + " blocks. Rotation " + rotationLabel(rotationSteps) + ". Air " + (includeAir ? "on" : "off") + ".", clipboard);
    }

    public static void undoLastPaste(ServerPlayer player) {
        if (!canUseTool(player)) {
            return;
        }

        Deque<UndoSnapshot> history = UNDO_HISTORY.get(player.getUUID());
        if (history == null || history.isEmpty()) {
            sendStatus(player, "Nothing to undo.", currentClipboard(player));
            return;
        }

        UndoSnapshot snapshot = history.pop();
        ServerLevel world = player.getServer().getLevel(snapshot.dimension());
        if (world == null) {
            sendStatus(player, "Cannot undo because the target dimension is unavailable.", currentClipboard(player));
            return;
        }

        int restored = 0;
        for (SavedBlock savedBlock : snapshot.blocks()) {
            applyBlock(world, savedBlock.pos(), savedBlock.state(), savedBlock.blockEntityNbt());
            restored++;
        }

        sendStatus(player, "Undid " + restored + " blocks.", currentClipboard(player));
    }

    public static void clearToolState(ServerPlayer player) {
        if (!hasTerrainWand(player)) {
            sendStatus(player, "Hold the Terrain Wand to use this tool.", currentClipboard(player));
            return;
        }

        CLIPBOARDS.remove(player.getUUID());
        UNDO_HISTORY.remove(player.getUUID());
        sendStatus(player, "Cleared selection, clipboard, and undo history.", null);
    }

    public static void generateStyleBuild(ServerPlayer player, BlockPos first, BlockPos second, String prompt) {
        if (!canUseTool(player)) {
            return;
        }

        ServerLevel world = player.serverLevel();
        BlockPos min = min(first, second);
        BlockPos max = max(first, second);
        int volume = volume(min, max);

        if (volume > MAX_VOLUME) {
            sendStatus(player, "Style area is too large: " + volume + " blocks. Max is " + MAX_VOLUME + ".", currentClipboard(player));
            return;
        }

        Vec3i size = new Vec3i(
                max.getX() - min.getX() + 1,
                max.getY() - min.getY() + 1,
                max.getZ() - min.getZ() + 1
        );

        if (size.getY() < 2) {
            sendStatus(player, "Select an area at least 2 blocks tall for style assist.", currentClipboard(player));
            return;
        }

        StylePlan plan = DesignPlanner.plan(prompt, size);
        List<SavedBlock> previousBlocks = new ArrayList<>(volume);
        int placed = 0;

        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            BlockPos target = pos.immutable();
            int localX = target.getX() - min.getX();
            int localY = target.getY() - min.getY();
            int localZ = target.getZ() - min.getZ();
            BlockState state = plan.stateFor(localX, localY, localZ, size);

            previousBlocks.add(saveBlock(world, target));
            applyBlock(world, target, state, null);
            placed++;
        }

        if (placed > 0) {
            pushUndo(player, new UndoSnapshot(world.dimension(), previousBlocks));
        }

        sendStatus(player, "Generated " + plan.label() + " plan: " + plan.intent() + " (" + placed + " blocks).", currentClipboard(player));
    }

    public static boolean isTerrainWand(ItemStack stack) {
        return stack.is(TERRAIN_WAND.get());
    }

    private static boolean canUseTool(ServerPlayer player) {
        if (!hasTerrainWand(player)) {
            sendStatus(player, "Hold the Terrain Wand to use this tool.", currentClipboard(player));
            return false;
        }

        if (!canEdit(player)) {
            sendStatus(player, "Creative mode or operator permission is required.", currentClipboard(player));
            return false;
        }

        return true;
    }

    private static boolean hasTerrainWand(ServerPlayer player) {
        return isTerrainWand(player.getMainHandItem()) || isTerrainWand(player.getOffhandItem());
    }

    private static boolean canEdit(ServerPlayer player) {
        return player.isCreative() || player.hasPermissions(2);
    }

    private static Clipboard currentClipboard(ServerPlayer player) {
        return CLIPBOARDS.get(player.getUUID());
    }

    private static void pushUndo(ServerPlayer player, UndoSnapshot snapshot) {
        Deque<UndoSnapshot> history = UNDO_HISTORY.computeIfAbsent(player.getUUID(), ignored -> new ArrayDeque<>());
        history.push(snapshot);

        while (history.size() > MAX_UNDOS) {
            history.removeLast();
        }
    }

    private static SavedBlock saveBlock(ServerLevel world, BlockPos pos) {
        CompoundTag blockEntityNbt = null;
        BlockEntity blockEntity = world.getBlockEntity(pos);

        if (blockEntity != null) {
            blockEntityNbt = blockEntity.saveWithFullMetadata().copy();
        }

        return new SavedBlock(pos.immutable(), world.getBlockState(pos), blockEntityNbt);
    }

    private static void applyBlock(ServerLevel world, BlockPos target, BlockState state, CompoundTag blockEntityNbt) {
        world.setBlock(target, state, Block.UPDATE_ALL);

        if (blockEntityNbt != null) {
            BlockEntity blockEntity = world.getBlockEntity(target);
            if (blockEntity != null) {
                CompoundTag tag = blockEntityNbt.copy();
                tag.putInt("x", target.getX());
                tag.putInt("y", target.getY());
                tag.putInt("z", target.getZ());
                blockEntity.load(tag);
                blockEntity.setChanged();
            }
        }
    }

    private static Vec3i rotateRelative(Vec3i relative, Vec3i size, int rotationSteps) {
        return switch (Math.floorMod(rotationSteps, 4)) {
            case 1 -> new Vec3i(size.getZ() - 1 - relative.getZ(), relative.getY(), relative.getX());
            case 2 -> new Vec3i(size.getX() - 1 - relative.getX(), relative.getY(), size.getZ() - 1 - relative.getZ());
            case 3 -> new Vec3i(relative.getZ(), relative.getY(), size.getX() - 1 - relative.getX());
            default -> relative;
        };
    }

    private static BlockState rotateState(BlockState state, int rotationSteps) {
        return state.rotate(switch (Math.floorMod(rotationSteps, 4)) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        });
    }

    private static String rotationLabel(int rotationSteps) {
        return (Math.floorMod(rotationSteps, 4) * 90) + " deg";
    }

    private static int volume(BlockPos min, BlockPos max) {
        long x = (long) max.getX() - min.getX() + 1L;
        long y = (long) max.getY() - min.getY() + 1L;
        long z = (long) max.getZ() - min.getZ() + 1L;
        long volume = x * y * z;
        return volume > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) volume;
    }

    private static BlockPos min(BlockPos first, BlockPos second) {
        return new BlockPos(
                Math.min(first.getX(), second.getX()),
                Math.min(first.getY(), second.getY()),
                Math.min(first.getZ(), second.getZ())
        );
    }

    private static BlockPos max(BlockPos first, BlockPos second) {
        return new BlockPos(
                Math.max(first.getX(), second.getX()),
                Math.max(first.getY(), second.getY()),
                Math.max(first.getZ(), second.getZ())
        );
    }

    private static void sendStatus(ServerPlayer player, String message, Clipboard clipboard) {
        player.displayClientMessage(Component.literal(message), true);
        Vec3i size = clipboard == null ? null : clipboard.size();
        int blockCount = clipboard == null ? 0 : clipboard.blocks().size();
        NETWORK.send(PacketDistributor.PLAYER.with(() -> player), new ToolStatusPacket(message, size, blockCount));
    }

    private record Clipboard(Vec3i size, List<CopiedBlock> blocks) {
    }

    private record CopiedBlock(Vec3i relativePos, BlockState state, CompoundTag blockEntityNbt) {
    }

    private record UndoSnapshot(ResourceKey<Level> dimension, List<SavedBlock> blocks) {
    }

    private record SavedBlock(BlockPos pos, BlockState state, CompoundTag blockEntityNbt) {
    }

    private static final class DesignPlanner {
        private DesignPlanner() {
        }

        private static StylePlan plan(String prompt, Vec3i size) {
            StylePlan aiPlan = OpenAiDesignPlanner.tryPlan(prompt, size);
            if (aiPlan != null) {
                return aiPlan;
            }
            return LocalDesignPlanner.plan(prompt, size);
        }
    }

    private static final class OpenAiDesignPlanner {
        private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        private OpenAiDesignPlanner() {
        }

        private static StylePlan tryPlan(String prompt, Vec3i size) {
            String apiKey = readSetting("OPENAI_API_KEY", "visualcopy.openai.api_key");
            if (apiKey == null || apiKey.isBlank()) {
                return null;
            }

            try {
                String model = readSetting("OPENAI_MODEL", "visualcopy.openai.model");
                if (model == null || model.isBlank()) {
                    model = "gpt-5.4-mini";
                }

                String baseUrl = readSetting("OPENAI_BASE_URL", "visualcopy.openai.base_url");
                if (baseUrl == null || baseUrl.isBlank()) {
                    baseUrl = "https://api.openai.com/v1";
                }

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(trimTrailingSlash(baseUrl) + "/responses"))
                        .timeout(Duration.ofSeconds(12))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(buildRequestBody(model, prompt, size), StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return null;
                }

                String outputText = extractOutputText(JsonParser.parseString(response.body()));
                if (outputText == null || outputText.isBlank()) {
                    return null;
                }

                return planFromAiJson(JsonParser.parseString(outputText).getAsJsonObject(), size);
            } catch (Exception ignored) {
                return null;
            }
        }

        private static StylePlan planFromAiJson(JsonObject json, Vec3i size) {
            String style = getString(json, "style", "japanese");
            StylePalette palette = StylePalette.fromPrompt(style);
            int height = size.getY();
            int interval = clamp(getInt(json, "pillar_interval", 4), 3, 10);
            int pillarWidth = clamp(getInt(json, "pillar_width", 1), 1, 2);
            boolean windows = getBoolean(json, "windows", true);
            int windowBottom = clamp(getInt(json, "window_bottom", 2), 1, Math.max(1, height - 2));
            int windowTopMargin = clamp(getInt(json, "window_top_margin", 3), 1, Math.max(1, height - 1));
            int windowTop = Math.max(windowBottom, height - windowTopMargin);
            boolean crenellations = getBoolean(json, "crenellations", style.contains("castle") || style.contains("\u57ce"));
            boolean accentGrid = getBoolean(json, "accent_grid", false);
            boolean hollowInterior = getBoolean(json, "hollow_interior", Math.min(size.getX(), size.getZ()) > 2);
            String intent = getString(json, "intent", "AI planned " + palette.label());

            return new StylePlan(
                    palette.label(),
                    "AI: " + sanitizeIntent(intent),
                    palette,
                    interval,
                    pillarWidth,
                    windows,
                    windowBottom,
                    windowTop,
                    crenellations,
                    accentGrid,
                    hollowInterior
            );
        }

        private static String buildRequestBody(String model, String prompt, Vec3i size) {
            JsonObject root = new JsonObject();
            root.addProperty("model", model);
            root.addProperty("input", """
                    You are a Minecraft creative building style planner.
                    Return only a compact JSON plan for a safe in-mod generator.
                    Do not output block coordinates. Do not place blocks directly.
                    Pick values that fit this selected area:
                    size_x=%d, size_y=%d, size_z=%d
                    User style prompt: %s
                    """.formatted(size.getX(), size.getY(), size.getZ(), prompt == null ? "" : prompt));

            JsonObject text = new JsonObject();
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_schema");
            format.addProperty("name", "minecraft_build_style_plan");
            format.addProperty("strict", true);
            format.add("schema", buildSchema());
            text.add("format", format);
            root.add("text", text);

            JsonObject reasoning = new JsonObject();
            reasoning.addProperty("effort", "low");
            root.add("reasoning", reasoning);

            return root.toString();
        }

        private static JsonObject buildSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject properties = new JsonObject();
            properties.add("style", stringEnum("japanese", "castle", "western", "industrial", "glass"));
            properties.add("intent", stringSchema());
            properties.add("pillar_interval", integerSchema(3, 10));
            properties.add("pillar_width", integerSchema(1, 2));
            properties.add("windows", booleanSchema());
            properties.add("window_bottom", integerSchema(1, 6));
            properties.add("window_top_margin", integerSchema(1, 6));
            properties.add("crenellations", booleanSchema());
            properties.add("accent_grid", booleanSchema());
            properties.add("hollow_interior", booleanSchema());
            schema.add("properties", properties);

            JsonArray required = new JsonArray();
            required.add("style");
            required.add("intent");
            required.add("pillar_interval");
            required.add("pillar_width");
            required.add("windows");
            required.add("window_bottom");
            required.add("window_top_margin");
            required.add("crenellations");
            required.add("accent_grid");
            required.add("hollow_interior");
            schema.add("required", required);
            schema.addProperty("additionalProperties", false);
            return schema;
        }

        private static JsonObject stringEnum(String... values) {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "string");
            JsonArray enums = new JsonArray();
            for (String value : values) {
                enums.add(value);
            }
            schema.add("enum", enums);
            return schema;
        }

        private static JsonObject stringSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "string");
            return schema;
        }

        private static JsonObject integerSchema(int min, int max) {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "integer");
            return schema;
        }

        private static JsonObject booleanSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "boolean");
            return schema;
        }

        private static String extractOutputText(JsonElement element) {
            if (element == null || element.isJsonNull()) {
                return null;
            }

            if (element.isJsonObject()) {
                JsonObject object = element.getAsJsonObject();
                if (object.has("output_text") && object.get("output_text").isJsonPrimitive()) {
                    return object.get("output_text").getAsString();
                }
                if (object.has("text") && object.get("text").isJsonPrimitive()) {
                    return object.get("text").getAsString();
                }
                if (object.has("content")) {
                    String content = extractOutputText(object.get("content"));
                    if (content != null) {
                        return content;
                    }
                }
                if (object.has("output")) {
                    String output = extractOutputText(object.get("output"));
                    if (output != null) {
                        return output;
                    }
                }
                for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                    String nested = extractOutputText(entry.getValue());
                    if (nested != null && nested.trim().startsWith("{")) {
                        return nested;
                    }
                }
            }

            if (element.isJsonArray()) {
                for (JsonElement child : element.getAsJsonArray()) {
                    String text = extractOutputText(child);
                    if (text != null) {
                        return text;
                    }
                }
            }

            return null;
        }

        private static String getString(JsonObject json, String key, String fallback) {
            return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : fallback;
        }

        private static int getInt(JsonObject json, String key, int fallback) {
            return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsInt() : fallback;
        }

        private static boolean getBoolean(JsonObject json, String key, boolean fallback) {
            return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsBoolean() : fallback;
        }

        private static int clamp(int value, int min, int max) {
            return Math.max(min, Math.min(max, value));
        }

        private static String readSetting(String environmentKey, String propertyKey) {
            String property = System.getProperty(propertyKey);
            if (property != null && !property.isBlank()) {
                return property;
            }
            return System.getenv(environmentKey);
        }

        private static String trimTrailingSlash(String value) {
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
            return value;
        }

        private static String sanitizeIntent(String intent) {
            String sanitized = intent.replace('\n', ' ').replace('\r', ' ').trim();
            return sanitized.length() > 90 ? sanitized.substring(0, 90) : sanitized;
        }
    }

    private static final class LocalDesignPlanner {
        private LocalDesignPlanner() {
        }

        private static StylePlan plan(String prompt, Vec3i size) {
            String normalized = prompt == null ? "" : prompt.toLowerCase();
            StylePalette palette = StylePalette.fromPrompt(normalized);
            int length = Math.max(size.getX(), size.getZ());
            int height = size.getY();
            int interval = switch (palette.label()) {
                case "Castle" -> 5;
                case "Western" -> 6;
                case "Industrial" -> 5;
                case "Glass" -> 4;
                default -> 4;
            };

            if (normalized.contains("\u7d30") || normalized.contains("dense") || normalized.contains("\u7a93\u591a")) {
                interval = Math.max(3, interval - 1);
            }
            if (normalized.contains("\u5927") || normalized.contains("wide") || normalized.contains("large")) {
                interval = Math.min(8, interval + 1);
            }
            if (length >= 24) {
                interval += 1;
            }

            boolean heavy = normalized.contains("\u91cd\u539a") || normalized.contains("\u592a") || normalized.contains("heavy") || palette.label().equals("Castle");
            boolean windows = !normalized.contains("\u7a93\u306a\u3057") && !normalized.contains("no window") && !normalized.contains("solid");
            int pillarWidth = heavy ? 2 : 1;
            int windowBottom = normalized.contains("\u5927\u7a93") || normalized.contains("large window") ? 1 : 2;
            int windowTop = Math.max(windowBottom, height - (normalized.contains("\u5927\u7a93") ? 2 : 3));
            boolean crenellations = palette.label().equals("Castle") || normalized.contains("\u57ce\u58c1") || normalized.contains("battlement");
            boolean accentGrid = normalized.contains("\u8c6a\u83ef") || normalized.contains("\u88c5\u98fe") || normalized.contains("ornate");
            boolean hollowInterior = Math.min(size.getX(), size.getZ()) > 2;
            String intent = summarizeIntent(normalized, palette, interval, windows, heavy, accentGrid);

            return new StylePlan(palette.label(), intent, palette, interval, pillarWidth, windows, windowBottom, windowTop, crenellations, accentGrid, hollowInterior);
        }

        private static String summarizeIntent(String normalized, StylePalette palette, int interval, boolean windows, boolean heavy, boolean accentGrid) {
            List<String> parts = new ArrayList<>();
            parts.add(palette.label());
            parts.add("rhythm " + interval);
            parts.add(windows ? "windows" : "solid");
            if (heavy) {
                parts.add("heavy pillars");
            }
            if (accentGrid) {
                parts.add("ornate accents");
            }
            if (normalized.contains("\u660e\u308b") || normalized.contains("bright")) {
                parts.add("bright");
            }
            return String.join(", ", parts);
        }
    }

    private record StylePlan(
            String label,
            String intent,
            StylePalette palette,
            int pillarInterval,
            int pillarWidth,
            boolean windows,
            int windowBottom,
            int windowTop,
            boolean crenellations,
            boolean accentGrid,
            boolean hollowInterior
    ) {
        private BlockState stateFor(int localX, int localY, int localZ, Vec3i size) {
            boolean alongX = size.getX() >= size.getZ();
            int length = alongX ? size.getX() : size.getZ();
            int depth = alongX ? size.getZ() : size.getX();
            int run = alongX ? localX : localZ;
            int across = alongX ? localZ : localX;
            int height = size.getY();
            int interval = Math.max(3, Math.min(10, pillarInterval));
            int phase = Math.floorMod(run, interval);

            boolean edgeRun = run == 0 || run == length - 1;
            boolean edgeDepth = across == 0 || across == depth - 1;
            boolean surface = depth <= 2 || edgeDepth;
            boolean top = localY == height - 1;
            boolean baseLine = localY == 0;
            boolean pillarLine = edgeRun || phase < pillarWidth || phase >= interval - pillarWidth;
            boolean upperBeam = localY == height - 2 || localY == Math.max(1, height / 2);
            boolean window = surface
                    && windows
                    && height >= 5
                    && localY >= windowBottom
                    && localY <= windowTop
                    && phase >= pillarWidth + 1
                    && phase <= interval - pillarWidth - 1;

            if (baseLine) {
                return palette.base();
            }

            if (top) {
                if (crenellations && surface && run % 2 == 1) {
                    return Blocks.AIR.defaultBlockState();
                }
                return palette.accent();
            }

            if (!surface && hollowInterior) {
                return Blocks.AIR.defaultBlockState();
            }

            if (pillarLine) {
                return palette.pillar();
            }

            if (upperBeam) {
                return palette.trim();
            }

            if (accentGrid && surface && run % 3 == 0 && localY % 3 == 0) {
                return palette.accent();
            }

            if (window) {
                return palette.glass();
            }

            return palette.wall();
        }
    }

    private record StylePalette(String label, BlockState base, BlockState wall, BlockState pillar, BlockState trim, BlockState accent, BlockState glass) {
        private static StylePalette fromPrompt(String prompt) {
            String normalized = prompt == null ? "" : prompt.toLowerCase();

            if (normalized.contains("castle") || normalized.contains("\u57ce")) {
                return new StylePalette(
                        "Castle",
                        Blocks.COBBLESTONE.defaultBlockState(),
                        Blocks.STONE_BRICKS.defaultBlockState(),
                        Blocks.CHISELED_STONE_BRICKS.defaultBlockState(),
                        Blocks.POLISHED_ANDESITE.defaultBlockState(),
                        Blocks.CRACKED_STONE_BRICKS.defaultBlockState(),
                        Blocks.IRON_BARS.defaultBlockState()
                );
            }

            if (normalized.contains("western") || normalized.contains("mansion") || normalized.contains("\u6d0b")) {
                return new StylePalette(
                        "Western",
                        Blocks.BRICKS.defaultBlockState(),
                        Blocks.SMOOTH_QUARTZ.defaultBlockState(),
                        Blocks.DARK_OAK_LOG.defaultBlockState(),
                        Blocks.DARK_OAK_PLANKS.defaultBlockState(),
                        Blocks.SPRUCE_PLANKS.defaultBlockState(),
                        Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState()
                );
            }

            if (normalized.contains("industrial") || normalized.contains("\u5de5\u696d")) {
                return new StylePalette(
                        "Industrial",
                        Blocks.DEEPSLATE_BRICKS.defaultBlockState(),
                        Blocks.GRAY_CONCRETE.defaultBlockState(),
                        Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState(),
                        Blocks.IRON_BLOCK.defaultBlockState(),
                        Blocks.COPPER_BLOCK.defaultBlockState(),
                        Blocks.BLACK_STAINED_GLASS.defaultBlockState()
                );
            }

            if (normalized.contains("glass") || normalized.contains("\u30ac\u30e9\u30b9")) {
                return new StylePalette(
                        "Glass",
                        Blocks.SMOOTH_STONE.defaultBlockState(),
                        Blocks.GLASS.defaultBlockState(),
                        Blocks.QUARTZ_BLOCK.defaultBlockState(),
                        Blocks.SMOOTH_QUARTZ.defaultBlockState(),
                        Blocks.SEA_LANTERN.defaultBlockState(),
                        Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState()
                );
            }

            return new StylePalette(
                    "Japanese",
                    Blocks.STONE_BRICKS.defaultBlockState(),
                    Blocks.WHITE_TERRACOTTA.defaultBlockState(),
                    Blocks.DARK_OAK_LOG.defaultBlockState(),
                    Blocks.SPRUCE_PLANKS.defaultBlockState(),
                    Blocks.DEEPSLATE_TILES.defaultBlockState(),
                    Blocks.BROWN_STAINED_GLASS.defaultBlockState()
            );
        }
    }
}
