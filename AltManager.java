package com.reallin;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Сервис Alt Manager: список аккаунтов, добавление/удаление, переключение, вход через Microsoft.
 *
 * Потоки: список и состояние меняются ТОЛЬКО в главном потоке клиента. Файловые операции (io) и сеть (net)
 * идут в фоновых потоках и возвращают результат через MinecraftClient.execute, так что игра не подвисает.
 * Экран читает version() и перерисовывает список, только если она изменилась.
 */
final class AltManager {
    static final AltManager INSTANCE = new AltManager();

    /** Вход через Microsoft: состояние читает экран (поля volatile), пишет фоновый поток. */
    static final class LoginFlow {
        enum State { REQUESTING, WAITING, FINISHING, DONE, ERROR }
        volatile State state = State.REQUESTING;
        volatile String userCode = "", verificationUri = "", error = "";
        volatile long expiresAtMs;
        private volatile boolean cancelled;
        void cancel() { cancelled = true; if (state != State.DONE) state = State.ERROR; if (error.isEmpty()) error = "Отменено"; }
        boolean cancelled() { return cancelled; }
    }

    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("reallin_alts.json");
    private final Path keyFile = FabricLoader.getInstance().getConfigDir().resolve("reallin_alts.key");
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> daemon(r, "Reallin-Alts-IO"));
    private final ExecutorService net = Executors.newCachedThreadPool(r -> daemon(r, "Reallin-Alts-Net"));

    private final List<AltAccount> accounts = new ArrayList<>();
    private final List<AltAccount> view = Collections.unmodifiableList(accounts);
    private int version;
    private boolean loaded;
    private String msClientId = "";
    private String activeId;
    private String sessionName = "";
    private boolean switching;
    private AltCrypto crypto;

    private String status = "";
    private boolean statusOk = true;
    private long statusAt;

    private AltManager() {}

    private static Thread daemon(Runnable r, String name) { Thread t = new Thread(r, name); t.setDaemon(true); return t; }

    private static void onMain(Runnable r) { MinecraftClient.getInstance().execute(r); }

    // ------------------------------------------------------------------ чтение состояния

    List<AltAccount> accounts() { return view; }
    int version() { return version; }
    boolean loaded() { return loaded; }
    boolean switching() { return switching; }
    String msClientId() { return msClientId; }
    String sessionName() { return sessionName; }
    String status() { return status; }
    boolean statusOk() { return statusOk; }
    long statusAt() { return statusAt; }
    boolean isActive(AltAccount a) { return a.id.equals(activeId); }
    AltAccount active() { return find(activeId); }

    AltAccount find(String id) {
        if (id == null) return null;
        for (AltAccount a : accounts) if (a.id.equals(id)) return a;
        return null;
    }

    void refreshSessionName() { sessionName = SessionSwitcher.currentName(); }

    private void setStatus(String s, boolean ok) { status = s; statusOk = ok; statusAt = System.currentTimeMillis(); }

    // ------------------------------------------------------------------ загрузка / сохранение

    /** Асинхронно читает файл. Вызывается один раз при старте клиента. */
    void init() { reload(false); }

    /** Перечитывает файл с диска без перезапуска клиента (кнопка Refresh). */
    void reload(boolean announce) {
        io.execute(() -> {
            AltStorage.Data d = AltStorage.read(file);
            onMain(() -> {
                accounts.clear();
                accounts.addAll(d.accounts);
                msClientId = d.msClientId;
                loaded = true;
                refreshSessionName();
                activeId = null;
                if (!sessionName.isEmpty())
                    for (AltAccount a : accounts) if (a.name.equalsIgnoreCase(sessionName)) { activeId = a.id; break; }
                version++;
                if (d.fileCorrupt) setStatus("Файл аккаунтов повреждён - сохранена копия .corrupt, список пуст", false);
                else if (d.skipped > 0) setStatus("Пропущено повреждённых записей: " + d.skipped, false);
                else if (announce) setStatus("Список обновлён: " + accounts.size(), true);
            });
        });
    }

    private void persist() {
        final String json = AltStorage.toJson(accounts, msClientId); // снимок в главном потоке
        io.execute(() -> {
            try { AltStorage.write(file, json); }
            catch (java.io.IOException e) { onMain(() -> setStatus("Не удалось сохранить аккаунты: " + e.getMessage(), false)); }
        });
    }

    /** Дожидается записи (вызывается при закрытии клиента). */
    void shutdown() {
        io.shutdown();
        try { io.awaitTermination(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        net.shutdownNow();
    }

    // ------------------------------------------------------------------ offline-аккаунты

    private boolean exists(AltAccount.Type t, String name) {
        for (AltAccount a : accounts) if (a.type == t && a.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** @return null при успехе, иначе текст ошибки. */
    String addOffline(String name) {
        if (!loaded) return "Список ещё загружается";
        name = name == null ? "" : name.trim();
        String err = NickGenerator.validateCustom(name);
        if (err != null) return err;
        if (exists(AltAccount.Type.OFFLINE, name)) return "Такой аккаунт уже есть";
        accounts.add(AltAccount.offline(name));
        version++;
        persist();
        setStatus("Добавлен: " + name, true);
        return null;
    }

    /** Создаёт аккаунт со случайным ником. @return созданный аккаунт или null, если список ещё не загружен. */
    AltAccount addRandom() {
        if (!loaded) return null;
        String n;
        do { n = NickGenerator.generate(); } while (exists(AltAccount.Type.OFFLINE, n));
        AltAccount a = AltAccount.offline(n);
        accounts.add(a);
        version++;
        persist();
        setStatus("Создан: " + n, true);
        return a;
    }

    void remove(String id) {
        AltAccount a = find(id);
        if (a == null) return;
        accounts.remove(a);
        if (id.equals(activeId)) activeId = null; // текущая сессия остаётся, пока не выберете другой аккаунт
        version++;
        persist();
        setStatus("Удалён: " + a.name, true);
    }

    // ------------------------------------------------------------------ переключение

    void switchTo(String id) {
        AltAccount a = find(id);
        if (a == null) return;
        if (switching) { setStatus("Подождите, идёт переключение", false); return; }
        if (a.type == AltAccount.Type.OFFLINE) {
            applyOffline(a);
            return;
        }
        if (msClientId.isEmpty()) { setStatus("Не задан Client ID Microsoft", false); return; }
        switching = true;
        setStatus("Обновление входа Microsoft: " + a.name + "...", true);
        final String clientId = msClientId;
        net.execute(() -> {
            try {
                AltCrypto c = crypto();
                String refresh = c.decrypt(a.encRefresh);
                if (refresh == null) throw new MicrosoftAuth.AuthException("Токен не расшифровать (удалён файл ключа?) - войдите заново", true);
                MicrosoftAuth.Result r = MicrosoftAuth.refresh(clientId, refresh);
                String enc = c.encrypt(r.refreshToken());
                onMain(() -> applyMicrosoft(a.id, r, enc));
            } catch (MicrosoftAuth.AuthException e) {
                onMain(() -> { switching = false; setStatus(e.getMessage(), false); });
            } catch (Exception e) {
                onMain(() -> { switching = false; setStatus("Ошибка: " + e.getMessage(), false); });
            }
        });
    }

    private void applyOffline(AltAccount a) {
        SessionSwitcher.Result r = SessionSwitcher.apply(a.name, a.uuid, "0", false);
        finishSwitch(a.id, r, a.name);
    }

    private void applyMicrosoft(String id, MicrosoftAuth.Result res, String encRefresh) {
        switching = false;
        AltAccount a = find(id);
        if (a != null) { // обновим имя (его могли сменить) и ротированный refresh-токен
            AltAccount upd = a.withProfile(res.name(), res.uuid(), encRefresh);
            accounts.set(accounts.indexOf(a), upd);
            persist();
            a = upd;
        }
        SessionSwitcher.Result r = SessionSwitcher.apply(res.name(), res.uuid(), res.mcToken(), true);
        finishSwitch(a == null ? null : a.id, r, res.name());
    }

    private void finishSwitch(String id, SessionSwitcher.Result r, String name) {
        refreshSessionName();
        if (r.ok()) {
            activeId = id;
            version++;
            boolean inWorld = MinecraftClient.getInstance().world != null;
            String extra = inWorld ? " (вступит в силу при следующем подключении)" : "";
            setStatus("Аккаунт: " + name + extra + (r.warnings().isEmpty() ? "" : " - " + r.warnings().get(0)), r.warnings().isEmpty());
        } else {
            setStatus(r.message(), false);
        }
    }

    // ------------------------------------------------------------------ Microsoft

    private AltCrypto crypto() throws java.io.IOException {
        synchronized (this) {
            if (crypto == null) crypto = AltCrypto.loadOrCreate(keyFile);
            return crypto;
        }
    }

    static boolean validClientId(String s) { return s != null && s.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"); }

    /** @return null или текст ошибки. */
    String setClientId(String id) {
        id = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        if (!validClientId(id)) return "Client ID - это GUID вида xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx";
        msClientId = id;
        persist();
        return null;
    }

    /** Запускает вход. Прогресс - в возвращённом объекте; по успеху аккаунт добавляется и сразу применяется. */
    LoginFlow startMicrosoftLogin() {
        LoginFlow flow = new LoginFlow();
        final String clientId = msClientId;
        net.execute(() -> {
            try {
                AltCrypto c = crypto();
                MicrosoftAuth.DeviceCode dc = MicrosoftAuth.requestDeviceCode(clientId);
                flow.userCode = dc.userCode();
                flow.verificationUri = dc.verificationUri();
                flow.expiresAtMs = System.currentTimeMillis() + dc.expiresIn() * 1000L;
                flow.state = LoginFlow.State.WAITING;
                MicrosoftAuth.Result r = MicrosoftAuth.awaitLogin(clientId, dc, flow::cancelled);
                flow.state = LoginFlow.State.FINISHING;
                String enc = c.encrypt(r.refreshToken());
                onMain(() -> {
                    if (flow.cancelled()) return;
                    AltAccount saved = null;
                    for (AltAccount a : accounts) if (a.type == AltAccount.Type.MICROSOFT && a.uuid.equals(r.uuid())) saved = a;
                    if (saved == null) {
                        saved = new AltAccount(java.util.UUID.randomUUID().toString(), AltAccount.Type.MICROSOFT, r.name(), r.uuid(), enc, System.currentTimeMillis());
                        accounts.add(saved);
                    } else {
                        AltAccount upd = saved.withProfile(r.name(), r.uuid(), enc);
                        accounts.set(accounts.indexOf(saved), upd);
                        saved = upd;
                    }
                    version++;
                    persist();
                    SessionSwitcher.Result sr = SessionSwitcher.apply(r.name(), r.uuid(), r.mcToken(), true);
                    finishSwitch(saved.id, sr, r.name());
                    flow.state = LoginFlow.State.DONE;
                });
            } catch (MicrosoftAuth.AuthException e) {
                if (!flow.cancelled()) { flow.error = e.getMessage(); flow.state = LoginFlow.State.ERROR; }
            } catch (Exception e) {
                flow.error = "Ошибка: " + e.getMessage();
                flow.state = LoginFlow.State.ERROR;
            }
        });
        return flow;
    }
}
