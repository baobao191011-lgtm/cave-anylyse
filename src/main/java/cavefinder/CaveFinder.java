package cavefinder;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

public class CaveFinder implements ClientModInitializer {
    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("cavefinder", "main"));
    // Chỉnh ngưỡng ở đây
    static final int MIN_SCORE = 50;
    static final int CHUNKS_PER_TICK = 2;
    static final int MAX_Y = 60;

    private final ArrayDeque<ChunkPos> queue = new ArrayDeque<>();
    private final Map<ChunkPos, Integer> marked = new HashMap<>();
    private ClientLevel lastLevel;
    private boolean enabled = true;

    @Override
    public void onInitializeClient() {
        KeyMapping toggle = key("Bật/tắt CaveFinder", InputConstants.KEY_O);
        KeyMapping clear = key("Xoá đánh dấu", InputConstants.KEY_P);

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> queue.add(chunk.getPos()));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (toggle.consumeClick()) {
                enabled = !enabled;
                say(mc, "CaveFinder: " + (enabled ? "BẬT" : "TẮT"));
            }
            while (clear.consumeClick()) marked.clear();
            if (mc.level != lastLevel) {          // đổi dimension / vào lại server
                marked.clear();
                lastLevel = mc.level;
            }
            if (mc.level == null) { queue.clear(); return; }
            for (int i = 0; i < CHUNKS_PER_TICK && !queue.isEmpty(); i++) {
                ChunkPos pos = queue.poll();
                LevelChunk chunk = mc.level.getChunkSource().getChunkNow(pos.x, pos.z);
                if (enabled && chunk != null) analyze(mc, chunk);
            }
            if (enabled) draw(mc);
        });

    }

    // Gizmo của 1.21.11: vẽ xuyên tường, gửi lại mỗi tick
    private void draw(Minecraft mc) {
        try (var ignored = mc.collectPerTickGizmos()) {
            marked.forEach((p, score) -> {
                GizmoStyle style = GizmoStyle.stroke(score >= 100 ? 0xFFFF0000 : 0xFFFFCC00, 2f);
                Gizmos.cuboid(new AABB(p.getMinBlockX(), -64, p.getMinBlockZ(),
                        p.getMaxBlockX() + 1, MAX_Y, p.getMaxBlockZ() + 1), style).setAlwaysOnTop();
                Gizmos.cuboid(new AABB(p.getMiddleBlockX(), MAX_Y, p.getMiddleBlockZ(),
                        p.getMiddleBlockX() + 1, 320, p.getMiddleBlockZ() + 1), style).setAlwaysOnTop();
            });
        }
    }

    private void analyze(Minecraft mc, LevelChunk chunk) {
        int buds = 0, clusters = 0, rotated = 0, storage = 0;
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            int baseY = (chunk.getMinSectionY() + i) * 16;
            LevelChunkSection s = sections[i];
            if (baseY > MAX_Y || s.hasOnlyAir() || !s.maybeHas(CaveFinder::interesting)) continue;
            for (int x = 0; x < 16; x++)
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++) {
                        BlockState st = s.getBlockState(x, y, z);
                        if (!interesting(st)) continue;
                        if (st.is(Blocks.AMETHYST_CLUSTER)) clusters++;
                        else if (isBud(st)) buds++;
                        else if (st.is(Blocks.DEEPSLATE)) rotated++;
                        else storage++;
                    }
        }

        int score = 0;
        List<String> why = new ArrayList<>();
        // Geode mới sinh có đủ mọi cỡ mầm; load càng lâu thì tỉ lệ cluster lớn càng cao
        int total = buds + clusters;
        if (total >= 12 && clusters * 100 / total >= 60) {
            score += 60;
            why.add("amethyst " + clusters + "/" + total);
        }
        if (rotated > 0) { score += 50 + Math.min(rotated, 50); why.add("deepslate xoay " + rotated); }
        if (storage > 0) { score += 40 + Math.min(storage * 10, 80); why.add("đồ chứa " + storage); }

        ChunkPos p = chunk.getPos();
        if (score < MIN_SCORE || marked.put(p, score) != null) return;

        String line = "X=" + p.getMiddleBlockX() + " Z=" + p.getMiddleBlockZ()
                + " điểm=" + score + " " + why;
        say(mc, "[CaveFinder] " + line);
        try {
            Path file = FabricLoader.getInstance().getGameDir().resolve("cavefinder.txt");
            Files.writeString(file, mc.level.dimension().identifier() + " " + line + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            say(mc, "Không ghi được cavefinder.txt: " + e.getMessage());
        }
    }

    private static boolean isBud(BlockState s) {
        return s.is(Blocks.SMALL_AMETHYST_BUD) || s.is(Blocks.MEDIUM_AMETHYST_BUD)
                || s.is(Blocks.LARGE_AMETHYST_BUD);
    }

    private static boolean interesting(BlockState s) {
        if (s.is(Blocks.DEEPSLATE)) return s.getValue(RotatedPillarBlock.AXIS).isHorizontal();
        return s.is(Blocks.AMETHYST_CLUSTER) || isBud(s) || s.is(Blocks.ENDER_CHEST)
                || s.getBlock() instanceof ShulkerBoxBlock;
    }

    private static KeyMapping key(String name, int code) {
        return KeyBindingHelper.registerKeyBinding(new KeyMapping(name, code, CATEGORY));
    }

    private static void say(Minecraft mc, String msg) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(msg), false);
    }
}
