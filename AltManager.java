package com.reallin;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ClickableWidget;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ядро Alt Manager: список профилей, активный профиль, переключение, вход через Microsoft.
 * Сетевые операции идут в отдельном потоке, изменения состояния и смена сессии - всегда в главном.
 */
final class AltManager {
    private AltManager() {}

    interface Done { void done(boolean ok, String message); }

    private static final long TOKEN_MARGIN_MS = 5 * 60 * 1000L;

    private static AltStore store;
    private static AltAccount launcher;
    private static String activeId;
    private static AltAccount busy;
    /** Растёт при любом изменении списка - экран перестраивает свой кеш строк только тогда. */
    static int revision;

    private static final ExecutorService AUTH = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "reallin-auth");
        t.setDaemon(true);
        return t;
    });

    // ---------------------------------------------------------------- запуск

    static void init() {
        store = new AltStore(FabricLoader.getInstance().getConfigDir());
        store.load();
        ClientLifecycleEvents.CLIENT_STOPPING.register(c -> AsyncIO.flush());
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (screen instanceof TitleScreen) addMenuButton(client, screen, w, h);
        });
    }

    private static void addMenuButton(MinecraftClient client, net.minecraft.client.gui.screen.Screen screen, int w, int h) {
        int bottom = 0;
        for (ClickableWidget b : Screens.getButtons(screen)) bottom = Math.max(bottom, b.getY() + b.getHeight());
        int bw = 200, bh = 20;
        int x = w / 2 - bw / 2, y = bottom + 4;
        if (bottom == 0 || y + bh > h - 14) { bw = 110; x = 6; y = 6; } // места под кнопкой нет - уголок экрана
        Screens.getButtons(screen).add(new AltMenuButton(x, y, bw, bh, () -> open(client, screen)));
    }

    static void open(MinecraftClient client, net.minecraft.client.gui.screen.Screen parent) {
        ensureLauncher();
        client.setScreen(new AltManagerScreen(parent));
    }

    /** Фиксирует сессию, с которой запущена игра (один раз, до первой смены). */
    static void ensureLauncher() {
        if (launcher != null) return;
        SessionSwitcher.capture();
        UUID u = SessionSwitcher.currentUuid();
        String n = SessionSwitcher.currentName();
        launcher = new AltAccount("launcher", AltAccount.Type.LAUNCHER, n, u != null ? u : AltAccount.offlineUuid(n), 0L);
        activeId = launcher.id;
    }

    // ---------------------------------------------------------------- доступ

    static AltStore store() { return store; }
    static AltAccount launcher() { ensureLauncher(); return launcher; }
    static boolean isActive(AltAccount a) { return a.id.equals(activeId); }
    static AltAccount busy() { return busy; }
    static String currentName() { return SessionSwitcher.currentName(); }

    /** Строки для экрана: сначала сессия лаунчера, потом сохранённые профили. */
    static List<AltAccount> rows() {
        ensureLauncher();
        List<AltAccount> r = new ArrayList<>(store.list().size() + 1);
        r.add(launcher);
        r.addAll(store.list());
        return r;
    }

    // ---------------------------------------------------------------- профили

    /** @throws IllegalArgumentException с текстом для пользователя */
    static AltAccount addOffline(String name) {
        AltAccount a = store.addOffline(name);
        revision++;
        return a;
    }

    /** Создаёт профиль со случайным ником (при совпадении с существующим - генерирует заново). */
    static AltAccount addRandom() {
        for (int i = 0; i < 20; i++) {
            String n = NickGenerator.generate();
            if (!store.hasOffline(n)) return addOffline(n);
        }
        throw new IllegalArgumentException("Не удалось подобрать уникальный ник");
    }

    static boolean remove(AltAccount a) {
        if (!a.removable() || a == busy) return false;
        boolean wasActive = isActive(a);
        boolean r = store.remove(a);
        if (r) {
            revision++;
            if (wasActive) activeId = launcher.id; // сессия остаётся прежней до следующего выбора, но маркер не должен указывать в пустоту
        }
        return r;
    }

    /** Перечитывает файл с диска (можно править вручную без перезапуска клиента). */
    static String reload() {
        store.load();
        revision++;
        if (activeId != null && !activeId.equals(launcher.id) && store.list().stream().noneMatch(a -> a.id.equals(activeId))) activeId = launcher.id;
        return store.loadWarning();
    }

    // ---------------------------------------------------------------- переключение

    static void switchTo(AltAccount a, Done done) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (busy != null) { done.done(false, "Подождите, идёт переключение"); return; }
        if (mc.world != null) { done.done(false, "Сначала выйдите из мира"); return; }
        if (isActive(a)) { done.done(true, "Уже активен: " + a.name); return; }

        if (a.type != AltAccount.Type.MICROSOFT) { applyNow(a, done); return; }

        if (a.needsRelogin || a.refreshToken == null) { done.done(false, "Нужен повторный вход через Microsoft"); return; }
        if (a.mcToken != null && a.mcTokenExpiry - System.currentTimeMillis() > TOKEN_MARGIN_MS) { applyNow(a, done); return; }

        String cid = store.msClientId();
        if (cid.isEmpty()) { done.done(false, "Не указан Azure Client ID (кнопка Microsoft)"); return; }
        busy = a;
        String rt = a.refreshToken;
        AUTH.execute(() -> {
            try {
                MicrosoftAuth.Result r = MicrosoftAuth.refresh(cid, rt);
                mc.execute(() -> {
                    a.refreshToken = r.refreshToken();
                    a.mcToken = r.mcToken();
                    a.mcTokenExpiry = r.mcExpiryMs();
                    a.name = r.name();
                    a.needsRelogin = false;
                    store.save();
                    busy = null;
                    revision++;
                    applyNow(a, done);
                });
            } catch (MicrosoftAuth.AuthException e) {
                mc.execute(() -> {
                    busy = null;
                    if (e.relogin) { a.needsRelogin = true; revision++; }
                    done.done(false, e.getMessage());
                });
            } catch (RuntimeException e) {
                mc.execute(() -> { busy = null; done.done(false, "Ошибка авторизации: " + e.getClass().getSimpleName()); });
            }
        });
    }

    private static void applyNow(AltAccount a, Done done) {
        try {
            String warn = a.type == AltAccount.Type.LAUNCHER ? SessionSwitcher.restoreLauncher() : SessionSwitcher.apply(a);
            activeId = a.id;
            String msg = "Активен: " + a.name;
            if (a.type == AltAccount.Type.OFFLINE) msg += " (offline - серверы с лицензией не пустят)";
            if (warn != null) msg += " [" + warn + "]";
            done.done(true, msg);
        } catch (SessionSwitcher.SwitchException e) {
            done.done(false, e.getMessage());
        } catch (RuntimeException e) {
            done.done(false, "Ошибка переключения: " + e.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- вход через Microsoft

    /** Состояние одного входа; поля читает экран каждый кадр, пишет фоновый поток. */
    static final class MsLogin {
        enum State { REQUESTING, WAITING, SUCCESS, ERROR }

        volatile State state = State.REQUESTING;
        volatile String userCode = "", url = "", error = "", resultName = "";
        volatile long expiresAt;
        volatile boolean cancelled;
        /** Экран один раз копирует код и открывает страницу, когда код пришёл. */
        boolean introDone;

        void cancel() { cancelled = true; }
    }

    static MsLogin startMicrosoftLogin() {
        MsLogin l = new MsLogin();
        MinecraftClient mc = MinecraftClient.getInstance();
        String cid = store.msClientId();
        AUTH.execute(() -> {
            try {
                MicrosoftAuth.DeviceCode dc = MicrosoftAuth.requestDeviceCode(cid);
                l.userCode = dc.userCode();
                l.url = dc.verificationUri();
                l.expiresAt = System.currentTimeMillis() + dc.expiresIn() * 1000L;
                l.state = MsLogin.State.WAITING;
                MicrosoftAuth.Result r = MicrosoftAuth.awaitLogin(cid, dc, () -> l.cancelled);
                mc.execute(() -> {
                    if (l.cancelled) return;
                    AltAccount a = store.upsertMicrosoft(r.name(), r.uuid(), r.refreshToken());
                    a.mcToken = r.mcToken();
                    a.mcTokenExpiry = r.mcExpiryMs();
                    revision++;
                    l.resultName = a.name;
                    l.state = MsLogin.State.SUCCESS;
                });
            } catch (MicrosoftAuth.AuthException e) {
                if (!l.cancelled) { l.error = e.getMessage(); l.state = MsLogin.State.ERROR; }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                l.error = "Ошибка входа: " + e.getClass().getSimpleName();
                l.state = MsLogin.State.ERROR;
            }
        });
        return l;
    }
}
