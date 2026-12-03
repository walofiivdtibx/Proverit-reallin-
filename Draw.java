package com.reallin;

import net.minecraft.client.gui.DrawContext;

/** Общие примитивы рисования: скруглённые прямоугольники, градиенты, рамки, тени, стрелки. */
final class Draw {
    private Draw() {}

    static int ch(int c, int shift) { return (c >> shift) & 0xFF; }

    /** Линейная интерполяция ARGB (включая альфу). */
    static int lerp(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int r = 0;
        for (int s = 0; s <= 24; s += 8) r |= ((ch(a, s) + Math.round((ch(b, s) - ch(a, s)) * t)) & 0xFF) << s;
        return r;
    }

    static int alpha(int argb, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (argb & 0x00FFFFFF); }

    /** Умножает альфу цвета на коэффициент. */
    static int mulAlpha(int argb, float f) { return alpha(argb, Math.round(((argb >>> 24) & 0xFF) * f)); }

    private static int clampR(int w, int h, int r) { return Math.max(0, Math.min(r, Math.min(w, h) / 2)); }

    /** Таблицы отступов скругления по радиусу: раньше sqrt считался заново для каждой строки каждой фигуры каждый кадр. */
    private static final int[][] INSET = new int[32][];

    private static int inset(int r, int i) {
        if (r < INSET.length && i >= 0 && i < r) {
            int[] t = INSET[r];
            if (t == null) {
                t = new int[r];
                for (int k = 0; k < r; k++) t[k] = calcInset(r, k);
                INSET[r] = t;
            }
            return t[i];
        }
        return calcInset(r, i);
    }

    private static int calcInset(int r, int i) {
        double dy = r - i - 0.5;
        return r - (int) Math.round(Math.sqrt(r * r - dy * dy));
    }

    static void rrect(DrawContext c, int x, int y, int w, int h, int r, int col) {
        r = clampR(w, h, r);
        if (r <= 0) { c.fill(x, y, x + w, y + h, col); return; }
        c.fill(x, y + r, x + w, y + h - r, col);
        for (int i = 0; i < r; i++) {
            int in = inset(r, i);
            c.fill(x + in, y + i, x + w - in, y + i + 1, col);
            c.fill(x + in, y + h - 1 - i, x + w - in, y + h - i, col);
        }
    }

    /** Скруглённый прямоугольник с вертикальным градиентом. */
    static void rrectV(DrawContext c, int x, int y, int w, int h, int r, int top, int bottom) {
        if (h <= 0) return;
        r = clampR(w, h, r);
        float div = h <= 1 ? 1f : (float) (h - 1);
        // скруглённые края - по строке (у каждой свой отступ), прямая середина - ОДНИМ градиентным прямоугольником.
        // Раньше на каждую строку высоты шёл отдельный fill (панель Click GUI = 600+ вызовов за кадр).
        for (int i = 0; i < r; i++) {
            int in = inset(r, i);
            c.fill(x + in, y + i, x + w - in, y + i + 1, lerp(top, bottom, i / div));
            int j = h - 1 - i;
            c.fill(x + in, y + j, x + w - in, y + j + 1, lerp(top, bottom, j / div));
        }
        if (h - r > r) c.fillGradient(x, y + r, x + w, y + h - r, lerp(top, bottom, r / div), lerp(top, bottom, (h - r - 1) / div));
    }

    /** Горизонтальный градиент (для линий-акцентов). */
    static void rectH(DrawContext c, int x, int y, int w, int h, int left, int right) {
        if (w <= 0) return;
        int n = Math.max(1, Math.min(w, 48));
        for (int i = 0; i < n; i++) {
            int x1 = x + w * i / n, x2 = x + w * (i + 1) / n;
            if (x2 > x1) c.fill(x1, y, x2, y + h, lerp(left, right, n == 1 ? 0f : i / (float) (n - 1)));
        }
    }

    /** Рамка 1px по скруглённому контуру (внутри не закрашивает). */
    static void border(DrawContext c, int x, int y, int w, int h, int r, int col) {
        r = clampR(w, h, r);
        if (r <= 0) {
            c.fill(x, y, x + w, y + 1, col); c.fill(x, y + h - 1, x + w, y + h, col);
            c.fill(x, y + 1, x + 1, y + h - 1, col); c.fill(x + w - 1, y + 1, x + w, y + h - 1, col);
            return;
        }
        int in0 = inset(r, 0);
        c.fill(x + in0, y, x + w - in0, y + 1, col);
        c.fill(x + in0, y + h - 1, x + w - in0, y + h, col);
        for (int i = 1; i < r; i++) {
            int in = inset(r, i), prev = inset(r, i - 1);
            int run = Math.max(in + 1, prev);
            c.fill(x + in, y + i, x + run, y + i + 1, col);
            c.fill(x + w - run, y + i, x + w - in, y + i + 1, col);
            c.fill(x + in, y + h - 1 - i, x + run, y + h - i, col);
            c.fill(x + w - run, y + h - 1 - i, x + w - in, y + h - i, col);
        }
        c.fill(x, y + r, x + 1, y + h - r, col);
        c.fill(x + w - 1, y + r, x + w, y + h - r, col);
    }

    /** Мягкая тень под карточкой. */
    static void shadow(DrawContext c, int x, int y, int w, int h, int r, int layers, int layerAlpha) {
        for (int i = layers; i >= 1; i--) rrect(c, x - i, y - i + 2, w + i * 2, h + i * 2, r + i, layerAlpha << 24);
    }

    /** Закрашенный треугольник. dir: 0 вправо, 1 влево, 2 вниз, 3 вверх. s - нечётный размер основания. */
    static void tri(DrawContext c, int x, int y, int s, int dir, int col) {
        int half = s / 2;
        for (int k = 0; k <= half; k++) {
            switch (dir) {
                case 0 -> c.fill(x + k, y + k, x + k + 1, y + s - k, col);
                case 1 -> c.fill(x + half - k, y + k, x + half - k + 1, y + s - k, col);
                case 2 -> c.fill(x + k, y + k, x + s - k, y + k + 1, col);
                default -> c.fill(x + k, y + half - k, x + s - k, y + half - k + 1, col);
            }
        }
    }
}
