package com.reallin;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** Один профиль Alt Manager. LAUNCHER - исходная сессия, с которой запущена игра (не хранится в файле). */
final class AltAccount {
    enum Type { OFFLINE, MICROSOFT, LAUNCHER }

    static final int MIN_LEN = 3, MAX_LEN = 16;

    final String id;
    final Type type;
    String name;
    UUID uuid;
    long created;

    // --- только Microsoft ---
    /** Refresh-токен: в памяти открытый, на диске - только зашифрованный (см. TokenVault). */
    String refreshToken;
    /** Токен Minecraft: только в памяти, на диск не пишется. */
    String mcToken;
    long mcTokenExpiry;
    /** Не удалось расшифровать/обновить токен - нужен повторный вход. */
    boolean needsRelogin;

    AltAccount(String id, Type type, String name, UUID uuid, long created) {
        this.id = id; this.type = type; this.name = name; this.uuid = uuid; this.created = created;
    }

    static AltAccount offline(String name) {
        return new AltAccount(UUID.randomUUID().toString(), Type.OFFLINE, name, offlineUuid(name), System.currentTimeMillis());
    }

    /** Тот же UUID, который ванильный сервер с online-mode=false выдаёт игроку с таким ником. */
    static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    boolean removable() { return type != Type.LAUNCHER; }

    /** @return текст ошибки или null, если ник допустим (правила Mojang: 3-16 символов, A-Za-z0-9_). */
    static String validateName(String n) {
        if (n == null || n.isEmpty()) return "Введите ник";
        if (n.length() < MIN_LEN) return "Минимум " + MIN_LEN + " символа";
        if (n.length() > MAX_LEN) return "Максимум " + MAX_LEN + " символов";
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return "Допустимы только A-Z, a-z, 0-9 и _";
        }
        return null;
    }

    String key() { return name.toLowerCase(Locale.ROOT); }
}
