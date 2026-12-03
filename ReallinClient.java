package com.reallin;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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

        // Alt Manager: загрузка списка в фоне + кнопка в главном меню
        AltManager.INSTANCE.init();
        AltMenuHook.register();
        // выход с сервера: модули отпускают сущности мира (иначе целый мир висит в памяти до следующей цели)
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> modules.onDisconnect());
        // закрытие игры: дописать отложенные записи конфигов (запись идёт в фоновом потоке)
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> { modules.flush(); AltManager.INSTANCE.shutdown(); });
    }

    private void renderHud(DrawContext c, net.minecraft.client.render.RenderTickCounter tickCounter) {
        HudOverlay.render(c, tickCounter);
    }
}
