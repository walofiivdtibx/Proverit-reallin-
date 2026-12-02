package com.reallin;

import com.reallin.mixin.MinecraftClientMixin;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.session.Session;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

/**
 * Хранение и переключение аккаунтов.
 * Файл: config/reallin/accounts.properties
 * Чувствительные токены хранятся Base64 (не открытый текст). Полный Microsoft OAuth
 * в клиенте без внешних библиотек и браузера не реализован — см. комментарии в AltManagerScreen.
 */
public final class AccountManager {
    private static final AccountManager INSTANCE = new AccountManager();
    public static AccountManager get() {
        if (INSTANCE.accounts.isEmpty() && MinecraftClient.getInstance() != null
                && MinecraftClient.getInstance().getSession() != null) {
            INSTANCE.ensureCurrent();
        }
        return INSTANCE;
    }

    private final List<Account> accounts = new ArrayList<>();
    private final Path file;
    private String activeName = "";

    private AccountManager() {
        Path runDir = MinecraftClient.getInstance() != null
                ? MinecraftClient.getInstance().runDirectory.toPath()
                : Path.of(".");
        Path cfg = runDir.resolve("config").resolve("reallin");
        file = cfg.resolve("accounts.properties");
        load();
        // Гарантируем, что текущая сессия есть в списке (если клиент уже готов)
        if (MinecraftClient.getInstance() != null && MinecraftClient.getInstance().getSession() != null) {
            ensureCurrent();
        }
    }

    public List<Account> list() {
        return Collections.unmodifiableList(accounts);
    }

    public String activeName() {
        return activeName;
    }

    public Account active() {
        for (Account a : accounts) {
            if (a.name.equalsIgnoreCase(activeName)) return a;
        }
        return accounts.isEmpty() ? null : accounts.get(0);
    }

    public boolean addOffline(String name) {
        if (!NicknameGenerator.isValid(name)) return false;
        for (Account a : accounts) {
            if (a.name.equalsIgnoreCase(name)) return false; // дубликат
        }
        accounts.add(Account.offline(name));
        save();
        return true;
    }

    public Account addRandom() {
        String name;
        int guard = 0;
        do {
            name = NicknameGenerator.generate();
            guard++;
        } while (exists(name) && guard < 40);
        if (exists(name)) return null;
        Account a = Account.offline(name);
        accounts.add(a);
        save();
        return a;
    }

    public boolean remove(String name) {
        boolean removed = accounts.removeIf(a -> a.name.equalsIgnoreCase(name));
        if (removed) {
            if (activeName.equalsIgnoreCase(name)) {
                // не оставляем пустой active — берём текущую сессию или первый
                Session s = MinecraftClient.getInstance().getSession();
                activeName = s != null ? s.getUsername() : (accounts.isEmpty() ? "" : accounts.get(0).name);
            }
            save();
        }
        return removed;
    }

    public boolean exists(String name) {
        for (Account a : accounts) if (a.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /**
     * Переключает на указанный offline-аккаунт.
     * Microsoft-токены поддерживаются только если они уже есть в Account (пользователь вставил).
     * Смена offline-ника НЕ является авторизацией Microsoft и не даёт доступ на лицензионные серверы.
     */
    public boolean switchTo(String name) {
        Account target = null;
        for (Account a : accounts) {
            if (a.name.equalsIgnoreCase(name)) { target = a; break; }
        }
        if (target == null) return false;

        MinecraftClient mc = MinecraftClient.getInstance();
        // Если мы в мире — выходим, чтобы сессия применилась корректно
        if (mc.world != null) {
            mc.world.disconnect();
            mc.disconnect();
        }

        Session session;
        if (target.isMicrosoft() && target.accessToken != null && !target.accessToken.isEmpty()) {
            session = new Session(
                    target.name,
                    target.uuid,
                    target.accessToken,
                    Optional.empty(),
                    Optional.empty(),
                    Session.AccountType.MSA
            );
        } else {
            // Offline / LEGACY
            session = new Session(
                    target.name,
                    target.uuid,
                    "",
                    Optional.empty(),
                    Optional.empty(),
                    Session.AccountType.LEGACY
            );
        }

        // Установка через Mixin
        ((MinecraftClientMixin) (Object) mc).reallin$setSession(session);
        activeName = target.name;
        save();
        return true;
    }

    private void ensureCurrent() {
        Session s = MinecraftClient.getInstance().getSession();
        if (s == null) return;
        String uname = s.getUsername();
        if (uname == null || uname.isEmpty()) return;
        activeName = uname;
        if (!exists(uname)) {
            // Определяем тип по AccountType сессии
            Session.AccountType at = s.getAccountType();
            Account.Type t = (at == Session.AccountType.MSA || at == Session.AccountType.MOJANG)
                    ? Account.Type.MICROSOFT : Account.Type.OFFLINE;
            String token = "";
            // токен текущей сессии не сохраняем в файл по умолчанию (безопасность)
            accounts.add(0, new Account(uname, s.getUuidOrNull() != null ? s.getUuidOrNull() : Account.offlineUuid(uname), t, token));
            save();
        }
    }

    public void load() {
        accounts.clear();
        if (!Files.exists(file)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException e) {
            return;
        }
        activeName = p.getProperty("active", "");
        int count = 0;
        try { count = Integer.parseInt(p.getProperty("count", "0")); } catch (NumberFormatException ignored) {}
        for (int i = 0; i < count; i++) {
            String name = p.getProperty("acc." + i + ".name");
            if (name == null || name.isEmpty()) continue;
            String typeStr = p.getProperty("acc." + i + ".type", "OFFLINE");
            Account.Type type = "MICROSOFT".equalsIgnoreCase(typeStr) ? Account.Type.MICROSOFT : Account.Type.OFFLINE;
            UUID uuid = null;
            String uuidStr = p.getProperty("acc." + i + ".uuid");
            if (uuidStr != null && !uuidStr.isEmpty()) {
                try { uuid = UUID.fromString(uuidStr); } catch (IllegalArgumentException ignored) {}
            }
            String tokenB64 = p.getProperty("acc." + i + ".token", "");
            String token = "";
            if (!tokenB64.isEmpty()) {
                try {
                    token = new String(Base64.getDecoder().decode(tokenB64));
                } catch (IllegalArgumentException ignored) {}
            }
            accounts.add(new Account(name, uuid, type, token));
        }
    }

    public void save() {
        Properties p = new Properties();
        p.setProperty("active", activeName != null ? activeName : "");
        p.setProperty("count", String.valueOf(accounts.size()));
        for (int i = 0; i < accounts.size(); i++) {
            Account a = accounts.get(i);
            p.setProperty("acc." + i + ".name", a.name);
            p.setProperty("acc." + i + ".type", a.type.name());
            p.setProperty("acc." + i + ".uuid", a.uuid.toString());
            // токен только Base64, и только если он есть
            if (a.accessToken != null && !a.accessToken.isEmpty()) {
                p.setProperty("acc." + i + ".token", Base64.getEncoder().encodeToString(a.accessToken.getBytes()));
            }
        }
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                p.store(out, "Reallin Alt Manager — offline profiles. Tokens are Base64-encoded.");
            }
        } catch (IOException ignored) {}
    }
}
