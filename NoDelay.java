package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.LivingEntity;

import java.lang.reflect.Field;
import java.util.Random;

/**
 * NoDelay (Movement): две независимые группы - задержка прыжка и задержка ПКМ.
 *
 * Как это устроено в ваниле 1.21.4 (всё считается в ТИКАХ, 20 тиков = 1 секунда):
 *  - Прыжок: после прыжка LivingEntity.jumpingCooldown = 10. Пока он > 0, удержание пробела
 *    не прыгает повторно (актуально для коротких прыжков, например по ступенькам).
 *    Отпустил пробел - счётчик сразу сбрасывается в 0.
 *  - ПКМ: после каждого использования MinecraftClient.itemUseCooldown = 4. Пока он > 0,
 *    удержание ПКМ не использует предмет/не ставит блок повторно.
 *  Длительность самого использования (например, жевание еды ~32 тика) - ОТДЕЛЬНАЯ механика
 *  (itemUseTimeLeft), её этот модуль не трогает.
 *
 * Что делает модуль: в конце клиентского тика, сразу после того как ванильный код выставил
 * свежий счётчик (ровно 10 или 4), заменяет его на меньшее значение по процентам из настроек.
 * Клавиши не эмулируются, пакеты не трогаются, лишних потоков нет: игрок сам держит пробел/ПКМ,
 * а ванильная логика сама повторяет действие, когда счётчик дойдёт до 0.
 *
 * Доступ к приватным полям - через рефлексию без миксинов; имена пробуются и для рабочей
 * сборки (intermediary: field_6228 / field_1752), и для среды разработки (названия Yarn).
 */
public class NoDelay extends Module {
    private static final int VANILLA_JUMP_TICKS = 10;
    private static final int VANILLA_USE_TICKS = 4;

    // --- Jump Delay ---
    private final Setting.Bool jumpOn = bool("Enable Jump", true);
    private final Setting.Num jumpDelay = num("Jump Delay", 0, 100, 1, 0, 0, "%");
    private final Setting.Num jumpRand = num("Jump Randomization", 0, 100, 1, 0, 0, "%");
    // --- Use Delay ---
    private final Setting.Bool useOn = bool("Enable Use", true);
    private final Setting.Num useDelay = num("Use Delay", 0, 100, 1, 0, 0, "%");
    private final Setting.Num useRand = num("Use Randomization", 0, 100, 1, 0, 0, "%");

    private static Field jumpField, useField;
    private static boolean resolved;
    private final Random rnd = new Random();

    public NoDelay() { super("NoDelay", Category.MOVEMENT); }

    private static Field find(Class<?> owner, String... names) {
        for (String n : names) {
            try {
                Field f = owner.getDeclaredField(n);
                if (f.getType() != int.class) continue;
                f.setAccessible(true);
                return f;
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return null;
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        jumpField = find(LivingEntity.class, "field_6228", "jumpingCooldown");
        useField = find(MinecraftClient.class, "field_1752", "itemUseCooldown");
    }

    @Override
    protected void onEnable() {
        resolve();
        if (jumpField == null) ModuleManager.msg("§eNoDelay: поле задержки прыжка не найдено - группа Jump не будет работать");
        if (useField == null) ModuleManager.msg("§eNoDelay: поле задержки ПКМ не найдено - группа Use не будет работать");
    }

    // Выключение ничего не восстанавливает вручную: мы лишь уменьшали временные счётчики,
    // клавиши и настройки управления не менялись, дальше ваниль считает как обычно.

    @Override
    public void onTick() {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.currentScreen != null) return;
        resolve();
        try {
            if (jumpOn.value && jumpField != null) shorten(jumpField, p, VANILLA_JUMP_TICKS, jumpDelay.value, jumpRand.value);
            if (useOn.value && useField != null) shorten(useField, mc, VANILLA_USE_TICKS, useDelay.value, useRand.value);
        } catch (IllegalAccessException | RuntimeException e) {
            jumpField = null; // что-то пошло не так - отключаем рефлексию, ваниль работает как обычно
            useField = null;
            ModuleManager.msg("§cNoDelay: ошибка доступа к счётчикам, функция остановлена");
        }
    }

    /**
     * Свежий цикл = счётчик равен ровно ванильному значению (ваниль выставила его в этом тике,
     * а уменьшает только в начале следующего). Новое значение выбирается один раз на цикл.
     */
    private void shorten(Field f, Object owner, int vanilla, double delayPct, double randPct) throws IllegalAccessException {
        if (f.getInt(owner) != vanilla) return;
        int target = pickTicks(vanilla, delayPct, randPct);
        if (target < vanilla) f.setInt(owner, target);
    }

    /** Процент из диапазона [delay; min(100, delay + разброс)] -> тики от ванильной задержки. */
    private int pickTicks(int vanilla, double delayPct, double randPct) {
        double lo = Math.max(0, Math.min(100, delayPct));
        double hi = Math.min(100, lo + Math.max(0, randPct));
        double pct = hi > lo ? lo + rnd.nextDouble() * (hi - lo) : lo;
        return (int) Math.round(vanilla * pct / 100.0);
    }
}
