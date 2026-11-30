package com.reallin;

/**
 * Поднимает гамму до ванильного максимума, пока модуль включён, и возвращает прежнее
 * значение при выключении. Это честный предел без миксинов: Minecraft сам не позволяет
 * гамме выйти за 1.0 (слайдер "Bright") через обычные настройки. Полный fullbright,
 * который полностью освещает тёмные пещеры, требует миксин в LightmapTextureManager -
 * в проекте миксины ещё не настроены, это можно добавить отдельным шагом.
 */
public class Fullbright extends Module {
    private double saved = 1.0;
    private boolean captured;

    public Fullbright() { super("Fullbright", Category.VISUALS); }

    @Override
    protected void onEnable() {
        if (mc.options == null) return; // ещё не создано - onTick() применит гамму чуть позже сам
        saved = mc.options.getGamma().getValue();
        captured = true;
        apply();
    }

    @Override
    protected void onDisable() {
        if (captured) mc.options.getGamma().setValue(saved);
        captured = false;
    }

    @Override
    public void onTick() { apply(); } // держим значение, даже если что-то другое его перезапишет

    private void apply() {
        if (mc.options == null) return;
        if (!captured) { saved = mc.options.getGamma().getValue(); captured = true; }
        if (mc.options.getGamma().getValue() != 1.0) mc.options.getGamma().setValue(1.0);
    }
}
