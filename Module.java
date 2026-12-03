package com.reallin;

import net.minecraft.client.MinecraftClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

public abstract class Module {
    /** Колонка в GUI: Combat / Movement / Visuals / Others. Архитектура готова под будущие модули. */
    public enum Category { COMBAT, MOVEMENT, VISUALS, OTHERS, HUD }

    public final String name;
    public final Category category;
    public final List<Setting> settings = new ArrayList<>();
    public int key = -1;
    boolean down;
    private boolean enabled;
    /** Сохранённое в конфиге состояние, ждёт applyPendingEnabled() - до тех пор, пока часть
     *  игровых объектов (mc.options и т.п.) ещё не создана на самом старте, onEnable() вызывать нельзя. */
    private Boolean pendingEnabled;
    protected final MinecraftClient mc = MinecraftClient.getInstance();

    protected Module(String name, Category category) { this.name = name; this.category = category; }
    protected Module(String name) { this(name, Category.OTHERS); }

    protected Setting.Bool bool(String n, boolean def) { Setting.Bool s = new Setting.Bool(n, def); settings.add(s); return s; }
    protected Setting.Num num(String n, double min, double max, double step, double def, int dec, String unit) {
        Setting.Num s = new Setting.Num(n, min, max, step, def, dec, unit); settings.add(s); return s;
    }
    protected Setting.Mode mode(String n, int def, String... options) {
        Setting.Mode s = new Setting.Mode(n, def, options); settings.add(s); return s;
    }
    protected Setting.Color color(String n, int def) {
        Setting.Color s = new Setting.Color(n, def); settings.add(s); return s;
    }

    public boolean isEnabled() { return enabled; }
    public void toggle() { setEnabled(!enabled); }
    public void setEnabled(boolean e) {
        if (e == enabled) return;
        enabled = e;
        if (e) onEnable(); else onDisable();
    }

    public void resetSettings() { for (Setting s : settings) s.reset(); }

    protected void onEnable() {}
    protected void onDisable() {}
    /** 20 раз в секунду (клиентский тик). */
    public void onTick() {}
    /** Каждый кадр (для плавности и задержек в миллисекундах). */
    public void onFrame() {}
    /** Выход с сервера / из мира: модуль должен отпустить ссылки на сущности мира (иначе мир не соберёт GC). */
    public void onWorldLeave() {}

    private String id() { return name.toLowerCase(Locale.ROOT); }

    public void write(Properties p) {
        p.setProperty(id() + ".bind", String.valueOf(key));
        p.setProperty(id() + ".enabled", String.valueOf(enabled));
        for (Setting s : settings) p.setProperty(id() + "." + s.id(), s.save());
    }

    public void read(Properties p) {
        try { key = Integer.parseInt(p.getProperty(id() + ".bind", "-1")); } catch (NumberFormatException ignored) {}
        for (Setting s : settings) {
            String v = p.getProperty(id() + "." + s.id());
            if (v != null) s.load(v);
        }
        String en = p.getProperty(id() + ".enabled");
        if (en != null) pendingEnabled = Boolean.parseBoolean(en);
    }

    /**
     * Включает модуль по значению из конфига, но только когда это безопасно (клиент уже
     * полностью создан). Вызывается ModuleManager-ом один раз на первом клиентском тике,
     * а не прямо во время onInitializeClient(), где часть игровых объектов ещё null.
     */
    public void applyPendingEnabled() {
        if (pendingEnabled != null) {
            boolean v = pendingEnabled;
            pendingEnabled = null;
            setEnabled(v);
        }
    }
}
