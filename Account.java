package com.reallin;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Модель аккаунта Alt Manager.
 * OFFLINE — локальный профиль (ник + offline UUID). Не выдаёт себя за Microsoft.
 * MICROSOFT — профиль с access-token (если пользователь его вставил). Токен не хранится в открытом виде дольше необходимого.
 */
public final class Account {
    public enum Type { OFFLINE, MICROSOFT }

    public final String name;
    public final UUID uuid;
    public final Type type;
    /** Access token только для MICROSOFT; для OFFLINE — пустая строка. Не логируется. */
    final String accessToken;

    public Account(String name, UUID uuid, Type type, String accessToken) {
        this.name = name;
        this.uuid = uuid != null ? uuid : offlineUuid(name);
        this.type = type != null ? type : Type.OFFLINE;
        this.accessToken = accessToken != null ? accessToken : "";
    }

    public static Account offline(String name) {
        return new Account(name, offlineUuid(name), Type.OFFLINE, "");
    }

    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    public boolean isOffline() { return type == Type.OFFLINE; }
    public boolean isMicrosoft() { return type == Type.MICROSOFT; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Account a)) return false;
        return name.equalsIgnoreCase(a.name) && type == a.type;
    }

    @Override
    public int hashCode() {
        return name.toLowerCase().hashCode() * 31 + type.hashCode();
    }
}
