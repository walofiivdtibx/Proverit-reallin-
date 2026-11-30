package com.reallin;

/**
 * Небольшая HUD-надпись в углу экрана (название клиента + опционально FPS).
 * Рендерится через HudRenderCallback в ReallinClient. Выключен по умолчанию.
 */
public class Watermark extends Module {
    private final Setting.Bool fps = bool("Show FPS", true);
    private final Setting.Mode position = mode("Position", 1, "Top Left", "Top Right", "Bottom Left", "Bottom Right");
    private final Setting.Color col = color("Text Color", 0xFF3C8CFF);

    public Watermark() { super("Watermark", Category.HUD); }

    public boolean showFps() { return fps.value; }
    public String positionName() { return position.get(); }
    public int textColor() { return col.value; }
}
