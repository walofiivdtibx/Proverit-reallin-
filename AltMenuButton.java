package com.reallin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;

/** Кнопка "Alt Manager" в главном меню. Рисуется тем же стилем, что и карточки ClickGUI. */
final class AltMenuButton extends ClickableWidget {
    private final Runnable action;
    private float hover;
    private long lastNs;

    AltMenuButton(int x, int y, int w, int h, Runnable action) {
        super(x, y, w, h, Text.literal("Alt Manager"));
        this.action = action;
    }

    @Override
    public void onClick(double mouseX, double mouseY) { action.run(); }

    @Override
    protected void renderWidget(DrawContext c, int mouseX, int mouseY, float delta) {
        InterfaceModule ui = ReallinClient.modules.interfaceModule;
        int accent = ui.accent.value | 0xFF000000;
        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0f : Math.min(0.05f, (now - lastNs) / 1.0e9f);
        lastNs = now;
        float target = isHovered() ? 1f : 0f;
        hover = ui.animations.value ? hover + (target - hover) * Math.min(1f, dt * 14f) : target;

        int x = getX(), y = getY(), w = getWidth(), h = getHeight();
        Draw.rrectV(c, x, y, w, h, 7, Draw.lerp(0xE6141C34, 0xE61C2646, hover), 0xE60E1426);
        Draw.border(c, x, y, w, h, 7, Draw.lerp(0x2CFFFFFF, Draw.alpha(accent, 200), hover));
        if (hover > 0.02f) Draw.rrect(c, x, y, w, h, 7, Draw.alpha(accent, Math.round(26 * hover)));
        Draw.rrect(c, x + 6, y + 5, 3, h - 10, 1, accent);
        Fonts.drawCentered(c, "Alt Manager", x + w / 2, y + h / 2, Draw.lerp(0xFFD5DCEC, 0xFFFFFFFF, hover), true, Fonts.MD, false);
    }

    @Override
    protected void appendClickableNarrations(NarrationMessageBuilder builder) { appendDefaultNarrations(builder); }
}
