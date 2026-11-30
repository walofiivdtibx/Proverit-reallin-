package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class CommandManager {
    private static final Map<Integer, String> NAMES = new HashMap<>();
    private static final Map<String, String> ALIAS = Map.of(
            "RSHIFT", "RIGHT_SHIFT", "LSHIFT", "LEFT_SHIFT",
            "RCTRL", "RIGHT_CONTROL", "LCTRL", "LEFT_CONTROL",
            "RALT", "RIGHT_ALT", "LALT", "LEFT_ALT", "ESC", "ESCAPE");

    static {
        for (Field f : GLFW.class.getFields()) {
            if (f.getName().startsWith("GLFW_KEY_")) {
                try { NAMES.putIfAbsent(f.getInt(null), f.getName().substring(9)); }
                catch (IllegalAccessException ignored) {}
            }
        }
    }

    public static String keyName(int key) { return key <= 0 ? "NONE" : NAMES.getOrDefault(key, "?"); }

    /** -1 = NONE, -2 = неизвестная клавиша. */
    public static int parseKey(String s) {
        s = s.toUpperCase(Locale.ROOT);
        if (s.equals("NONE") || s.equals("CLEAR")) return -1;
        s = ALIAS.getOrDefault(s, s);
        try { return GLFW.class.getField("GLFW_KEY_" + s).getInt(null); }
        catch (ReflectiveOperationException e) { return -2; }
    }

    private static String norm(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

    private static void m(String s) { ModuleManager.msg(s); }

    /** @return true, если это наша команда (в чат/на сервер не уходит). */
    public static boolean handle(String raw) {
        if (raw.length() < 2 || raw.charAt(0) != '.' || !Character.isLetter(raw.charAt(1))) return false;
        String[] a = raw.substring(1).trim().split("\\s+");
        ModuleManager mm = ReallinClient.modules;

        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "help" -> {
                m(".gui | .guibind <KEY> | .guidel [KEY]");
                m(".bind <module> <KEY> | .unbind <module> | .toggle <module> | .binds");
                m(".set <module> <setting> <value> | .reset [module]");
            }
            case "gui" -> mm.pendingGui = true; // откроется после закрытия чата

            case "guibind" -> {
                if (a.length < 2) { m("Использование: .guibind <KEY>"); return true; }
                int k = parseKey(a[1]);
                if (k <= 0) { m("Неизвестная клавиша: " + a[1]); return true; }
                if (mm.guiKeys().contains(k)) { m(keyName(k) + " уже назначена на GUI"); return true; }
                Module c = mm.findByKey(k);
                if (c != null) m("§eВнимание: " + keyName(k) + " также используется модулем " + c.name);
                mm.guiKeys().add(k); mm.syncGui(); mm.save();
                m("GUI бинд добавлен: " + keyName(k));
            }
            case "guidel" -> {
                if (a.length < 2) {
                    if (mm.guiKeys().isEmpty()) { m("GUI биндов нет. Откроет только .gui"); return true; }
                    m("GUI бинды (нажми, чтобы удалить):");
                    for (int k : mm.guiKeys()) {
                        String n = keyName(k);
                        ModuleManager.msg(Text.literal("  §7- §b" + n).styled(s ->
                                s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, ".guidel " + n))));
                    }
                    return true;
                }
                int k = parseKey(a[1]);
                if (k <= 0) { m("Неизвестная клавиша: " + a[1]); return true; }
                if (mm.guiKeys().remove(k)) { mm.syncGui(); mm.save(); m("GUI бинд удалён: " + keyName(k)); }
                else m(keyName(k) + " не назначена на GUI");
            }

            case "bind" -> {
                if (a.length < 3) { m("Использование: .bind <module> <KEY>"); return true; }
                Module mod = mm.get(a[1]);
                int k = parseKey(a[2]);
                if (mod == null) m("Модуль не найден");
                else if (k == -2) m("Неизвестная клавиша: " + a[2]);
                else {
                    if (k > 0 && mm.guiKeys().contains(k)) m("§eВнимание: " + keyName(k) + " открывает GUI");
                    Module c = k > 0 ? mm.findByKey(k) : null;
                    if (c != null && c != mod) m("§eВнимание: " + keyName(k) + " уже у " + c.name);
                    mod.key = k; mm.save(); m(mod.name + " -> " + keyName(k));
                }
            }
            case "unbind" -> {
                Module mod = a.length > 1 ? mm.get(a[1]) : null;
                if (mod == null) m("Модуль не найден");
                else { mod.key = -1; mm.save(); m(mod.name + " отвязан"); }
            }
            case "toggle", "t" -> {
                Module mod = a.length > 1 ? mm.get(a[1]) : null;
                if (mod == null) m("Модуль не найден");
                else { mod.toggle(); mm.save(); m(mod.name + ": " + (mod.isEnabled() ? "ON" : "OFF")); }
            }
            case "binds" -> {
                StringBuilder sb = new StringBuilder("GUI:");
                for (int k : mm.guiKeys()) sb.append(' ').append(keyName(k));
                m(sb.toString());
                for (Module mod : mm.list) m(mod.name + " [" + keyName(mod.key) + "]");
            }
            case "reset" -> {
                if (a.length > 1) {
                    Module mod = mm.get(a[1]);
                    if (mod == null) { m("Модуль не найден"); return true; }
                    mod.resetSettings(); mm.save(); m(mod.name + ": настройки сброшены");
                } else { mm.resetAll(); m("Все настройки сброшены"); }
            }
            case "set" -> {
                if (a.length < 4) { m("Использование: .set <module> <setting> <value>"); return true; }
                Module mod = mm.get(a[1]);
                if (mod == null) { m("Модуль не найден"); return true; }
                for (Setting s : mod.settings) {
                    if (!norm(s.name).equals(norm(a[2]))) continue;
                    if (s instanceof Setting.Bool b) {
                        String v = a[3].toLowerCase(Locale.ROOT);
                        b.value = v.equals("true") || v.equals("on") || v.equals("1");
                    } else if (s instanceof Setting.Mode md) {
                        if (!md.set(a[3])) { m("Варианты: " + String.join("/", md.options)); return true; }
                    } else if (s instanceof Setting.Color col) {
                        col.load(a[3]);
                    } else if (s instanceof Setting.Num n) {
                        try { n.set(Double.parseDouble(a[3].replace(',', '.'))); }
                        catch (NumberFormatException e) { m("Не число: " + a[3]); return true; }
                    }
                    mm.save(); m(mod.name + "." + s.name + " = " + s.save());
                    return true;
                }
                m("Настройка не найдена");
            }
            case "debug" -> { ModuleManager.debug = !ModuleManager.debug; m("Debug: " + (ModuleManager.debug ? "ON" : "OFF")); }

            case "config" -> {
                String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                switch (sub) {
                    case "save" -> { mm.save(); m("Конфиг сохранён: " + mm.configFile()); }
                    case "reload", "load" -> m(mm.loadFrom(mm.configFile()) ? "Конфиг загружен" : "Файл конфига не найден");
                    case "reset" -> { mm.resetAll(); m("Все настройки сброшены"); }
                    default -> m(".config save | .config reload | .config reset");
                }
            }
            case "profile" -> {
                if (a.length < 2) { m(".profile list | .profile save <name> | .profile load <name> | .profile delete <name>"); return true; }
                switch (a[1].toLowerCase(Locale.ROOT)) {
                    case "list" -> {
                        var names = mm.listProfiles();
                        if (names.isEmpty()) { m("Сохранённых профилей нет"); return true; }
                        m("Профили:");
                        for (String n : names) m("  - " + n);
                    }
                    case "save" -> {
                        if (a.length < 3) { m("Использование: .profile save <name>"); return true; }
                        mm.saveProfile(a[2]); m("Профиль сохранён: " + a[2]);
                    }
                    case "load" -> {
                        if (a.length < 3) { m("Использование: .profile load <name>"); return true; }
                        m(mm.loadProfile(a[2]) ? "Профиль загружен: " + a[2] : "Профиль не найден: " + a[2]);
                    }
                    case "delete" -> {
                        if (a.length < 3) { m("Использование: .profile delete <name>"); return true; }
                        m(mm.deleteProfile(a[2]) ? "Профиль удалён: " + a[2] : "Профиль не найден: " + a[2]);
                    }
                    default -> m(".profile list | .profile save <name> | .profile load <name> | .profile delete <name>");
                }
            }
            default -> m("Неизвестная команда. .help");
        }
        return true;
    }
}
