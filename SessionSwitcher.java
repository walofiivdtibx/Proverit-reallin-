package com.reallin;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Подмена игровой сессии (ник / UUID / токен) прямо в запущенном клиенте, без перезапуска и без миксинов.
 *
 * Minecraft хранит сессию в приватном final-поле MinecraftClient. Мы:
 *  - находим поле по ТИПУ (тип берём у живого mc.getSession()), а не по имени - работает и в dev (Yarn), и в
 *    релизе (intermediary), так же как это делает NoDelay;
 *  - создаём новый объект Session конструктором, подбирая аргументы по типам параметров;
 *  - проверяем результат (mc.getSession().getUsername()) и при несовпадении откатываем старую сессию.
 * Дополнительно (best effort) сбрасываем ключи подписи чата: они привязаны к старому аккаунту.
 * Нужно вызывать из главного потока клиента.
 */
final class SessionSwitcher {
    record Result(boolean ok, String message, List<String> warnings) {}

    private SessionSwitcher() {}

    static Result apply(String name, UUID uuid, String token, boolean microsoft) {
        MinecraftClient mc = MinecraftClient.getInstance();
        List<String> warns = new ArrayList<>();
        Object old;
        try { old = mc.getSession(); } catch (Throwable t) { return new Result(false, "Не удалось получить текущую сессию", warns); }
        if (old == null) return new Result(false, "Текущая сессия недоступна", warns);

        Field field = null;
        for (Field f : MinecraftClient.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == old.getClass()) { field = f; break; }
        }
        if (field == null) return new Result(false, "Поле сессии в MinecraftClient не найдено (другая версия игры?)", warns);

        Object fresh;
        try { fresh = build(old.getClass(), name, uuid, token, microsoft); }
        catch (ReflectiveOperationException | RuntimeException e) {
            return new Result(false, "Не удалось создать сессию: " + e.getMessage(), warns);
        }

        try {
            field.setAccessible(true);
            field.set(mc, fresh);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new Result(false, "Не удалось записать сессию: " + e, warns);
        }

        var now = mc.getSession();
        if (now == null || !name.equals(now.getUsername())) {
            try { field.set(mc, old); } catch (ReflectiveOperationException | RuntimeException ignored) {}
            return new Result(false, "Проверка сессии не прошла, изменения отменены", warns);
        }

        String w = resetProfileKeys(mc);
        if (w != null) warns.add(w);
        return new Result(true, "Сессия: " + name, warns);
    }

    /** Имя текущей сессии или "" (без исключений). */
    static String currentName() {
        try { var s = MinecraftClient.getInstance().getSession(); return s == null ? "" : s.getUsername(); }
        catch (Throwable t) { return ""; }
    }

    // ------------------------------------------------------------------ конструктор Session

    private static Object build(Class<?> cls, String name, UUID uuid, String token, boolean msa) throws ReflectiveOperationException {
        ReflectiveOperationException last = null;
        Constructor<?>[] ctors = cls.getDeclaredConstructors();
        java.util.Arrays.sort(ctors, (a, b) -> b.getParameterCount() - a.getParameterCount());
        for (Constructor<?> c : ctors) {
            Class<?>[] pt = c.getParameterTypes();
            Object[] args = new Object[pt.length];
            int strings = 0;
            boolean ok = true;
            for (int i = 0; i < pt.length && ok; i++) {
                Class<?> t = pt[i];
                if (t == String.class) {
                    // порядок строк в сессии: имя, (uuid-строка в старых версиях), токен
                    args[i] = strings == 0 ? name : token;
                    strings++;
                } else if (t == UUID.class) args[i] = uuid;
                else if (t == Optional.class) args[i] = Optional.empty();
                else if (t.isEnum()) args[i] = accountType(t, msa);
                else ok = false;
            }
            if (!ok || strings != 2) continue;
            try { c.setAccessible(true); return c.newInstance(args); }
            catch (ReflectiveOperationException e) { last = e; }
        }
        if (last != null) throw last;
        throw new NoSuchMethodException("подходящий конструктор Session не найден");
    }

    /** MSA для лицензионного, LEGACY для offline; имена констант не обфусцируются, но на всякий случай есть запасной вариант. */
    private static Object accountType(Class<?> e, boolean msa) {
        Object[] all = e.getEnumConstants();
        String want = msa ? "MSA" : "LEGACY";
        for (Object o : all) if (((Enum<?>) o).name().equalsIgnoreCase(want)) return o;
        return msa ? all[all.length - 1] : all[0];
    }

    // ------------------------------------------------------------------ ключи подписи чата

    /** @return текст предупреждения или null, если всё удалось. */
    private static String resetProfileKeys(MinecraftClient mc) {
        try {
            String cn = FabricLoader.getInstance().getMappingResolver().mapClassName("named", "net.minecraft.client.session.ProfileKeys");
            Class<?> pk = Class.forName(cn);
            Field target = null;
            for (Field f : MinecraftClient.class.getDeclaredFields())
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == pk) { target = f; break; }
            Object missing = null;
            for (Field f : pk.getDeclaredFields())
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == pk) { f.setAccessible(true); missing = f.get(null); break; }
            if (target == null || missing == null) return "Ключи подписи чата не сброшены (поле не найдено)";
            target.setAccessible(true);
            target.set(mc, missing);
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return "Ключи подписи чата не сброшены - на серверах с обязательной подписью чат может не работать";
        }
    }
}
