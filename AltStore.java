package com.reallin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Хранилище профилей: config/reallin_accounts.json (+ reallin_accounts.key для шифрования токенов).
 * Устойчивость: пустой файл = пустой список; битый файл переименовывается в *.broken-<время> и не теряется;
 * битая запись пропускается, остальные профили загружаются. Запись - асинхронная и атомарная.
 * Все методы вызываются из игрового потока.
 */
final class AltStore {
    static final int VERSION = 1;

    private final Path file;
    private final TokenVault vault;
    private final List<AltAccount> accounts = new ArrayList<>();
    private String msClientId = "";
    /** Сообщение о проблеме при последней загрузке (показывается в GUI), либо null. */
    private String loadWarning;

    AltStore(Path dir) {
        this.file = dir.resolve("reallin_accounts.json");
        this.vault = new TokenVault(dir.resolve("reallin_accounts.key"));
    }

    List<AltAccount> list() { return accounts; }
    String msClientId() { return msClientId; }
    String loadWarning() { return loadWarning; }
    Path file() { return file; }

    void setMsClientId(String id) { msClientId = id == null ? "" : id.trim(); save(); }

    // ---------------------------------------------------------------- загрузка

    void load() {
        AsyncIO.flush(); // не читаем файл, пока в очереди есть незавершённая запись
        accounts.clear();
        loadWarning = null;
        if (!Files.isRegularFile(file)) return;
        String text;
        try { text = Files.readString(file, StandardCharsets.UTF_8); }
        catch (IOException e) { loadWarning = "Не удалось прочитать файл аккаунтов"; return; }
        if (text.isBlank()) return;

        Map<String, Object> root;
        try { root = Json.obj(Json.parse(text)); }
        catch (Json.JsonException e) { root = null; }
        if (root == null) {
            quarantine();
            return;
        }
        msClientId = String.valueOf(root.getOrDefault("msClientId", "")).trim();
        if ("null".equals(msClientId)) msClientId = "";

        List<Object> arr = Json.arr(root.get("accounts"));
        if (arr == null) return;
        int skipped = 0;
        for (Object o : arr) {
            AltAccount a = parse(Json.obj(o));
            if (a == null || containsId(a.id) || (a.type == AltAccount.Type.OFFLINE && hasOffline(a.name))) { skipped++; continue; }
            accounts.add(a);
        }
        if (skipped > 0) loadWarning = "Пропущено повреждённых записей: " + skipped;
    }

    private AltAccount parse(Map<String, Object> m) {
        if (m == null) return null;
        try {
            String typeS = Json.str(m, "type"), name = Json.str(m, "name");
            if (typeS == null || name == null) return null;
            AltAccount.Type t = AltAccount.Type.valueOf(typeS);
            if (t == AltAccount.Type.LAUNCHER) return null;
            String id = Json.str(m, "id");
            if (id == null || id.isBlank()) id = UUID.randomUUID().toString();
            long created = Json.num(m, "created", System.currentTimeMillis());
            if (t == AltAccount.Type.OFFLINE) {
                if (AltAccount.validateName(name) != null) return null;
                return new AltAccount(id, t, name, AltAccount.offlineUuid(name), created);
            }
            String us = Json.str(m, "uuid");
            if (us == null || name.isBlank() || name.length() > 32) return null;
            AltAccount a = new AltAccount(id, t, name, UUID.fromString(us), created);
            String enc = Json.str(m, "refresh");
            a.refreshToken = vault.decrypt(enc);
            a.needsRelogin = a.refreshToken == null;
            return a;
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }

    private void quarantine() {
        Path bad = file.resolveSibling(file.getFileName() + ".broken-" + System.currentTimeMillis());
        try {
            Files.move(file, bad);
            loadWarning = "Файл аккаунтов повреждён, копия: " + bad.getFileName();
        } catch (IOException e) {
            loadWarning = "Файл аккаунтов повреждён";
        }
    }

    // ---------------------------------------------------------------- сохранение

    void save() { AsyncIO.write(file, serialize()); }

    String serialize() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", (long) VERSION);
        root.put("msClientId", msClientId);
        List<Object> arr = new ArrayList<>();
        for (AltAccount a : accounts) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id);
            m.put("type", a.type.name());
            m.put("name", a.name);
            m.put("uuid", a.uuid.toString());
            m.put("created", a.created);
            if (a.type == AltAccount.Type.MICROSOFT && a.refreshToken != null) {
                String enc = vault.encrypt(a.refreshToken);
                if (enc != null) m.put("refresh", enc); // не смогли зашифровать - токен не пишем вовсе
            }
            arr.add(m);
        }
        root.put("accounts", arr);
        return Json.write(root, true);
    }

    // ---------------------------------------------------------------- операции

    private boolean containsId(String id) {
        for (AltAccount a : accounts) if (a.id.equals(id)) return true;
        return false;
    }

    boolean hasOffline(String name) {
        String k = name.toLowerCase(java.util.Locale.ROOT);
        for (AltAccount a : accounts) if (a.type == AltAccount.Type.OFFLINE && a.key().equals(k)) return true;
        return false;
    }

    /** @return созданный аккаунт; бросает IllegalArgumentException с понятным текстом при ошибке. */
    AltAccount addOffline(String name) {
        String err = AltAccount.validateName(name);
        if (err != null) throw new IllegalArgumentException(err);
        if (hasOffline(name)) throw new IllegalArgumentException("Профиль с таким ником уже есть");
        AltAccount a = AltAccount.offline(name);
        accounts.add(a);
        save();
        return a;
    }

    /** Добавляет Microsoft-аккаунт или обновляет уже существующий (по UUID). */
    AltAccount upsertMicrosoft(String name, UUID uuid, String refreshToken) {
        for (AltAccount a : accounts) {
            if (a.type == AltAccount.Type.MICROSOFT && a.uuid.equals(uuid)) {
                a.name = name;
                a.refreshToken = refreshToken;
                a.needsRelogin = false;
                save();
                return a;
            }
        }
        AltAccount a = new AltAccount(UUID.randomUUID().toString(), AltAccount.Type.MICROSOFT, name, uuid, System.currentTimeMillis());
        a.refreshToken = refreshToken;
        accounts.add(a);
        save();
        return a;
    }

    boolean remove(AltAccount a) {
        boolean r = accounts.remove(a);
        if (r) {
            a.refreshToken = null; a.mcToken = null; // не держим токены удалённого аккаунта в памяти
            save();
        }
        return r;
    }
}
