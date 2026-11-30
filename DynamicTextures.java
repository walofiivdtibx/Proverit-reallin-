package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Декодирует Base64-картинки из Assets в текстуры Minecraft один раз (при первом обращении)
 * и дальше просто отдаёт закэшированный Identifier. Используется вместо файлов в resources,
 * поэтому у GUI-картинок (портрет, иконки колонок) не может быть ошибки пути/регистрации.
 */
final class DynamicTextures {
    private DynamicTextures() {}

    private static final Map<String, Identifier> IDS = new HashMap<>();
    private static final Map<String, int[]> SIZES = new HashMap<>(); // {width, height}

    /** @return Identifier текстуры, или null, если Base64 оказался битым (картинка просто не рисуется). */
    static Identifier get(String key, String base64) {
        Identifier cached = IDS.get(key);
        if (cached != null) return cached;
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            NativeImage img = NativeImage.read(new ByteArrayInputStream(bytes));
            NativeImageBackedTexture tex = new NativeImageBackedTexture(img);
            Identifier id = Identifier.of("reallin", "dynamic/reallin_" + key);
            MinecraftClient.getInstance().getTextureManager().registerTexture(id, tex);
            SIZES.put(key, new int[] { img.getWidth(), img.getHeight() });
            IDS.put(key, id);
            return id;
        } catch (Exception e) {
            return null;
        }
    }

    static int width(String key, int fallback) { int[] s = SIZES.get(key); return s == null ? fallback : s[0]; }
    static int height(String key, int fallback) { int[] s = SIZES.get(key); return s == null ? fallback : s[1]; }
}
