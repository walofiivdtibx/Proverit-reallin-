package com.reallin;

import com.mojang.authlib.GameProfile;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.Proxy;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Подмена игровой сессии (ник, UUID, токен) без перезапуска. Миксинов в клиенте нет, поэтому, как и в NoDelay,
 * используется рефлексия, но поля и конструкторы ищутся ПО ТИПУ, а не по имени: так работает и в среде
 * разработки (Yarn), и в обычной сборке (intermediary).
 *
 * Что меняется: MinecraftClient.session (обязательно), profileKeys (ключи подписи чата привязаны к UUID
 * аккаунта - со старыми ключами сервер кикнет за "invalid public key signature") и gameProfileFuture
 * (профиль хозяина одиночного мира). Два последних - по возможности; если не вышло, возвращается предупреждение.
 * Вызывать только из главного потока.
 */
final class SessionSwitcher {
    private SessionSwitcher() {}

    static final class SwitchException extends Exception {
        SwitchException(String m) { super(m); }
    }

    private static boolean captured;
    private static Field sessionField, keysField, profileField;
    private static Object origSession, origKeys, origProfile, keysMissing;
    private static Constructor<?> sessionCtor;
    private static Class<?> accountTypeClass;

    private static MinecraftClient mc() { return MinecraftClient.getInstance(); }

    // ---------------------------------------------------------------- чтение текущей сессии

    static String currentName() {
        try { return mc().getSession().getUsername(); } catch (Throwable t) { return "?"; }
    }

    static UUID currentUuid() {
        try { return mc().getSession().getUuidOrNull(); } catch (Throwable t) { return null; }
    }

    // ---------------------------------------------------------------- подготовка

    /** Запоминает исходную сессию лаунчера и находит нужные поля. Безопасно вызывать много раз. */
    static void capture() {
        if (captured) return;
        captured = true;
        MinecraftClient m = mc();
        if (m == null) return;
        try {
            origSession = m.getSession();
            Class<?> sc = origSession.getClass();
            sessionField = fieldOfType(MinecraftClient.class, sc);
            for (Constructor<?> c : sc.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length >= 3 && p[0] == String.class && p[1] == UUID.class && p[2] == String.class) {
                    c.setAccessible(true);
                    sessionCtor = c;
                    for (Class<?> t : p) if (t.isEnum()) accountTypeClass = t;
                    break;
                }
            }
        } catch (Throwable ignored) {}

        try {
            origKeys = m.getProfileKeys();
            if (origKeys != null) {
                for (Field f : MinecraftClient.class.getDeclaredFields()) {
                    Class<?> t = f.getType();
                    if (!Modifier.isStatic(f.getModifiers()) && t.isInterface() && t != Object.class && t.isInstance(origKeys)) {
                        f.setAccessible(true);
                        keysField = f;
                        for (Field sf : t.getDeclaredFields()) {
                            if (Modifier.isStatic(sf.getModifiers()) && sf.getType() == t) { sf.setAccessible(true); keysMissing = sf.get(null); break; }
                        }
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            for (Field f : MinecraftClient.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != CompletableFuture.class) continue;
                Type g = f.getGenericType();
                if (g instanceof ParameterizedType pt && pt.getActualTypeArguments().length == 1
                        && pt.getActualTypeArguments()[0].getTypeName().endsWith("ProfileResult")) {
                    f.setAccessible(true);
                    profileField = f;
                    origProfile = f.get(m);
                    break;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Field fieldOfType(Class<?> owner, Class<?> type) {
        for (Field f : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) { f.setAccessible(true); return f; }
        }
        return null;
    }

    // ---------------------------------------------------------------- применение

    /** Возвращает исходную сессию лаунчера целиком (сессия + ключи + профиль). */
    static String restoreLauncher() throws SwitchException {
        capture();
        if (sessionField == null || origSession == null) throw new SwitchException("Эта версия Minecraft не поддерживает смену сессии");
        try {
            sessionField.set(mc(), origSession);
            if (keysField != null && origKeys != null) keysField.set(mc(), origKeys);
            if (profileField != null && origProfile != null) profileField.set(mc(), origProfile);
            return null;
        } catch (Throwable t) {
            throw new SwitchException("Не удалось восстановить сессию лаунчера: " + t.getClass().getSimpleName());
        }
    }

    /** @return предупреждение (что не удалось обновить, но ник сменился) либо null. */
    static String apply(AltAccount a) throws SwitchException {
        capture();
        if (sessionField == null || sessionCtor == null) throw new SwitchException("Эта версия Minecraft не поддерживает смену сессии");
        boolean ms = a.type == AltAccount.Type.MICROSOFT;
        if (ms && (a.mcToken == null || a.mcToken.isEmpty())) throw new SwitchException("Нет токена Minecraft - войдите заново");

        Object session;
        try {
            session = newSession(a.name, a.uuid, ms ? a.mcToken : "0", ms);
            sessionField.set(mc(), session);
        } catch (Throwable t) {
            throw new SwitchException("Не удалось применить сессию: " + t.getClass().getSimpleName());
        }

        StringBuilder warn = new StringBuilder();
        // ключи подписи чата: у offline - нет, у Microsoft - пробуем создать настоящие
        try {
            if (keysField != null) {
                Object keys = ms ? createKeys(session, a.mcToken) : null;
                if (keys == null) keys = keysMissing;
                if (keys != null) keysField.set(mc(), keys);
                if (ms && keys == keysMissing) warn.append("подпись чата недоступна до перезапуска");
            }
        } catch (Throwable t) { warn.append("ключи чата не обновлены"); }
        try {
            if (profileField != null) profileField.set(mc(), CompletableFuture.completedFuture(newProfileResult(a)));
        } catch (Throwable t) { if (warn.length() > 0) warn.append(", "); warn.append("профиль одиночной игры не обновлён"); }
        return warn.length() == 0 ? null : warn.toString();
    }

    private static Object newSession(String name, UUID uuid, String token, boolean ms) throws Exception {
        Class<?>[] p = sessionCtor.getParameterTypes();
        Object[] args = new Object[p.length];
        args[0] = name; args[1] = uuid; args[2] = token;
        for (int i = 3; i < p.length; i++) {
            if (p[i] == Optional.class) args[i] = Optional.empty();
            else if (p[i].isEnum()) args[i] = pickAccountType(p[i], ms);
            else if (p[i] == String.class) args[i] = "";
            else throw new SwitchException("Неожиданный конструктор Session");
        }
        return sessionCtor.newInstance(args);
    }

    private static Object pickAccountType(Class<?> e, boolean ms) {
        Object[] all = e.getEnumConstants();
        String want = ms ? "MSA" : "LEGACY";
        for (Object o : all) if (((Enum<?>) o).name().equals(want)) return o;
        return all[0];
    }

    /** ProfileKeys.create(UserApiService, Session, Path) - найден по сигнатуре; null, если не получилось. */
    private static Object createKeys(Object session, String mcToken) {
        try {
            Class<?> kt = keysField.getType();
            Method create = null;
            for (Method m : kt.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (Modifier.isStatic(m.getModifiers()) && p.length == 3 && p[0].getName().endsWith("UserApiService")
                        && p[1] == session.getClass() && p[2] == Path.class && kt.isAssignableFrom(m.getReturnType())) { create = m; break; }
            }
            if (create == null) return null;
            Class<?> ys = Class.forName("com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService");
            Object service = ys.getConstructor(Proxy.class).newInstance(Proxy.NO_PROXY);
            Object api = ys.getMethod("createUserApiService", String.class).invoke(service, mcToken);
            create.setAccessible(true);
            return create.invoke(null, api, session, FabricLoader.getInstance().getGameDir());
        } catch (Throwable t) {
            return null;
        }
    }

    /** ProfileResult(GameProfile[, Set]) - тип authlib, имя стабильно; при неудаче null (ваниль берёт профиль из сессии). */
    private static Object newProfileResult(AltAccount a) {
        try {
            Class<?> pr = Class.forName("com.mojang.authlib.yggdrasil.ProfileResult");
            GameProfile gp = new GameProfile(a.uuid, a.name);
            for (Constructor<?> c : pr.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 1 && p[0] == GameProfile.class) { c.setAccessible(true); return c.newInstance(gp); }
                if (p.length == 2 && p[0] == GameProfile.class && p[1] == Set.class) { c.setAccessible(true); return c.newInstance(gp, Set.of()); }
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
