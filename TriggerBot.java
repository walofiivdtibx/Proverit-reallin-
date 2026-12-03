package com.reallin;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;

import java.util.Random;

public class TriggerBot extends Module {
    private final Setting.Bool mobs = bool("Mobs", false);
    private final Setting.Bool monsters = bool("Monsters", false);
    private final Setting.Bool players = bool("Players", true);
    private final Setting.Bool sprintReset = bool("Sprint Reset", false);
    private final Setting.Num resetDelay = num("Reset Delay", 20, 1000, 10, 100, 0, "ms");
    private final Setting.Num resumeDelay = num("Resume Delay", 50, 1030, 10, 150, 0, "ms");
    private final Setting.Bool missEnable = bool("Enable Miss Chance", false);
    private final Setting.Num missChance = num("Miss Chance", 0, 100, 1, 5, 0, "%");
    private final Setting.Bool smartCrits = bool("Smart Crits", true);
    private final Setting.Bool randomize = bool("Randomize Attack Speed", true);
    private final Setting.Num attackDelay = num("Attack Delay", 5, 50, 1, 20, 0, "ms");
    private final Setting.Bool onlyJumping = bool("Only While Jumping", false);

    /*
     * Sprint Reset привязан к МОМЕНТУ УДАРА, а не к появлению цели:
     *   IDLE -> PRE  (цель AimAssist есть, удар готов, игрок бежит; ждём Reset Delay)
     *        -> OFF  (спринт выключен + STOP_SPRINTING отправлен на сервер; удар разрешён через >1 тика)
     *        -> HOLD (удар нанесён; спринт подавлен ещё Resume Delay)
     *        -> IDLE (спринт восстановлен активно)
     */
    private static final int IDLE = 0, PRE = 1, OFF = 2, HOLD = 3;

    private LivingEntity hudTarget;
    private long hudTargetAt;

    /** Последняя сущность, на которую TriggerBot был наведён; живёт для HUD не более 3 секунд. */
    public LivingEntity getHudTarget() {
        LivingEntity t = hudTarget;
        if (t != null && t.isAlive() && !t.isRemoved() && System.currentTimeMillis() - hudTargetAt <= 3000L) return t;
        hudTarget = null; // не держим мёртвую/старую сущность (и через неё весь мир) в памяти
        return null;
    }

    @Override public void onWorldLeave() { hudTarget = null; }

    private final Random rnd = new Random();
    private long readyAt = -1, nextTry = 0, phaseAt, resetAt, holdUntil;
    private int phase = IDLE;
    private boolean keyCleared, keyFlipped, wasSprinting;

    public TriggerBot() { super("TriggerBot", Category.COMBAT); }

    @Override
    protected void onDisable() {
        readyAt = -1;
        hudTarget = null;
        if (phase != IDLE) restoreSprint(mc.player);
    }

    private void log(String s) { if (ModuleManager.debug) ModuleManager.msg("§7[SR] " + s); }

    @Override
    public void onFrame() {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) return;
        long now = System.currentTimeMillis();

        // единственный источник цели - AimAssist (без дублирующего поиска)
        LivingEntity aimTarget = sprintReset.value ? ReallinClient.modules.aimAssist.getTarget() : null;
        updateSprintReset(p, now, aimTarget);

        if (mc.currentScreen != null || !p.isAlive() || p.isUsingItem()) { readyAt = -1; return; }

        // Hitbox Detection: ванильный луч прицела, только по выбранным категориям
        HitResult hr = mc.crosshairTarget;
        if (!(hr instanceof EntityHitResult ehr)) { readyAt = -1; return; }
        Entity e = ehr.getEntity();
        if (e == p || !(e instanceof LivingEntity le) || !le.isAlive()
                || !Targets.category(e, mobs.value, monsters.value, players.value)) { readyAt = -1; return; }
        hudTarget = le;
        hudTargetAt = now;

        boolean air = !p.isOnGround();
        if (onlyJumping.value && !air) { readyAt = -1; return; }
        if (smartCrits.value && air && !critReady(p)) { readyAt = -1; return; }

        // ванильный кулдаун (учитывает меч/топор/любой предмет)
        if (p.getAttackCooldownProgress(0.5f) < 0.95f) { readyAt = -1; return; }
        if (now < nextTry) return;

        // Sprint Reset: удар откладывается, пока спринт реально не выключен и сервер об этом не знает
        if (aimTarget != null && !sprintGate(p, now)) return;

        if (readyAt < 0) {
            int max = (int) attackDelay.value;
            readyAt = now + (randomize.value ? 5 + rnd.nextInt(Math.max(1, max - 5 + 1)) : 0);
        }
        if (now < readyAt) return;
        readyAt = -1;

        // Miss Chance: на каждую попытку своя проверка
        if (missEnable.value && rnd.nextDouble() * 100.0 < missChance.value) {
            p.swingHand(Hand.MAIN_HAND);
            nextTry = now + 80 + rnd.nextInt(120);
            return;
        }

        mc.interactionManager.attackEntity(p, e);
        p.swingHand(Hand.MAIN_HAND);

        if (phase == OFF) {
            phase = HOLD;
            holdUntil = now + 50 + rnd.nextInt(Math.max(1, (int) resumeDelay.value - 50 + 1));
            log("удар нанесён, спринт вернётся через " + (holdUntil - now) + " мс");
        }
    }

    /** Условия ванильного крита: падение, не вода/лестница/транспорт/слепота. */
    private boolean critReady(ClientPlayerEntity p) {
        return p.fallDistance > 0 && p.getVelocity().y < 0 && !p.isClimbing() && !p.isTouchingWater()
                && !p.hasVehicle() && !p.hasStatusEffect(StatusEffects.BLINDNESS);
    }

    // ------------------------------------------------------------------ Sprint Reset

    /** @return true, если удар можно наносить прямо сейчас. */
    private boolean sprintGate(ClientPlayerEntity p, long now) {
        switch (phase) {
            case IDLE -> {
                if (!p.isSprinting()) return true; // сбрасывать нечего
                phase = PRE;
                phaseAt = now;
                resetAt = now + 20 + rnd.nextInt(Math.max(1, (int) resetDelay.value - 20 + 1));
                log("цель есть, удар готов: сброс через " + (resetAt - now) + " мс");
                return false;
            }
            case PRE -> { return false; }                    // updateSprintReset переведёт в OFF
            case OFF -> { return now - phaseAt >= 60; }      // STOP дошёл до сервера (больше тика)
            default -> { return true; }                      // HOLD
        }
    }

    /** Вызывается каждый кадр: ведёт фазы, подавляет повторный спринт, восстанавливает его. */
    private void updateSprintReset(ClientPlayerEntity p, long now, LivingEntity aimTarget) {
        if (aimTarget == null) {                 // опция выключена / AimAssist выключен / цель потеряна
            if (phase != IDLE) { log("цель потеряна, восстановление"); restoreSprint(p); }
            return;
        }
        switch (phase) {
            case PRE -> {
                if (now >= resetAt) {
                    if (p.isSprinting()) { stopSprint(p); phase = OFF; phaseAt = now; log("спринт выключен"); }
                    else phase = IDLE;
                }
            }
            case OFF -> {
                holdOff(p);
                if (now - phaseAt > 400) { log("таймаут удара, восстановление"); restoreSprint(p); }
            }
            case HOLD -> {
                holdOff(p);
                if (now >= holdUntil) { log("восстановление спринта"); restoreSprint(p); }
            }
            default -> {}
        }
    }

    private void stopSprint(ClientPlayerEntity p) {
        wasSprinting = true;
        KeyBinding key = mc.options.sprintKey;
        if (mc.options.getSprintToggled().getValue()) {
            // режим "переключатель": setPressed(true) у StickyKeyBinding ПЕРЕКЛЮЧАЕТ состояние, setPressed(false) ничего не делает
            if (key.isPressed()) { key.setPressed(true); keyFlipped = true; }
        } else {
            key.setPressed(false);
            keyCleared = true;
        }
        p.setSprinting(false);
        // сервер узнаёт сразу, а не на следующем тике (иначе удар уйдёт раньше STOP_SPRINTING)
        p.networkHandler.sendPacket(new ClientCommandC2SPacket(p, ClientCommandC2SPacket.Mode.STOP_SPRINTING));
    }

    private void holdOff(ClientPlayerEntity p) {
        if (p.isSprinting()) p.setSprinting(false);
        if (keyCleared) mc.options.sprintKey.setPressed(false);
    }

    private void restoreSprint(ClientPlayerEntity p) {
        phase = IDLE;
        if (keyFlipped) { mc.options.sprintKey.setPressed(true); keyFlipped = false; } // переключаем обратно
        if (keyCleared) { KeyBinding.updatePressedStates(); keyCleared = false; }      // реальное состояние клавиши

        // активное восстановление: ваниль не вернёт спринт без клавиши спринта (двойной тап W, джойстик)
        if (p != null && wasSprinting && !p.isSprinting() && p.input != null && p.input.hasForwardMovement()
                && !p.isUsingItem() && !p.horizontalCollision
                && (p.getHungerManager().getFoodLevel() > 6 || p.getAbilities().allowFlying)) {
            p.setSprinting(true);
        }
        wasSprinting = false;
    }
}
