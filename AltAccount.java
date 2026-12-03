package com.reallin;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Сохранённый аккаунт. OFFLINE - просто ник; MICROSOFT - лицензионный аккаунт (хранится только зашифрованный refresh-токен). */
public final class AltAccount {
    public enum Type { OFFLINE, MICROSOFT }

    public final String id;          // внутренний уникальный id записи
    public final Type type;
    public final String name;
    public final UUID uuid;
    /** Зашифрованный refresh-токен (только MICROSOFT), формат см. AltCrypto. */
    public final String encRefresh;
    public final long created;

    public AltAccount(String id, Type type, String name, UUID uuid, String encRefresh, long created) {
        this.id = id; this.type = type; this.name = name; this.uuid = uuid; this.encRefresh = encRefresh; this.created = created;
    }

    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    public static AltAccount offline(String name) {
        return new AltAccount(UUID.randomUUID().toString(), Type.OFFLINE, name, offlineUuid(name), null, System.currentTimeMillis());
    }

    public AltAccount withRefresh(String newEnc) {
        return new AltAccount(id, type, name, uuid, newEnc, created);
    }

    public AltAccount withProfile(String newName, UUID newUuid, String newEnc) {
        return new AltAccount(id, type, newName, newUuid, newEnc, created);
    }
}
