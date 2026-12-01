package com.reallin;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;

/**
 * Fullbright без миксинов.
 *  - Night Vision (по умолчанию): клиентский бесконечный эффект ночного зрения. Сервер о нём не знает,
 *    иконка в ванильном HUD скрыта, в нашем списке эффектов он тоже не показывается.
 *    Каждый тик проверяем, что эффект на месте (после респавна / смены мира он применяется заново).
 *  - Gamma: только ванильный максимум гаммы (1.0) - как было раньше, слабый эффект.
 * Прежняя версия ставила только гамму 1.0 - это потолок ванили, поэтому визуально "не работало".
 */
public class Fullbright extends Module {
    private final Setting.Mode mode = mode("Mode", 0, "Night Vision", "Gamma");

    private double saved = 0.5;
    private boolean captured;

    public Fullbright() { super("Fullbright", Category.VISUALS); }

    @Override
    protected void onEnable() {
        if (mc.options == null) return; // ещё не создано - onTick() применит всё чуть позже сам
        capture();
        apply();
    }

    @Override
    protected void onDisable() {
        if (captured && mc.options != null) mc.options.getGamma().setValue(saved);
        captured = false;
        removeEffect();
    }

    @Override
    public void onTick() { apply(); }

    /** Наш ли это эффект (чтобы HUD его не показывал). */
    public boolean isOwnEffect(StatusEffectInstance e) {
        return isEnabled() && e.isInfinite() && e.getEffectType().equals(StatusEffects.NIGHT_VISION);
    }

    private void capture() {
        if (captured || mc.options == null) return;
        saved = mc.options.getGamma().getValue();
        captured = true;
    }

    private void apply() {
        if (mc.options == null) return;
        capture();
        if (mc.options.getGamma().getValue() != 1.0) mc.options.getGamma().setValue(1.0);

        ClientPlayerEntity p = mc.player;
        if (p == null) return;
        if (mode.is("Night Vision")) {
            if (p.getStatusEffect(StatusEffects.NIGHT_VISION) == null) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, StatusEffectInstance.INFINITE, 0, false, false, false));
            }
        } else {
            removeEffect();
        }
    }

    private void removeEffect() {
        ClientPlayerEntity p = mc.player;
        if (p == null) return;
        StatusEffectInstance cur = p.getStatusEffect(StatusEffects.NIGHT_VISION);
        if (cur != null && cur.isInfinite()) p.removeStatusEffect(StatusEffects.NIGHT_VISION);
    }
}
