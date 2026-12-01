package net.iqcommunity.iconexporter;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Vector4f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class IconExporterClient implements ClientModInitializer {

    private static final int DEFAULT_SIZE = 64;
    private static final Vector4f TRANSPARENT = new Vector4f(0f, 0f, 0f, 0f);
    private static final int BUFFER_USAGE_READ_COPY = 9; // GpuBuffer.USAGE_MAP_READ | USAGE_COPY_DST

    private static ExportSession activeSession;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("exporticons")
                        .executes(ctx -> {
                            startExport(DEFAULT_SIZE);
                            return 1;
                        })
                        .then(ClientCommands.argument("size", IntegerArgumentType.integer(16, 256))
                                .executes(ctx -> {
                                    int size = IntegerArgumentType.getInteger(ctx, "size");
                                    startExport(size);
                                    return 1;
                                }))));

        ClientTickEvents.END_CLIENT_TICK.register(IconExporterClient::tickExport);
    }

    private static void startExport(int size) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (activeSession != null) {
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal("An icon export is already in progress."));
                }
                return;
            }
            Path exportsDir = mc.gameDirectory.toPath().resolve("exports");
            Path zipPath = exportsDir.resolve("mc_icons.zip");
            try {
                Files.createDirectories(exportsDir);
                List<ItemEntry> entries = new ArrayList<>();
                for (Item item : BuiltInRegistries.ITEM) {
                    if (item == Items.AIR) {
                        continue;
                    }
                    Identifier id = BuiltInRegistries.ITEM.getKey(item);
                    if ("minecraft".equals(id.getNamespace())) {
                        entries.add(new ItemEntry(id.getPath(), new ItemStack(item)));
                    }
                }
                ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath));
                activeSession = new ExportSession(size, zipPath, entries, zos);
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal(
                            "Exporting " + entries.size() + " icons (" + size + "x" + size + ")..."
                    ));
                }
            } catch (Exception ex) {
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal("Icon export failed: " + ex.getMessage()));
                }
                ex.printStackTrace();
            }
        });
    }

    private static void tickExport(Minecraft mc) {
        ExportSession session = activeSession;
        if (session == null || session.waitingForCapture) {
            return;
        }

        if (session.index >= session.entries.size()) {
            finishSession(mc, session, null);
            return;
        }

        RenderTarget mainTarget = mc.gameRenderer.mainRenderTarget();
        GpuTexture colorTexture = mainTarget.getColorTexture();
        if (colorTexture == null) {
            return;
        }

        int width = mainTarget.width;
        int height = mainTarget.height;
        int size = session.size;
        int cols = Math.max(1, width / size);
        int rows = Math.max(1, height / size);
        int batchSize = cols * rows;

        int start = session.index;
        int end = Math.min(session.entries.size(), start + batchSize);
        List<ItemEntry> batch = session.entries.subList(start, end);

        int guiScale = Math.max(1, mc.getWindow().getGuiScale());
        int guiWidth = mc.getWindow().getGuiScaledWidth();
        int guiHeight = mc.getWindow().getGuiScaledHeight();
        float itemScale = (float) size / (16.0f * guiScale);

        RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                colorTexture,
                TRANSPARENT,
                mainTarget.getDepthTexture(),
                1.0
        );

        GuiRenderState renderState = new GuiRenderState();
        GuiGraphicsExtractor graphics = new GuiGraphicsExtractor(mc, renderState, guiWidth, guiHeight);
        graphics.pose().pushMatrix();
        graphics.pose().scale(itemScale, itemScale);
        for (int i = 0; i < batch.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            graphics.item(batch.get(i).stack(), col * 16, row * 16);
        }
        graphics.pose().popMatrix();

        try (GuiRenderer guiRenderer = new GuiRenderer(
                renderState,
                mc.gameRenderer.featureRenderDispatcher(),
                List.of()
        )) {
            guiRenderer.render();
            guiRenderer.endFrame();
        }

        int blockSize = colorTexture.getFormat().blockSize();
        long byteSize = (long) width * height * blockSize;
        GpuBuffer gpuBuffer = RenderSystem.getDevice().createBuffer(
                () -> "IconExporterReadback",
                BUFFER_USAGE_READ_COPY,
                byteSize
        );

        session.waitingForCapture = true;
        RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(
                colorTexture,
                gpuBuffer,
                0L,
                () -> {
                    try (gpuBuffer; GpuBufferSlice.MappedView mapped = gpuBuffer.map(true, false)) {
                        ByteBuffer data = mapped.data();
                        for (int i = 0; i < batch.size(); i++) {
                            int col = i % cols;
                            int row = i / cols;
                            int baseX = col * size;
                            int baseY = row * size;
                            if (baseX + size > width || baseY + size > height) {
                                continue;
                            }
                            try (NativeImage cell = new NativeImage(size, size, false)) {
                                for (int y = 0; y < size; y++) {
                                    int flippedY = height - 1 - (baseY + y);
                                    for (int x = 0; x < size; x++) {
                                        int offset = ((baseX + x) + flippedY * width) * blockSize;
                                        int abgr = data.getInt(offset);
                                        cell.setPixelABGR(x, y, abgr);
                                    }
                                }
                                Path tmp = Files.createTempFile("mc_icon_", ".png");
                                try {
                                    cell.writeToFile(tmp);
                                    session.zos.putNextEntry(new ZipEntry("item/" + batch.get(i).name() + ".png"));
                                    session.zos.write(Files.readAllBytes(tmp));
                                    session.zos.closeEntry();
                                    session.exported++;
                                } finally {
                                    Files.deleteIfExists(tmp);
                                }
                            }
                        }
                        session.index = end;
                        session.waitingForCapture = false;
                    } catch (Exception ex) {
                        mc.execute(() -> finishSession(mc, session, ex));
                    }
                },
                0
        );
    }

    private static void finishSession(Minecraft mc, ExportSession session, Exception error) {
        if (activeSession != session) {
            return;
        }
        activeSession = null;
        try {
            session.zos.close();
        } catch (IOException ignored) {
        }
        if (mc.player != null) {
            if (error != null) {
                mc.player.sendSystemMessage(Component.literal("Icon export failed: " + error.getMessage()));
            } else {
                mc.player.sendSystemMessage(Component.literal(
                        "Exported " + session.exported + " icons (" + session.size + "x" + session.size + ") to " + session.zipPath
                ));
            }
        }
    }

    private static final class ExportSession {
        final int size;
        final Path zipPath;
        final List<ItemEntry> entries;
        final ZipOutputStream zos;
        int index = 0;
        int exported = 0;
        volatile boolean waitingForCapture = false;

        ExportSession(int size, Path zipPath, List<ItemEntry> entries, ZipOutputStream zos) {
            this.size = size;
            this.zipPath = zipPath;
            this.entries = entries;
            this.zos = zos;
        }
    }

    private record ItemEntry(String name, ItemStack stack) {}
}
