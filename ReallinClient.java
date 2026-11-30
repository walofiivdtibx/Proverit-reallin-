package com.reallin;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

public class ReallinClient implements ClientModInitializer {
    public static final String NAME = "Reallin Client";
    public static ModuleManager modules;

    // простой самодостаточный счётчик FPS для Watermark (без непроверенных API Minecraft)
    private int frameCount, fps;
    private long lastFpsMs;

    @Override
    public void onInitializeClient() {
        modules = new ModuleManager();
        modules.load();
        ClientTickEvents.END_CLIENT_TICK.register(modules::onTick);
        WorldRenderEvents.START.register(ctx -> modules.onFrame());
        // true = это наша команда: сообщение отменяется и на сервер не уходит
        ClientSendMessageEvents.ALLOW_CHAT.register(msg -> !CommandManager.handle(msg));
        HudRenderCallback.EVENT.register(this::renderHud);
    }

    private void renderHud(DrawContext c, net.minecraft.client.render.RenderTickCounter tickCounter) {
        long now = System.currentTimeMillis();
        frameCount++;
        if (now - lastFpsMs >= 1000) { fps = frameCount; frameCount = 0; lastFpsMs = now; }

        Watermark w = modules.watermark;
        if (!w.isEnabled()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden) return;

        String text = NAME + (w.showFps() ? "  " + fps + " fps" : "");
        int tw = mc.textRenderer.getWidth(text);
        int pad = 4;
        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        int x, y;
        switch (w.positionName()) {
            case "Top Right" -> { x = sw - tw - pad; y = pad; }
            case "Bottom Left" -> { x = pad; y = sh - 12; }
            case "Bottom Right" -> { x = sw - tw - pad; y = sh - 12; }
            default -> { x = pad; y = pad; } // "Top Left"
        }
        c.drawText(mc.textRenderer, text, x, y, w.textColor(), true);
    }
}
