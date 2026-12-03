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
        AltManager.init();
        ClientTickEvents.END_CLIENT_TICK.register(modules::onTick);
        WorldRenderEvents.START.register(ctx -> modules.onFrame());
        // true = это наша команда: сообщение отменяется и на сервер не уходит
        ClientSendMessageEvents.ALLOW_CHAT.register(msg -> !CommandManager.handle(msg));
        HudRenderCallback.EVENT.register(this::renderHud);
    }

    private void renderHud(DrawContext c, net.minecraft.client.render.RenderTickCounter tickCounter) {
        HudOverlay.render(c, tickCounter);
    }
}
