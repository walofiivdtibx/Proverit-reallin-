package com.reallin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Файл reallin_alts.json. Не зависит от Minecraft. Чтение устойчиво к мусору: повреждённая запись
 * пропускается, остальные загружаются; нечитаемый файл целиком переименовывается в .corrupt-<время>
 * (данные не теряются, клиент стартует с пустым списком). Запись атомарная (tmp + move) и с .bak.
 */
final class AltStorage {
    static final class Data {
        final List<AltAccount> accounts = new ArrayList<>();
        String msClientId = "";
        int skipped;          // сколько записей пропущено как повреждённые
        boolean fileCorrupt;  // весь файл был нечитаем
    }

    private AltStorage() {}

    static Data read(Path file) {
        Data d = new Data();
        if (!Files.isRegularFile(file)) return d;
        String text;
        try { text = Files.readString(file, StandardCharsets.UTF_8); }
        catch (IOException e) { d.fileCorrupt = true; return d; }
        if (text.isBlank()) return d;
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(text);
            if (!el.isJsonObject()) throw new IllegalStateException("not an object");
            root = el.getAsJsonObject();
        } catch (Exception e) {
            d.fileCorrupt = true;
            quarantine(file);
            return d;
        }
        d.msClientId = str(root, "msClientId");
        JsonElement arr = root.get("accounts");
        if (arr == null || !arr.isJsonArray()) return d;
        Set<String> ids = new HashSet<>();
        for (JsonElement e : (JsonArray) arr) {
            try {
                JsonObject o = e.getAsJsonObject();
                AltAccount.Type type = AltAccount.Type.valueOf(str(o, "type"));
                String name = str(o, "name");
                if (name.isEmpty() || name.length() > 16) throw new IllegalArgumentException("bad name");
                String id = str(o, "id");
                if (id.isEmpty() || !ids.add(id)) id = UUID.randomUUID().toString();
                UUID uuid = o.has("uuid") ? UUID.fromString(str(o, "uuid")) : AltAccount.offlineUuid(name);
                String enc = type == AltAccount.Type.MICROSOFT ? str(o, "refresh") : null;
                if (type == AltAccount.Type.MICROSOFT && (enc == null || enc.isEmpty())) throw new IllegalArgumentException("no token");
                long created = o.has("created") ? o.get("created").getAsLong() : System.currentTimeMillis();
                d.accounts.add(new AltAccount(id, type, name, uuid, enc, created));
            } catch (Exception ex) {
                d.skipped++;
            }
        }
        return d;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    static String toJson(List<AltAccount> accounts, String msClientId) {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("msClientId", msClientId == null ? "" : msClientId);
        JsonArray arr = new JsonArray();
        for (AltAccount a : accounts) {
            JsonObject o = new JsonObject();
            o.addProperty("id", a.id);
            o.addProperty("type", a.type.name());
            o.addProperty("name", a.name);
            o.addProperty("uuid", a.uuid.toString());
            if (a.encRefresh != null) o.addProperty("refresh", a.encRefresh);
            o.addProperty("created", a.created);
            arr.add(o);
        }
        root.add("accounts", arr);
        return new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root);
    }

    /** Атомарная запись. Бросает IOException при неудаче (вызывающий сообщает пользователю). */
    static void write(Path file, String json) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        if (Files.isRegularFile(file)) {
            try { Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException ignored) {}
        }
        try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
    }

    private static void quarantine(Path file) {
        try { Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis()), StandardCopyOption.REPLACE_EXISTING); }
        catch (IOException ignored) {}
    }
}
