package net.iqcommunity.iconexporter;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class IconExporterClient implements ClientModInitializer {

    private static final int DEFAULT_SIZE = 64;
    private static final Vector4f TRANSPARENT = new Vector4f(0f, 0f, 0f, 0f);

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
        int size = session.size;
        int cols = Math.max(1, mainTarget.width / size);
        int rows = Math.max(1, mainTarget.height / size);
        int batchSize = cols * rows;

        int start = session.index;
        int end = Math.min(session.entries.size(), start + batchSize);
        List<ItemEntry> batch = session.entries.subList(start, end);

        int guiScale = Math.max(1, mc.getWindow().getGuiScale());
        int guiWidth = mc.getWindow().getGuiScaledWidth();
        int guiHeight = mc.getWindow().getGuiScaledHeight();
        float itemScale = (float) size / (16.0f * guiScale);

        RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                mainTarget.getColorTexture(),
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

        session.waitingForCapture = true;
        Screenshot.takeScreenshot(mainTarget, fullImage -> {
            try (NativeImage screen = fullImage) {
                for (int i = 0; i < batch.size(); i++) {
                    int col = i % cols;
                    int row = i / cols;
                    int srcX = col * size;
                    int srcY = row * size;
                    if (srcX + size > screen.getWidth() || srcY + size > screen.getHeight()) {
                        continue;
                    }
                    try (NativeImage cell = new NativeImage(size, size, false)) {
                        for (int y = 0; y < size; y++) {
                            for (int x = 0; x < size; x++) {
                                cell.setPixel(x, y, screen.getPixel(srcX + x, srcY + y));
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
        });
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
