package com.reallin.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.session.Session;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Позволяет заменить Session в runtime (для offline Alt Manager).
 * Поле session в MinecraftClient — private final, поэтому @Mutable + @Shadow.
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {

    @Shadow @Final @Mutable
    private Session session;

    @Unique
    public static void setSession(MinecraftClient client, Session newSession) {
        if (client == null || newSession == null) return;
        ((MinecraftClientMixin) (Object) client).session = newSession;
    }
}
