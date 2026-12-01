package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

/**
 * Единая точка отрисовки текста клиента. Использует шрифт Inter (reallin:ui / reallin:ui_bold),
 * который кладётся в ресурсы при сборке (см. build.gradle). Если шрифт не загрузился,
 * Minecraft сам подставит стандартный (в ui.json стоит запасной провайдер).
 * Координата Y у всех draw-методов - ЦЕНТР строки по вертикали, поэтому выравнивание
 * в строках/кнопках получается ровным без ручных поправок.
 */
final class Fonts {
    private Fonts() {}

    static final Identifier UI = Identifier.of("reallin", "ui");
    static final Identifier UI_BOLD = Identifier.of("reallin", "ui_bold");
    private static final Style REG = Style.EMPTY.withFont(UI);
    private static final Style BOLD = Style.EMPTY.withFont(UI_BOLD);

    /** Малый, основной и заголовочный размеры. */
    static final float SM = 0.92f, MD = 1.1f, LG = 1.4f;

    private static TextRenderer tr() { return MinecraftClient.getInstance().textRenderer; }

    static Text text(String s, boolean bold) { return Text.literal(s).setStyle(bold ? BOLD : REG); }

    static int width(String s, boolean bold, float scale) {
        if (s == null || s.isEmpty()) return 0;
        return Math.round(tr().getWidth(text(s, bold)) * scale);
    }

    static int width(String s, float scale) { return width(s, false, scale); }

    static void draw(DrawContext c, String s, int x, int cy, int color, boolean bold, float scale, boolean shadow) {
        if (s == null || s.isEmpty()) return;
        int ty = Math.round(cy - 3.5f * scale);
        c.getMatrices().push();
        c.getMatrices().translate((float) x, (float) ty, 0f);
        c.getMatrices().scale(scale, scale, 1f);
        c.drawText(tr(), text(s, bold), 0, 0, color, shadow);
        c.getMatrices().pop();
    }

    static void drawRight(DrawContext c, String s, int right, int cy, int color, boolean bold, float scale, boolean shadow) {
        draw(c, s, right - width(s, bold, scale), cy, color, bold, scale, shadow);
    }

    static void drawCentered(DrawContext c, String s, int cx, int cy, int color, boolean bold, float scale, boolean shadow) {
        draw(c, s, cx - width(s, bold, scale) / 2, cy, color, bold, scale, shadow);
    }

    /** Обрезает строку с многоточием, чтобы она влезла в maxW. */
    static String trim(String s, int maxW, boolean bold, float scale) {
        if (s == null) return "";
        if (width(s, bold, scale) <= maxW) return s;
        String ell = "...";
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (width(s.substring(0, mid) + ell, bold, scale) <= maxW) lo = mid; else hi = mid - 1;
        }
        return lo <= 0 ? ell : s.substring(0, lo) + ell;
    }
}
