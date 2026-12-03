package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.util.Base64;

/**
 * Единая точка отрисовки текста клиента. Шрифт Inter зашит в код (FontData.java) как растровые атласы
 * нескольких размеров и рисуется как обычные текстуры - так же, как портрет и иконки из Assets.
 * От ресурс-паков, папок assets и build.gradle НЕ зависит. Размер атласа подбирается под реальный
 * размер в пикселях экрана, поэтому текст чёткий при любом GUI Scale. Если атлас не загрузится -
 * автоматически рисуется ванильный шрифт.
 * Координата Y у draw-методов - ЦЕНТР строки по вертикали.
 */
final class Fonts {
    private Fonts() {}

    /** Малый, основной и заголовочный размеры. */
    static final float SM = 0.92f, MD = 1.1f, LG = 1.4f;

    private static final int[] INDEX = new int[65536];
    private static final int ROWS = (FontData.CHARS.length() + FontData.COLS - 1) / FontData.COLS;
    private static final Identifier[][] IDS = new Identifier[2][FontData.EMS.length];
    private static final boolean[][] FAILED = new boolean[2][FontData.EMS.length];

    static {
        java.util.Arrays.fill(INDEX, -1);
        for (int i = 0; i < FontData.CHARS.length(); i++) INDEX[FontData.CHARS.charAt(i)] = i;
    }

    private static TextRenderer tr() { return MinecraftClient.getInstance().textRenderer; }

    private static int idx(char ch) {
        int i = INDEX[ch];
        return i >= 0 ? i : INDEX['?'];
    }

    private static Identifier atlas(boolean bold, int si) {
        int b = bold ? 1 : 0;
        if (IDS[b][si] != null) return IDS[b][si];
        if (FAILED[b][si]) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(FontData.png(b, si));
            NativeImage img = NativeImage.read(new ByteArrayInputStream(bytes));
            NativeImageBackedTexture tex = new NativeImageBackedTexture(img);
            Identifier id = Identifier.of("reallin", "dynamic/font_" + b + "_" + si);
            MinecraftClient.getInstance().getTextureManager().registerTexture(id, tex);
            IDS[b][si] = id;
            return id;
        } catch (Throwable e) {
            FAILED[b][si] = true;
            return null;
        }
    }

    private static boolean usable() { return atlas(false, 3) != null; }

    private static Text vanilla(String s, boolean bold) {
        return Text.literal(s).setStyle(bold ? Style.EMPTY.withBold(true) : Style.EMPTY);
    }

    static int width(String s, boolean bold, float scale) {
        if (s == null || s.isEmpty()) return 0;
        if (!usable()) return Math.round(tr().getWidth(vanilla(s, bold)) * scale);
        float[] adv = bold ? FontData.ADV1 : FontData.ADV0;
        float w = 0;
        for (int i = 0; i < s.length(); i++) w += adv[idx(s.charAt(i))];
        return Math.round(w * 10f * scale);
    }

    static int width(String s, float scale) { return width(s, false, scale); }

    // ln(EM) считаются один раз; ln(em/want) = ln(em) - ln(want), поэтому на вызов остаётся один Math.log
    private static final double[] LOG_EMS = new double[FontData.EMS.length];
    static { for (int i = 0; i < LOG_EMS.length; i++) LOG_EMS[i] = Math.log(FontData.EMS[i]); }
    private static double lastWant = -1;
    private static int lastPick;

    private static int pick(double wantEm) {
        if (wantEm == lastWant) return lastPick; // размер почти всегда один и тот же весь кадр
        double lw = Math.log(wantEm);
        int best = 0;
        double bestErr = Double.MAX_VALUE;
        for (int i = 0; i < LOG_EMS.length; i++) {
            double err = Math.abs(LOG_EMS[i] - lw);
            if (err < bestErr) { bestErr = err; best = i; }
        }
        lastWant = wantEm;
        lastPick = best;
        return best;
    }

    static void draw(DrawContext c, String s, int x, int cy, int color, boolean bold, float scale, boolean shadow) {
        if (s == null || s.isEmpty()) return;
        if ((color >>> 24) == 0) color |= 0xFF000000;

        if (!usable()) {
            c.getMatrices().push();
            c.getMatrices().translate((float) x, (float) Math.round(cy - 3.5f * scale), 0f);
            c.getMatrices().scale(scale, scale, 1f);
            c.drawText(tr(), vanilla(s, bold), 0, 0, color, shadow);
            c.getMatrices().pop();
            return;
        }

        float emUnits = 10f * scale;
        double dev = MinecraftClient.getInstance().getWindow().getScaleFactor()
                * Math.abs(c.getMatrices().peek().getPositionMatrix().m00());
        int si = pick(emUnits * Math.max(0.1, dev));
        Identifier id = atlas(bold, si);
        if (id == null) return;

        int[] m = FontData.META[si];
        int em = FontData.EMS[si], cw = m[0], chh = m[1], base = m[2], pad = m[3];
        float u = emUnits / em;
        int top = -(base - Math.round(0.3635f * em));
        int texW = FontData.COLS * cw, texH = ROWS * chh;
        float[] adv = bold ? FontData.ADV1 : FontData.ADV0;

        c.getMatrices().push();
        c.getMatrices().translate((float) x, (float) cy, 0f);
        c.getMatrices().scale(u, u, 1f);
        if (shadow) pass(c, s, id, adv, em, cw, chh, pad, top + 1, texW, texH, 1, (color & 0xFF000000) | 0x00101018);
        pass(c, s, id, adv, em, cw, chh, pad, top, texW, texH, 0, color);
        c.getMatrices().pop();
    }

    private static void pass(DrawContext c, String s, Identifier id, float[] adv, int em, int cw, int chh, int pad,
                             int top, int texW, int texH, int ox, int color) {
        float pen = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int gi = idx(ch);
            if (ch != ' ') {
                int cellX = (gi % FontData.COLS) * cw, cellY = (gi / FontData.COLS) * chh;
                c.drawTexture(RenderLayer::getGuiTextured, id, Math.round(pen) - pad + ox, top,
                        (float) cellX, (float) cellY, cw, chh, cw, chh, texW, texH, color);
            }
            pen += adv[gi] * em;
        }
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
