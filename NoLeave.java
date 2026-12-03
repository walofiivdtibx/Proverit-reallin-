package com.reallin;

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NoLeave (Others): пока игрок в PvP, не даёт отправить /hub и /an0../an9999 (в т.ч. "/an 107").
 *
 * Блокировка: Fabric API ClientSendMessageEvents.ALLOW_COMMAND - вызывается ДО отправки пакета,
 * возврат false отменяет команду (на сервер она не уходит). Миксины не нужны.
 *
 * Определение PvP (все источники сходятся в markLocal и serverTimer, легко добавить новый):
 *  1. Мы ударили игрока (AttackEntityCallback) и в течение ~0.6 с цель реально получила урон
 *     (hurtTime > 0 или упало здоровье) - просто "замах" без попадания PvP не включает.
 *  2. Мы получили урон (рост hurtTime) от игрока: точный источник берётся из DamageSource,
 *     который сервер присылает пакетом урона (атакующий / владелец снаряда - игрок).
 *     Если сервер источник не прислал - запасная эвристика: рядом игрок с анимацией удара
 *     (до 7.5 блоков) или с натянутым луком/трезубцем (до 48 блоков). Она приблизительная.
 *  3. Подсказки сервера (опция "Server Hints"): таймер в action bar вида "PvP: 14", "Бой 00:14",
 *     "Combat 14s" ставит ТОЧНОЕ время; сообщения "PvP завершён / no longer in combat" снимают режим.
 *
 * ОГРАНИЧЕНИЯ: настоящий серверный таймер клиенту неизвестен, если сервер его не показывает.
 * Без подсказок сервера время - ЛОКАЛЬНАЯ ОЦЕНКА (настройка PvP Timer, по умолчанию 15 с),
 * считается в клиентских тиках (20 = 1 с) и может расходиться с серверным.
 */
public class NoLeave extends Module {
    private final Setting.Bool blockHub = bool("Block Hub", true);
    private final Setting.Bool blockAn = bool("Block Anarchy", true);
    private final Setting.Num timer = num("PvP Timer", 3, 60, 1, 15, 0, "s");
    private final Setting.Bool notify = bool("Notifications", true);
    private final Setting.Bool hints = bool("Server Hints", true);

    private static final Pattern COLOR_CODES = Pattern.compile("§.");
    private static final Pattern AN_CMD = Pattern.compile("an(0|[1-9][0-9]{0,3})");
    private static final Pattern NUM = Pattern.compile("0|[1-9][0-9]{0,3}");
    private static final Pattern HINT_KEY = Pattern.compile("pvp|пвп|combat|комбат|в бою|режим[а-я]* боя|бой|боя");
    private static final Pattern HINT_END = Pattern.compile(
            "закончил|завершен|завершён|окончен|отключен|отключён|сброшен|больше не|no longer|has ended|is over|expired|ended");
    private static final Pattern HINT_MMSS = Pattern.compile("(\\d{1,2}):(\\d{2})");
    private static final Pattern HINT_SEC = Pattern.compile("(\\d{1,3})\\s*(?:sec|s|сек|с)(?![a-zа-я])");
    private static final Pattern HINT_COLON = Pattern.compile("[:\\-]\\s*(\\d{1,3})(?!\\d)");

    private static final int PENDING_WINDOW = 12;     // тиков на подтверждение нашего удара
    private static final int MAX_TICKS = 300 * 20;    // верхний предел таймера (защита от "залипания")

    private record Pending(int id, long tick, float health) {}

    private final List<Pending> pending = new ArrayList<>();
    private long tick;
    private long until;          // PvP активен, пока tick < until
    private boolean pvp;
    private long serverSeen = -1000;
    private int lastShownSec = -1;
    private long lastBlockChat;
    private ClientPlayerEntity tracked;
    private int prevHurt;

    private static List<Method> srcMethods;

    public NoLeave() {
        super("NoLeave", Category.OTHERS);
        // Обработчики регистрируются один раз (модуль создаётся один раз), внутри проверяют isEnabled()
        ClientSendMessageEvents.ALLOW_COMMAND.register(cmd -> !shouldBlock(cmd));
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClient) onAttack(player, entity);
            return ActionResult.PASS;
        });
        // getString() разворачивает весь Text - делаем это только если модуль включён и читает подсказки (раньше - для каждого сообщения сервера)
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> { if (isEnabled() && hints.value) onServerMessage(message.getString(), overlay); });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> reset());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
    }

    @Override protected void onEnable() { reset(); }
    @Override protected void onDisable() { reset(); }

    /** Полный сброс состояния: выход/вход на сервер, выключение модуля. Сообщений не шлёт. */
    private void reset() {
        until = 0;
        pvp = false;
        pending.clear();
        tracked = null;
        prevHurt = 0;
        lastShownSec = -1;
        serverSeen = tick - 1000;
    }

    // ------------------------------------------------------------------ публичный статус

    public boolean isPvp() { return isEnabled() && tick < until; }

    public int remainingSeconds() { return tick < until ? (int) Math.max(1, (until - tick + 19) / 20) : 0; }

    // ------------------------------------------------------------------ тик

    @Override
    public void onTick() {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null) return;
        tick++;

        if (p != tracked) { tracked = p; prevHurt = p.hurtTime; pending.clear(); }

        if (!p.isAlive()) { // смерть закончила бой
            until = 0;
            pending.clear();
            refresh();
            prevHurt = 0;
            return;
        }

        processPending();

        int h = p.hurtTime;
        if (h > prevHurt) onSelfHurt(p);
        prevHurt = h;

        refresh();

        if (pvp && notify.value && tick - serverSeen > 60) {
            int sec = remainingSeconds();
            if (sec != lastShownSec) { // action bar обновляется раз в секунду, чат не трогаем
                lastShownSec = sec;
                if (mc.inGameHud != null) mc.inGameHud.setOverlayMessage(Text.literal("§c[NoLeave] §fPvP активен — §c" + sec + " §fсек."), false);
            }
        }
    }

    /** Приводит флаг pvp в соответствие с таймером и сообщает о начале/конце. */
    private void refresh() {
        boolean now = tick < until;
        if (now && !pvp) {
            pvp = true;
            lastShownSec = -1;
            if (notify.value) ModuleManager.msg(Text.literal("§c[NoLeave] §fВы находитесь в PvP! До окончания: §c" + remainingSeconds() + " §fсек."));
        } else if (!now && pvp) {
            pvp = false;
            lastShownSec = -1;
            if (notify.value) {
                ModuleManager.msg(Text.literal("§a[NoLeave] §fPvP завершено. Выход снова доступен."));
                if (mc.inGameHud != null) mc.inGameHud.setOverlayMessage(Text.literal("§a[NoLeave] §fPvP завершено"), false);
            }
        }
    }

    // ------------------------------------------------------------------ источники PvP

    /** Локальная оценка: продлевает режим минимум до now + PvP Timer (никогда не сокращает). */
    private void markLocal(String reason) {
        long target = tick + Math.round(timer.value) * 20L;
        until = Math.min(tick + MAX_TICKS, Math.max(until, target));
        if (ModuleManager.debug) ModuleManager.msg("NoLeave: PvP (" + reason + "), " + remainingSeconds() + " с");
        refresh();
    }

    /** Точное время от сервера: выставляется как есть (может и сократить локальную оценку). */
    private void serverTimer(int seconds) {
        seconds = Math.max(1, Math.min(300, seconds));
        until = tick + seconds * 20L;
        serverSeen = tick;
        if (ModuleManager.debug) ModuleManager.msg("NoLeave: таймер сервера " + seconds + " с");
        refresh();
    }

    private void onAttack(PlayerEntity attacker, Entity target) {
        if (!isEnabled() || attacker != mc.player) return;
        if (!(target instanceof PlayerEntity t) || t == attacker || t.isSpectator()) return;
        pending.add(new Pending(t.getId(), tick, t.getHealth() + t.getAbsorptionAmount()));
        if (pending.size() > 8) pending.remove(0);
    }

    /** Подтверждаем удары: цель должна реально получить урон, иначе PvP не включаем. */
    private void processPending() {
        if (pending.isEmpty()) return;
        for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
            Pending pd = it.next();
            Entity e = mc.world.getEntityById(pd.id());
            if (!(e instanceof PlayerEntity t) || !t.isAlive()) { it.remove(); continue; }
            boolean damaged = t.hurtTime > 0 || t.getHealth() + t.getAbsorptionAmount() < pd.health() - 0.01f;
            if (damaged) { it.remove(); markLocal("удар по игроку"); }
            else if (tick - pd.tick() > PENDING_WINDOW) it.remove();
        }
    }

    private void onSelfHurt(ClientPlayerEntity p) {
        DamageSource src = recentDamage(p);
        if (src != null) {
            Entity a = src.getAttacker();
            if (a == null) a = src.getSource();
            if (a instanceof PlayerEntity pe && pe != p) { markLocal("урон от игрока"); return; }
            if (a instanceof LivingEntity) return; // моб - это не PvP
        }
        if (nearbyAggressor(p)) markLocal("урон, рядом атакующий игрок (оценка)");
    }

    /** Запасная эвристика, когда сервер не прислал источник урона. */
    private boolean nearbyAggressor(ClientPlayerEntity p) {
        for (PlayerEntity o : mc.world.getPlayers()) {
            if (o == p || o.isSpectator() || !o.isAlive()) continue;
            float d = p.distanceTo(o);
            if (d <= 7.5f && o.getHandSwingProgress(0f) > 0f) return true;
            if (d <= 48f && o.isUsingItem() && (o.getActiveItem().isOf(Items.BOW) || o.getActiveItem().isOf(Items.TRIDENT))) return true;
        }
        return false;
    }

    /** DamageSource последнего урона. Ищем метод без аргументов, возвращающий DamageSource (не зависит от имён). */
    private static DamageSource recentDamage(LivingEntity e) {
        if (srcMethods == null) {
            srcMethods = new ArrayList<>();
            for (Method m : LivingEntity.class.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && DamageSource.class.equals(m.getReturnType()) && !Modifier.isStatic(m.getModifiers())) {
                    try { m.setAccessible(true); srcMethods.add(m); } catch (RuntimeException ignored) {}
                }
            }
        }
        for (Method m : srcMethods) {
            try {
                Object o = m.invoke(e);
                if (o instanceof DamageSource ds) return ds;
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return null;
    }

    // ------------------------------------------------------------------ подсказки сервера

    private void onServerMessage(String raw, boolean overlay) {
        if (!isEnabled() || !hints.value || raw == null || raw.isEmpty()) return;
        String s = COLOR_CODES.matcher(raw).replaceAll("").toLowerCase(Locale.ROOT); // replaceAll(String) компилировал regex на каждое сообщение
        if (!HINT_KEY.matcher(s).find()) return;

        if (pvp && HINT_END.matcher(s).find()) { // сервер сообщил, что режим боя закончился
            until = 0;
            if (ModuleManager.debug) ModuleManager.msg("NoLeave: сервер сообщил об окончании PvP");
            refresh();
            return;
        }
        if (!overlay) return; // таймер читаем только из action bar - в чате его легко подделать

        Integer sec = null;
        Matcher m = HINT_MMSS.matcher(s);
        if (m.find()) sec = Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
        if (sec == null) { m = HINT_SEC.matcher(s); if (m.find()) sec = Integer.parseInt(m.group(1)); }
        if (sec == null) { m = HINT_COLON.matcher(s); if (m.find()) sec = Integer.parseInt(m.group(1)); }
        if (sec != null && sec > 0) serverTimer(sec);
    }

    // ------------------------------------------------------------------ блокировка команд

    private boolean shouldBlock(String command) {
        if (!isEnabled() || tick >= until || command == null) return false;
        String c = command.trim();
        while (c.startsWith("/")) c = c.substring(1);
        c = c.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return false;
        String[] parts = c.split("\\s+");
        String name = parts[0];

        boolean hub = name.equals("hub");
        boolean an = AN_CMD.matcher(name).matches() || (name.equals("an") && parts.length > 1 && NUM.matcher(parts[1]).matches());
        if (!((hub && blockHub.value) || (an && blockAn.value))) return false;

        if (notify.value) {
            int sec = remainingSeconds();
            long now = System.currentTimeMillis();
            if (now - lastBlockChat > 1500) { // чат не засоряем при повторных нажатиях
                lastBlockChat = now;
                ModuleManager.msg(Text.literal("§c[NoLeave] §fВыход заблокирован! PvP закончится через §c" + sec + " §fсек."));
            }
            if (mc.inGameHud != null) mc.inGameHud.setOverlayMessage(Text.literal("§c[NoLeave] §fВыход заблокирован — §c" + sec + " §fсек."), false);
        }
        return true;
    }
}
