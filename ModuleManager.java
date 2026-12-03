package com.reallin;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ModuleManager {
    public static final int DEFAULT_GUI_KEY = 344; // Right Shift
    public static boolean debug; // .debug: лог внутренних состояний в чат (только локально)

    public final List<Module> list = new ArrayList<>();
    public final AimAssist aimAssist = new AimAssist();
    public final TriggerBot triggerBot = new TriggerBot();
    public final Fullbright fullbright = new Fullbright();
    public final InterfaceModule interfaceModule = new InterfaceModule();
    public final Watermark watermark = new Watermark();
    public final TargetHud targetHud = new TargetHud();
    public final EffectsHud effectsHud = new EffectsHud();
    public final BindsHud bindsHud = new BindsHud();
    public final HudStyle hudStyle = new HudStyle();
    public final CooldownsHud cooldownsHud = new CooldownsHud();
    public final NoDelay noDelay = new NoDelay();
    public final NoLeave noLeave = new NoLeave();

    private final Set<Integer> guiKeys = new LinkedHashSet<>();
    private int[] guiArr = new int[0];
    private boolean guiDown;
    boolean pendingGui;
    private boolean appliedPendingEnabled;
    private final Path file;
    private final Path profilesDir;

    // --- запись конфигов в фоне: клик по галочке в GUI не должен ждать диск (раньше save() писал файл прямо в главном потоке)
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Reallin-Config-IO");
        t.setDaemon(true);
        return t;
    });
    private final Map<Path, Properties> pendingWrites = new LinkedHashMap<>(); // последняя версия на файл (запись склеивается)
    private boolean drainScheduled;
    private final Object fileLock = new Object();
    private List<String> profilesCache; // список профилей кэшируется: раньше Files.list вызывался КАЖДЫЙ КАДР на вкладке Profiles
    private final Map<Module.Category, List<Module>> catCache = new EnumMap<>(Module.Category.class);
    private int catCacheSize = -1;

    public ModuleManager() {
        Path cfg = FabricLoader.getInstance().getConfigDir();
        file = cfg.resolve("reallin.properties");
        profilesDir = cfg.resolve("reallin_profiles");

        list.add(aimAssist);
        list.add(triggerBot);
        list.add(fullbright);
        list.add(interfaceModule);
        list.add(watermark);
        list.add(targetHud);
        list.add(effectsHud);
        list.add(bindsHud);
        list.add(hudStyle);
        list.add(cooldownsHud);
        list.add(noDelay);
        list.add(noLeave);
        interfaceModule.setEnabled(true); // настройки GUI применяются сразу, если .properties их не переопределит
        guiKeys.add(DEFAULT_GUI_KEY);
        syncGui();
    }

    public Module get(String n) {
        for (Module m : list) if (m.name.equalsIgnoreCase(n)) return m;
        return null;
    }

    public Module findByKey(int k) {
        for (Module m : list) if (m.key == k) return m;
        return null;
    }

    /** Список модулей категории (кэшируется: GUI вызывал это каждый кадр и каждый раз создавал новый список). Только для чтения. */
    public List<Module> byCategory(Module.Category c) {
        if (catCacheSize != list.size()) { catCache.clear(); catCacheSize = list.size(); }
        List<Module> r = catCache.get(c);
        if (r != null) return r;
        List<Module> tmp = new ArrayList<>();
        for (Module m : list) if (m.category == c) tmp.add(m);
        r = Collections.unmodifiableList(tmp);
        catCache.put(c, r);
        return r;
    }

    /** Выход из мира: модули отпускают ссылки на сущности (onTick в это время уже не вызывается - нет игрока). */
    public void onDisconnect() {
        for (int i = 0, n = list.size(); i < n; i++) list.get(i).onWorldLeave();
    }

    public Set<Integer> guiKeys() { return guiKeys; }
    public void syncGui() { guiArr = guiKeys.stream().mapToInt(Integer::intValue).toArray(); }

    public void onTick(MinecraftClient mc) {
        // применяем "включён" из конфига один раз, уже на первом тике - к этому моменту клиент
        // полностью инициализирован (mc.options и т.п. точно не null), в отличие от onInitializeClient()
        if (!appliedPendingEnabled) {
            appliedPendingEnabled = true;
            for (Module m : list) m.applyPendingEnabled();
        }
        if (mc.player == null) return;
        long h = mc.getWindow().getHandle();
        boolean free = mc.currentScreen == null;

        if (pendingGui && free) { pendingGui = false; mc.setScreen(new ClickGuiScreen()); return; }

        boolean g = false;
        for (int k : guiArr) if (InputUtil.isKeyPressed(h, k)) { g = true; break; }
        if (free && g && !guiDown) mc.setScreen(new ClickGuiScreen());
        guiDown = g;

        for (int i = 0, n = list.size(); i < n; i++) {
            Module m = list.get(i);
            if (m.key > 0) {
                boolean d = InputUtil.isKeyPressed(h, m.key);
                if (free && d && !m.down) m.toggle();
                m.down = d;
            }
            if (m.isEnabled()) m.onTick();
        }
    }

    public void onFrame() {
        for (int i = 0, n = list.size(); i < n; i++) {
            Module m = list.get(i);
            if (m.isEnabled()) m.onFrame();
        }
    }

    public void resetAll() {
        for (Module m : list) { m.setEnabled(m == interfaceModule); m.resetSettings(); }
        save();
    }

    public static void msg(String s) { msg(Text.literal("§b[Reallin] §f" + s)); }
    public static void msg(Text t) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.sendMessage(t, false);
    }

    // ---------------- конфигурация ----------------

    public Path configFile() { return file; }

    public void save() { saveTo(file); }
    public void load() { loadFrom(file); }

    public void saveTo(Path target) {
        Properties p = new Properties();
        StringBuilder sb = new StringBuilder();
        for (int k : guiKeys) { if (sb.length() > 0) sb.append(','); sb.append(k); }
        p.setProperty("gui.keys", sb.toString());
        for (Module m : list) m.write(p);
        queueWrite(target, p); // снимок настроек уже собран в главном потоке, на диск пишет фоновый поток
    }

    private void queueWrite(Path target, Properties p) {
        synchronized (pendingWrites) {
            pendingWrites.put(target, p);
            if (drainScheduled) return;
            drainScheduled = true;
        }
        IO.execute(this::flush);
    }

    /** Записывает всё, что ещё не на диске. Вызывается фоновым потоком, перед чтением конфигов и при закрытии клиента. */
    public void flush() {
        synchronized (fileLock) {
            while (true) {
                Path t;
                Properties p;
                synchronized (pendingWrites) {
                    java.util.Iterator<Map.Entry<Path, Properties>> it = pendingWrites.entrySet().iterator();
                    if (!it.hasNext()) { drainScheduled = false; return; }
                    Map.Entry<Path, Properties> e = it.next();
                    t = e.getKey();
                    p = e.getValue();
                    it.remove();
                }
                writeFile(t, p);
            }
        }
    }

    /** Запись через временный файл + переименование: сбой посреди записи не оставит битый конфиг. */
    private static void writeFile(Path target, Properties p) {
        try {
            if (target.getParent() != null) Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try (OutputStream o = Files.newOutputStream(tmp)) { p.store(o, "Reallin Client"); }
            try { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException ignored) {}
    }

    /** @return true, если файл был найден и загружен. */
    public boolean loadFrom(Path target) {
        Properties p = new Properties();
        synchronized (fileLock) {
            flush(); // отложенные записи должны попасть на диск раньше, чем мы прочитаем файл
            if (!Files.exists(target)) return false;
            try (InputStream i = Files.newInputStream(target)) { p.load(i); }
            catch (IOException | IllegalArgumentException ignored) { return false; } // битый файл не должен валить клиент на старте
        }

        String gk = p.getProperty("gui.keys");
        if (gk != null) {
            guiKeys.clear();
            for (String s : gk.split(",")) {
                try { int k = Integer.parseInt(s.trim()); if (k > 0) guiKeys.add(k); } catch (NumberFormatException ignored) {}
            }
            syncGui();
        }
        for (Module m : list) m.read(p);
        return true;
    }

    // ---------------- профили ----------------

    private static String sanitize(String name) { return name.replaceAll("[^a-zA-Z0-9_\\-]", "_"); }
    private Path profilePath(String name) { return profilesDir.resolve(sanitize(name) + ".properties"); }

    public List<String> listProfiles() {
        List<String> cached = profilesCache;
        if (cached != null) return cached;
        List<String> res;
        synchronized (fileLock) {
            flush();
            if (!Files.isDirectory(profilesDir)) res = List.of();
            else {
                try (Stream<Path> s = Files.list(profilesDir)) {
                    res = s.map(p -> p.getFileName().toString())
                            .filter(n -> n.endsWith(".properties"))
                            .map(n -> n.substring(0, n.length() - ".properties".length()))
                            .sorted()
                            .collect(Collectors.toUnmodifiableList());
                } catch (IOException e) {
                    return List.of(); // не кэшируем ошибку - попробуем снова
                }
            }
        }
        profilesCache = res;
        return res;
    }

    public void saveProfile(String name) { profilesCache = null; saveTo(profilePath(name)); }
    public boolean loadProfile(String name) { return loadFrom(profilePath(name)); }

    public boolean deleteProfile(String name) {
        Path path = profilePath(name);
        profilesCache = null;
        synchronized (fileLock) {
            synchronized (pendingWrites) { pendingWrites.remove(path); } // иначе отложенная запись воскресила бы файл
            try { return Files.deleteIfExists(path); }
            catch (IOException e) { return false; }
        }
    }
}
