package com.reallin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Click GUI: сайдбар (лого, вкладки, портрет) + контент вкладки.
 * Main показывает все категории (Combat / Movement / Visuals / Others), пустые - с заглушкой.
 * ЛКМ по карточке модуля - вкл/выкл, ПКМ или стрелка справа - настройки, СКМ - назначить бинд.
 * Весь текст рисуется через Fonts (Inter), геометрия - через Draw.
 */
public class ClickGuiScreen extends Screen {
    private enum Tab { MAIN, CONFIG, HUD, PROFILES, ABOUT }

    private static final Module.Category[] COLS =
            { Module.Category.COMBAT, Module.Category.MOVEMENT, Module.Category.VISUALS, Module.Category.OTHERS };
    private static final String[] COL_TITLES = { "Combat", "Movement", "Visuals", "Others" };
    private static final String[] COL_ICONS = { "icon_combat", "icon_movement", "icon_visuals", "icon_others" };
    private static final String[] COL_ICON_B64 = { Assets.ICON_COMBAT, Assets.ICON_MOVEMENT, Assets.ICON_VISUALS, Assets.ICON_OTHERS };

    private static final String[] NAV_LABELS = { "Main", "Config", "HUD", "Profiles", "About" };
    private static final Tab[] NAV_TABS = { Tab.MAIN, Tab.CONFIG, Tab.HUD, Tab.PROFILES, Tab.ABOUT };

    private static final int PANEL_W = 1000, PANEL_H = 620, MARGIN = 16;
    private static final int SIDEBAR_W = 164, STATUS_H = 28, PAD = 16, COL_GAP = 16;
    private static final int HEADER_H = 32, MOD_GAP = 10, OPEN_EXTRA = 10;
    private static final int ROW_BOOL = 28, ROW_NUM = 42, ROW_MODE = 32, ROW_COLOR = 32;

    private static final float S_BODY = Fonts.MD, S_SMALL = Fonts.SM, S_TITLE = Fonts.LG;
    private static final int TXT = 0xFFF2F5FB, TXT2 = 0xFFB4BED3, TXT3 = 0xFF7A869F, AMBER = 0xFFFFC55C, RED = 0xFFFF5C7A;

    private static final int[] PALETTE = {
            0xFF3C8CFF, 0xFF4FD1E8, 0xFF8A5CFF, 0xFF5CFF8A, 0xFFFF5C7A, 0xFFFFC55C
    };

    private record Hit(int x, int y, int w, int h, int kind, Object ref) {
        boolean in(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    private record ScrollRect(Object key, int x, int y, int w, int h, int maxScroll) {}

    private record ColorPick(Setting.Color col, int rgb) {}

    // значения анимаций хранятся в float[1], а ключи (строки) строятся один раз:
    // раньше каждый кадр на каждую карточку шла конкатенация строк и упаковка Float (мусор в кадре рендера)
    private final Map<Object, float[]> anim = new HashMap<>();
    private final Map<Object, String[]> modKeys = new HashMap<>();
    private final Map<Object, String> numKeys = new HashMap<>();
    private static final String[] NAV_KEY = { "nav#0", "nav#1", "nav#2", "nav#3", "nav#4" };
    private static final String[] NAV_HOV_KEY = { "navh#0", "navh#1", "navh#2", "navh#3", "navh#4" };
    private final List<Hit> hits = new ArrayList<>();
    private final List<ScrollRect> scrollRects = new ArrayList<>();
    private final Map<Object, Float> scroll = new HashMap<>();
    private final Object profileScrollKey = new Object();
    private final Set<Module> expanded = new HashSet<>();

    private Tab tab = Tab.MAIN;
    private Module listening;
    private Setting.Num dragging;
    private int dragX, dragW;
    private double hoverX = -9999, hoverY = -9999;

    public ClickGuiScreen() { super(Text.literal(ReallinClient.NAME)); }

    @Override public boolean shouldPause() { return false; }
    @Override public void removed() { ReallinClient.modules.save(); }

    private InterfaceModule ui() { return ReallinClient.modules.interfaceModule; }
    private boolean animated() { return ui().animations.value; }
    private int accent() { return ui().accent.value | 0xFF000000; }
    private float op() { return (float) (ui().opacity.value / 100.0); }

    // ---------- вспомогательное ----------
    private float anim(Object k, float target) {
        float[] a = anim.get(k);
        if (a == null) { a = new float[] { target }; anim.put(k, a); }
        if (!animated()) { a[0] = target; return target; }
        float v = a[0];
        v += (target - v) * 0.28f;
        if (Math.abs(target - v) < 0.005f) v = target;
        a[0] = v;
        return v;
    }

    private String[] modKey(Module m) {
        String[] r = modKeys.get(m);
        if (r == null) { int h = System.identityHashCode(m); r = new String[] { "card#" + h, "hov#" + h }; modKeys.put(m, r); }
        return r;
    }

    private String numKey(Setting s) {
        String r = numKeys.get(s);
        if (r == null) { r = "num#" + System.identityHashCode(s); numKeys.put(s, r); }
        return r;
    }

    private boolean hover(int x, int y, int w, int h) { return hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h; }

    private void icon(DrawContext c, String key, String base64, int x, int y, int size, int tint) {
        Identifier id = DynamicTextures.get(key, base64);
        if (id == null) return;
        int tw = DynamicTextures.width(key, size), th = DynamicTextures.height(key, size);
        c.drawTexture(RenderLayer::getGuiTextured, id, x, y, 0, 0, size, size, tw, th, tw, th, tint);
    }

private static String settingLabel(String name) {
        return switch (name) {
            case "Mobs" -> "Мобы";
            case "Monsters" -> "Монстры";
            case "Players" -> "Игроки";
            case "Rotation" -> "Режим поворота";
            case "Rage Multiplier" -> "Множитель Rage";
            case "Horizontal Speed" -> "Скорость по горизонтали";
            case "Vertical Speed" -> "Скорость по вертикали";
            case "Combined Speed" -> "Общая скорость";
            case "Shake Strength" -> "Сила шейка";
            case "Shake Horizontal" -> "Горизонтальный шейк";
            case "Shake Vertical" -> "Вертикальный шейк";
            case "Speed Variation" -> "Разброс скорости";
            case "Target Distance" -> "Дистанция цели";
            case "Through Walls" -> "Сквозь стены";
            case "Target FOV" -> "Угол обзора цели";
            case "Sprint Reset" -> "Сброс спринта";
            case "Reset Delay" -> "Задержка сброса";
            case "Resume Delay" -> "Задержка восстановления";
            case "Enable Miss Chance" -> "Включить шанс промаха";
            case "Miss Chance" -> "Шанс промаха";
            case "Smart Crits" -> "Умные криты";
            case "Randomize Attack Speed" -> "Случайная задержка атаки";
            case "Attack Delay" -> "Задержка атаки";
            case "Only While Jumping" -> "Только в прыжке";
            case "Show Client Name" -> "Название клиента";
            case "Show Player Nick" -> "Игровой ник";
            case "Show System Time" -> "Системное время";
            case "Show Server Ping" -> "Пинг сервера";
            case "Show FPS" -> "Показывать FPS";
            case "GUI Scale" -> "Масштаб GUI";
            case "Opacity" -> "Прозрачность";
            case "Animations" -> "Анимации";
            case "Blur" -> "Затемнение фона";
            case "Accent Color" -> "Цвет темы";
            case "HUD Opacity" -> "Прозрачность HUD";
            case "HUD Scale" -> "Масштаб HUD";
            case "Mode" -> "Режим";
            case "Enable Jump" -> "Прыжок: включить";
            case "Jump Delay" -> "Прыжок: задержка";
            case "Jump Randomization" -> "Прыжок: разброс";
            case "Enable Use" -> "ПКМ: включить";
            case "Use Delay" -> "ПКМ: задержка";
            case "Use Randomization" -> "ПКМ: разброс";
            case "Text Color" -> "Цвет текста";
            case "RGB Glow" -> "RGB-свечение";
            case "RGB Speed" -> "Скорость RGB";
            default -> name;
        };
    }

    private static int rowH(Setting s) {
        if (s instanceof Setting.Num) return ROW_NUM;
        if (s instanceof Setting.Mode) return ROW_MODE;
        if (s instanceof Setting.Color) return ROW_COLOR;
        return ROW_BOOL;
    }

    private static int settingsHeight(Module m) {
        int h = 0;
        for (Setting s : m.settings) h += rowH(s);
        return h;
    }

    private int cardHeight(Module m) {
        return HEADER_H + (expanded.contains(m) && !m.settings.isEmpty() ? OPEN_EXTRA + settingsHeight(m) : 0);
    }

    private void addHit(int x, int y, int w, int h, int kind, Object ref, int clipT, int clipB) {
        int y1 = Math.max(y, clipT), y2 = Math.min(y + h, clipB);
        if (y2 > y1) hits.add(new Hit(x, y1, w, y2 - y1, kind, ref));
    }

    private double[] toLogical(double mx, double my) {
        float s = (float) ui().scale.value;
        double px = width / 2.0, py = height / 2.0;
        return new double[] { px + (mx - px) / s, py + (my - py) / s };
    }

    // ---------- render ----------
    @Override
    public void render(DrawContext c, int rawMx, int rawMy, float delta) {
        float scale = (float) ui().scale.value;
        double[] log = toLogical(rawMx, rawMy);
        hoverX = log[0]; hoverY = log[1];

        hits.clear();
        scrollRects.clear();

        boolean blur = ui().blur.value;
        c.fillGradient(0, 0, width, height, blur ? 0xC8060912 : 0x8C060912, blur ? 0xEC040610 : 0xCC040610);

        c.getMatrices().push();
        c.getMatrices().translate(width / 2.0, height / 2.0, 0);
        c.getMatrices().scale(scale, scale, 1f);
        c.getMatrices().translate(-width / 2.0, -height / 2.0, 0);

        int accent = accent();
        float op = op();

        // панель подгоняется под экран с учётом GUI Scale, чтобы не вылезать за края
        int pw = Math.min(PANEL_W, Math.round(width / scale) - MARGIN * 2);
        int ph = Math.min(PANEL_H, Math.round(height / scale) - MARGIN * 2);
        int px = (width - pw) / 2, py = (height - ph) / 2;

        Draw.shadow(c, px, py, pw, ph, 14, 6, 10);
        Draw.rrectV(c, px, py, pw, ph, 14, Draw.mulAlpha(0xFF111831, 0.45f + 0.55f * op), Draw.mulAlpha(0xFF070A15, 0.45f + 0.55f * op));
        Draw.border(c, px, py, pw, ph, 14, 0x24FFFFFF);
        int half = (pw - 40) / 2;
        Draw.rectH(c, px + 20, py, half, 2, Draw.alpha(accent, 0), Draw.alpha(accent, 220));
        Draw.rectH(c, px + 20 + half, py, pw - 40 - half, 2, Draw.alpha(accent, 220), Draw.alpha(accent, 0));

        int bodyTop = py + PAD, bodyBottom = py + ph - STATUS_H - 4;
        int bodyLeft = px + PAD, bodyRight = px + pw - PAD;

        sidebar(c, bodyLeft, bodyTop, SIDEBAR_W, bodyBottom - bodyTop, accent, op);

        int contentX = bodyLeft + SIDEBAR_W + PAD;
        int contentW = bodyRight - contentX, contentH = bodyBottom - bodyTop;
        switch (tab) {
            case MAIN -> {
                List<Integer> idx = new ArrayList<>();
                for (int i = 0; i < COLS.length; i++) idx.add(i); // все категории всегда видны (Movement/Others под будущие модули)
                int n = Math.max(1, idx.size());
                int colW = (contentW - COL_GAP * (n - 1)) / n;
                int cx = contentX;
                for (int i : idx) {
                    column(c, COLS[i], COL_TITLES[i], COL_ICONS[i], COL_ICON_B64[i], cx, bodyTop, colW, contentH, accent, op);
                    cx += colW + COL_GAP;
                }
            }
            case HUD -> column(c, Module.Category.HUD, "HUD", null, null, contentX, bodyTop, Math.min(contentW, 460), contentH, accent, op);
            case CONFIG -> configPanel(c, contentX, bodyTop, contentW, contentH, accent, op);
            case PROFILES -> profilesPanel(c, contentX, bodyTop, contentW, contentH, accent, op);
            case ABOUT -> aboutPanel(c, contentX, bodyTop, contentW, contentH, accent);
        }

        // статус-бар
        int sy = py + ph - STATUS_H;
        c.fill(px + 14, sy, px + pw - 14, sy + 1, 0x16FFFFFF);
        int cy = sy + STATUS_H / 2 + 1;
        Draw.rrect(c, px + 20, cy - 3, 6, 6, 3, accent);
        Fonts.draw(c, "Minecraft 1.21.4", px + 33, cy, TXT3, false, S_SMALL, false);
        String right = ReallinClient.NAME;
        Fonts.drawRight(c, right, px + pw - 20, cy, TXT3, false, S_SMALL, false);
        String hint = listening != null
                ? "Нажми клавишу для бинда   -   Esc / Delete: снять бинд"
                : "ЛКМ: вкл/выкл     ПКМ: настройки     СКМ: бинд     Колесо: прокрутка     Esc: закрыть";
        int hintMax = pw - 33 - 130 - 40 - Fonts.width("Minecraft 1.21.4", false, S_SMALL);
        if (hintMax > 200) Fonts.drawCentered(c, Fonts.trim(hint, hintMax, false, S_SMALL), px + pw / 2, cy, listening != null ? AMBER : TXT3, false, S_SMALL, false);

        c.getMatrices().pop();
    }

    private void sidebar(DrawContext c, int x, int y, int w, int h, int accent, float op) {
        Draw.rrectV(c, x, y, w, h, 12, Draw.mulAlpha(0xFF121A33, 0.4f + 0.6f * op), Draw.mulAlpha(0xFF0A0F20, 0.4f + 0.6f * op));
        Draw.border(c, x, y, w, h, 12, 0x14FFFFFF);

        // лого
        int lx = x + 14, ly = y + 14;
        Draw.rrect(c, lx - 2, ly - 2, 36, 36, 11, Draw.alpha(accent, 40));
        Draw.rrectV(c, lx, ly, 32, 32, 9, Draw.lerp(accent, 0xFFFFFFFF, 0.25f), accent);
        Fonts.drawCentered(c, "R", lx + 16, ly + 16, 0xFFFFFFFF, true, 1.5f, false);
        Fonts.draw(c, "Reallin", lx + 42, ly + 9, TXT, true, 1.3f, false);
        Fonts.draw(c, "Client v0.1.0", lx + 42, ly + 24, TXT3, false, S_SMALL, false);

        int ty = y + 62;
        c.fill(x + 14, ty, x + w - 14, ty + 1, 0x18FFFFFF);
        ty += 12;

        for (int i = 0; i < NAV_LABELS.length; i++) {
            boolean active = tab == NAV_TABS[i];
            int rh = 32;
            boolean hov = hover(x + 10, ty, w - 20, rh);
            float t = anim(NAV_KEY[i], active ? 1f : 0f);
            float ht = anim(NAV_HOV_KEY[i], hov ? 1f : 0f);
            if (t > 0.02f) Draw.rrect(c, x + 8, ty - 2, w - 16, rh + 4, 10, Draw.alpha(accent, Math.round(26 * t)));
            int bg = Draw.lerp(Draw.alpha(0xFFFFFF, Math.round(10 * ht)), Draw.alpha(accent, 56), t);
            if ((bg >>> 24) > 0) Draw.rrect(c, x + 10, ty, w - 20, rh, 8, bg);
            if (active) Draw.rrect(c, x + 10, ty + 7, 3, rh - 14, 1, accent);
            Fonts.draw(c, NAV_LABELS[i], x + 24, ty + rh / 2, active ? TXT : Draw.lerp(TXT2, TXT, ht), active, S_BODY, false);
            hits.add(new Hit(x + 10, ty, w - 20, rh, 11, NAV_TABS[i]));
            ty += rh + 4;
        }

        ty += 6;
        c.fill(x + 14, ty, x + w - 14, ty + 1, 0x14FFFFFF);
        ty += 10;

        Identifier portrait = DynamicTextures.get("portrait", Assets.PORTRAIT);
        int availW = w - 18, availH = Math.max(0, (y + h - 8) - ty);
        if (portrait != null && availW > 10 && availH > 10) {
            int pw0 = DynamicTextures.width("portrait", 229), ph0 = DynamicTextures.height("portrait", 287);
            float ratio = (float) pw0 / ph0;
            int dw = availW, dh = Math.round(dw / ratio);
            if (dh > availH) { dh = availH; dw = Math.round(dh * ratio); }
            int ix = x + 9 + (availW - dw) / 2;
            int iy = y + h - 8 - dh;
            c.enableScissor(x, ty, x + w, y + h - 6);
            c.drawTexture(RenderLayer::getGuiTextured, portrait, ix, iy, 0, 0, dw, dh, pw0, ph0, pw0, ph0);
            c.disableScissor();
        }
    }

    private void pageHeader(DrawContext c, String title, String sub, int x, int y, int w) {
        Fonts.draw(c, title, x, y + 11, TXT, true, S_TITLE, false);
        if (sub != null) Fonts.drawRight(c, sub, x + w, y + 11, TXT3, false, S_SMALL, false);
        c.fill(x, y + 28, x + w, y + 29, 0x1AFFFFFF);
    }

    private void column(DrawContext c, Module.Category cat, String title, String iconKey, String iconB64,
                        int x, int y, int w, int maxH, int accent, float op) {
        List<Module> mods = ReallinClient.modules.byCategory(cat);
        int tx = x;
        if (iconKey != null) { icon(c, iconKey, iconB64, x, y + 2, 20, accent); tx = x + 28; }
        Fonts.draw(c, title, tx, y + 11, TXT, true, S_TITLE, false);
        Fonts.drawRight(c, mods.size() + (mods.size() == 1 ? " модуль" : " модулей"), x + w, y + 11, TXT3, false, S_SMALL, false);
        c.fill(x, y + 28, x + w, y + 29, 0x1AFFFFFF);

        int listY = y + 40;
        int listH = maxH - 40;

        if (mods.isEmpty()) {
            Fonts.draw(c, "Модулей пока нет", x, listY + 6, TXT3, false, S_BODY, false);
            return;
        }

        int contentH = -MOD_GAP;
        for (Module m : mods) contentH += cardHeight(m) + MOD_GAP;
        int viewH = Math.min(contentH, listH);
        int maxScroll = Math.max(0, contentH - viewH);
        float tgt = Math.max(0f, Math.min(maxScroll, scroll.getOrDefault(cat, 0f)));
        scroll.put(cat, tgt);
        int off = Math.round(anim(cat, tgt));
        scrollRects.add(new ScrollRect(cat, x, listY, w, listH, maxScroll));

        int clipT = listY, clipB = listY + listH;
        c.enableScissor(x - 8, clipT, x + w + 8, clipB);
        int ry = listY - off;
        boolean inClip = hoverY >= clipT && hoverY < clipB;
        float cardOp = 0.4f + 0.6f * op;

        for (Module m : mods) {
            boolean open = expanded.contains(m) && !m.settings.isEmpty();
            boolean on = m.isEnabled();
            int cardH = cardHeight(m);
            boolean hov = inClip && hover(x, ry, w, cardH);
            String[] mk = modKey(m);
            float t = anim(mk[0], on ? 1f : 0f);
            float ht = anim(mk[1], hov ? 1f : 0f);

            if (t > 0.02f) Draw.rrect(c, x - 3, ry - 3, w + 6, cardH + 6, 12, Draw.alpha(accent, Math.round(30 * t)));
            int top = Draw.lerp(Draw.lerp(0xFF141C34, 0xFF1A2442, ht), Draw.lerp(0xFF141C34, accent, 0.26f), t);
            int bot = Draw.lerp(Draw.lerp(0xFF0E1426, 0xFF131B33, ht), Draw.lerp(0xFF0E1426, accent, 0.12f), t);
            Draw.rrectV(c, x, ry, w, cardH, 9, Draw.mulAlpha(top, cardOp), Draw.mulAlpha(bot, cardOp));
            Draw.border(c, x, ry, w, cardH, 9, Draw.lerp(0x1CFFFFFF, Draw.alpha(accent, 170), t));

            int cyH = ry + HEADER_H / 2;
            if (t > 0.5f) Draw.rrect(c, x + 6, ry + 8, 3, HEADER_H - 16, 1, accent);
            Fonts.draw(c, m.name, x + 18, cyH, on ? TXT : Draw.lerp(TXT2, TXT, ht), on, S_BODY, false);

            int rightEdge = x + w - 12;
            if (!m.settings.isEmpty()) {
                Draw.tri(c, x + w - 21, cyH - (open ? 2 : 4), 7, open ? 2 : 0, on ? accent : TXT2);
                rightEdge = x + w - 34;
            }
            String chipText = null;
            int chipCol = TXT3;
            if (listening == m) { chipText = "нажми клавишу"; chipCol = AMBER; }
            else if (m.key > 0) { chipText = CommandManager.keyName(m.key); chipCol = on ? accent : TXT2; }
            if (chipText != null) {
                String shown = Fonts.trim(chipText, 110, false, S_SMALL);
                int cw = Fonts.width(shown, false, S_SMALL) + 14;
                Draw.rrect(c, rightEdge - cw, cyH - 9, cw, 18, 6, Draw.alpha(chipCol, 38));
                Fonts.drawCentered(c, shown, rightEdge - cw / 2, cyH, chipCol, false, S_SMALL, false);
            }

            if (!m.settings.isEmpty()) addHit(x + w - 34, ry, 34, HEADER_H, 1, m, clipT, clipB);
            addHit(x, ry, m.settings.isEmpty() ? w : w - 34, HEADER_H, 0, m, clipT, clipB);

            if (open) {
                c.fill(x + 12, ry + HEADER_H, x + w - 12, ry + HEADER_H + 1, 0x16FFFFFF);
                int sy2 = ry + HEADER_H + OPEN_EXTRA / 2;
                for (Setting s : m.settings) {
                    int rh = rowH(s);
                    settingRow(c, s, x, sy2, w, rh, accent, clipT, clipB, inClip);
                    sy2 += rh;
                }
            }
            ry += cardH + MOD_GAP;
        }

        if (maxScroll > 0) {
            int trackH = listH - 4;
            int thumbH = Math.max(18, trackH * viewH / Math.max(1, contentH));
            int thumbY = clipT + 2 + Math.round((trackH - thumbH) * (float) off / maxScroll);
            Draw.rrect(c, x + w + 4, thumbY, 3, thumbH, 1, Draw.alpha(accent, 170));
        }
        c.disableScissor();
    }

    private void settingRow(DrawContext c, Setting s, int x, int sy, int w, int rh, int accent, int clipT, int clipB, boolean inClip) {
        int lx = x + 18, rx = x + w - 14;
        int mid = sy + rh / 2;
        if (s instanceof Setting.Bool b) {
            boolean hov = inClip && hover(x + 6, sy, w - 12, rh);
            Draw.rrect(c, x + 6, sy + 2, w - 12, rh - 4, 7, b.value ? Draw.alpha(accent, hov ? 54 : 40) : Draw.alpha(0xFFFFFF, hov ? 14 : 7));
            String state = b.value ? "ВКЛ" : "ВЫКЛ";
            int sw = Fonts.width(state, true, S_SMALL);
            Fonts.drawRight(c, state, rx, mid, b.value ? accent : TXT3, true, S_SMALL, false);
            String label = Fonts.trim(settingLabel(s.name), rx - sw - 12 - lx, false, S_BODY);
            Fonts.draw(c, label, lx, mid, b.value ? TXT : TXT2, false, S_BODY, false);
            addHit(x + 6, sy, w - 12, rh, 2, s, clipT, clipB);
        } else if (s instanceof Setting.Num num) {
            String v = num.display();
            int vw = Fonts.width(v, true, S_BODY);
            Fonts.drawRight(c, v, rx, sy + 12, accent, true, S_BODY, false);
            Fonts.draw(c, Fonts.trim(settingLabel(s.name), rx - vw - 12 - lx, false, S_BODY), lx, sy + 12, TXT2, false, S_BODY, false);
            int tx = lx, tw = rx - lx, ty2 = sy + 26;
            float frac = (float) ((num.value - num.min) / (num.max - num.min));
            float af = anim(numKey(s), frac);
            boolean hov = inClip && hover(tx - 4, sy + 18, tw + 8, 22) || dragging == num;
            Draw.rrect(c, tx, ty2, tw, 6, 3, 0xFF1D2640);
            int fw = Math.max(6, Math.round(tw * af));
            Draw.rrect(c, tx, ty2, fw, 6, 3, accent);
            int kx = tx + Math.round((tw - 12) * af);
            if (hov) Draw.rrect(c, kx - 3, ty2 - 3, 18, 12, 6, Draw.alpha(accent, 70));
            Draw.rrect(c, kx, ty2 - 2, 12, 10, 5, 0xFFF4F7FC);
            addHit(tx, sy + 18, tw, 22, 3, s, clipT, clipB);
        } else if (s instanceof Setting.Mode md) {
            String v = md.get();
            int vw = Fonts.width(v, true, S_BODY);
            int chipW = vw + 34, chipX = rx - chipW;
            boolean hov = inClip && hover(x + 6, sy, w - 12, rh);
            Fonts.draw(c, Fonts.trim(settingLabel(s.name), chipX - 10 - lx, false, S_BODY), lx, mid, TXT2, false, S_BODY, false);
            Draw.rrect(c, chipX, mid - 11, chipW, 22, 7, Draw.alpha(accent, hov ? 60 : 42));
            Draw.tri(c, chipX + 7, mid - 3, 7, 1, hov ? TXT : accent);
            Draw.tri(c, chipX + chipW - 11, mid - 3, 7, 0, hov ? TXT : accent);
            Fonts.drawCentered(c, v, chipX + chipW / 2, mid, accent, true, S_BODY, false);
            addHit(x + 6, sy, w - 12, rh, 6, s, clipT, clipB);
        } else if (s instanceof Setting.Color col) {
            int sz = 16, gap = 6;
            int total = PALETTE.length * sz + (PALETTE.length - 1) * gap;
            int startX = rx - total;
            Fonts.draw(c, Fonts.trim(settingLabel(s.name), startX - 10 - lx, false, S_BODY), lx, mid, TXT2, false, S_BODY, false);
            for (int i = 0; i < PALETTE.length; i++) {
                int sx = startX + i * (sz + gap);
                boolean sel = (col.value | 0xFF000000) == PALETTE[i];
                if (sel) Draw.rrect(c, sx - 2, mid - sz / 2 - 2, sz + 4, sz + 4, 7, 0xFFF4F7FC);
                Draw.rrect(c, sx, mid - sz / 2, sz, sz, 5, PALETTE[i]);
                addHit(sx - 1, mid - sz / 2 - 2, sz + 2, sz + 4, 8, new ColorPick(col, PALETTE[i]), clipT, clipB);
            }
        }
    }

    // ---------- вкладки ----------
    private void button(DrawContext c, String label, String desc, int x, int y, int w, int h, int kind, int accent, boolean danger, float op) {
        boolean hov = hover(x, y, w, h);
        int base = danger ? RED : accent;
        Draw.rrectV(c, x, y, w, h, 9, Draw.mulAlpha(hov ? 0xFF1C2646 : 0xFF141C34, 0.4f + 0.6f * op), Draw.mulAlpha(0xFF0E1426, 0.4f + 0.6f * op));
        Draw.border(c, x, y, w, h, 9, hov ? Draw.alpha(base, 190) : 0x1CFFFFFF);
        if (hov) Draw.rrect(c, x, y, w, h, 9, Draw.alpha(base, 22));
        Draw.rrect(c, x + 8, y + 9, 3, h - 18, 1, base);
        Fonts.draw(c, label, x + 20, y + h / 2 - (desc != null ? 7 : 0), TXT, true, S_BODY, false);
        if (desc != null) Fonts.draw(c, Fonts.trim(desc, w - 32, false, S_SMALL), x + 20, y + h / 2 + 9, TXT3, false, S_SMALL, false);
        hits.add(new Hit(x, y, w, h, kind, null));
    }

    private void configPanel(DrawContext c, int x, int y, int w, int h, int accent, float op) {
        pageHeader(c, "Config", "автосохранение включено", x, y, w);
        int ry = y + 44;
        Fonts.draw(c, "Файл", x, ry + 6, TXT3, false, S_SMALL, false);
        Fonts.draw(c, Fonts.trim(String.valueOf(ReallinClient.modules.configFile()), w - 50, false, S_SMALL), x + 40, ry + 6, TXT2, false, S_SMALL, false);
        ry += 28;
        int bw = Math.min(380, w), bh = 46;
        button(c, "Сохранить конфиг", "Записать текущие настройки на диск", x, ry, bw, bh, 20, accent, false, op); ry += bh + 10;
        button(c, "Перезагрузить конфиг", "Откатить к тому, что сохранено в файле", x, ry, bw, bh, 21, accent, false, op); ry += bh + 10;
        button(c, "Сбросить всё", "Вернуть настройки и выключить модули", x, ry, bw, bh, 10, accent, true, op);
    }

    private void profilesPanel(DrawContext c, int x, int y, int w, int h, int accent, float op) {
        pageHeader(c, "Profiles", null, x, y, w);
        int top = y + 40;
        Draw.rrect(c, x, top, w, 44, 9, Draw.alpha(accent, 22));
        Fonts.draw(c, "Сохранить текущие настройки как профиль", x + 14, top + 14, TXT, true, S_BODY, false);
        Fonts.draw(c, ".profile save <имя>   (команда в чате)", x + 14, top + 31, TXT2, false, S_SMALL, false);
        top += 56;

        List<String> names = ReallinClient.modules.listProfiles();
        if (names.isEmpty()) {
            Fonts.draw(c, "Сохранённых профилей пока нет", x, top + 8, TXT3, false, S_BODY, false);
            return;
        }

        int listH = h - (top - y);
        int rowH2 = 38;
        int contentH = names.size() * rowH2;
        int viewH = Math.min(contentH, listH);
        int maxScroll = Math.max(0, contentH - viewH);
        float tgt = Math.max(0f, Math.min(maxScroll, scroll.getOrDefault(profileScrollKey, 0f)));
        scroll.put(profileScrollKey, tgt);
        int off = Math.round(anim(profileScrollKey, tgt));
        scrollRects.add(new ScrollRect(profileScrollKey, x, top, w, viewH, maxScroll));

        int clipT = top, clipB = top + viewH;
        c.enableScissor(x, clipT, x + w, clipB);
        int ry = clipT - off;
        for (String name : names) {
            int rh = rowH2 - 6;
            boolean hov = hoverY >= clipT && hoverY < clipB && hover(x, ry, w, rh);
            Draw.rrectV(c, x, ry, w, rh, 8, Draw.mulAlpha(hov ? 0xFF1B2444 : 0xFF141C34, 0.4f + 0.6f * op), Draw.mulAlpha(0xFF0E1426, 0.4f + 0.6f * op));
            Draw.border(c, x, ry, w, rh, 8, 0x1AFFFFFF);
            Fonts.draw(c, Fonts.trim(name, w - 190, false, S_BODY), x + 14, ry + rh / 2, TXT, false, S_BODY, false);

            String del = "Удалить", load = "Загрузить";
            int delW = Fonts.width(del, true, S_SMALL) + 20, loadW = Fonts.width(load, true, S_SMALL) + 20;
            int delX = x + w - 8 - delW, loadX = delX - loadW - 8;
            Draw.rrect(c, loadX, ry + 5, loadW, rh - 10, 6, Draw.alpha(accent, 55));
            Fonts.drawCentered(c, load, loadX + loadW / 2, ry + rh / 2, accent, true, S_SMALL, false);
            Draw.rrect(c, delX, ry + 5, delW, rh - 10, 6, Draw.alpha(RED, 55));
            Fonts.drawCentered(c, del, delX + delW / 2, ry + rh / 2, RED, true, S_SMALL, false);

            addHit(loadX, ry + 5, loadW, rh - 10, 22, name, clipT, clipB);
            addHit(delX, ry + 5, delW, rh - 10, 23, name, clipT, clipB);
            ry += rowH2;
        }
        c.disableScissor();
    }

    private void aboutPanel(DrawContext c, int x, int y, int w, int h, int accent) {
        pageHeader(c, "About", "v0.1.0", x, y, w);
        int ry = y + 46;
        Fonts.draw(c, "Reallin Client", x, ry + 6, TXT, true, 1.5f, false);
        ry += 26;
        Fonts.draw(c, "Minecraft 1.21.4  -  Fabric", x, ry + 6, TXT2, false, S_BODY, false);
        ry += 30;
        for (int i = 0; i < COLS.length; i++) {
            List<Module> mods = ReallinClient.modules.byCategory(COLS[i]);
            if (mods.isEmpty()) continue;
            StringBuilder sb = new StringBuilder();
            for (Module m : mods) { if (sb.length() > 0) sb.append(", "); sb.append(m.name); }
            Fonts.draw(c, COL_TITLES[i], x, ry + 6, accent, true, S_BODY, false);
            Fonts.draw(c, Fonts.trim(sb.toString(), w - 110, false, S_BODY), x + 100, ry + 6, TXT2, false, S_BODY, false);
            ry += 22;
        }
        StringBuilder hud = new StringBuilder();
        for (Module m : ReallinClient.modules.byCategory(Module.Category.HUD)) { if (hud.length() > 0) hud.append(", "); hud.append(m.name); }
        Fonts.draw(c, "HUD", x, ry + 6, accent, true, S_BODY, false);
        Fonts.draw(c, Fonts.trim(hud.toString(), w - 110, false, S_BODY), x + 100, ry + 6, TXT2, false, S_BODY, false);
        ry += 34;
        StringBuilder keys = new StringBuilder();
        for (int k : ReallinClient.modules.guiKeys()) { if (keys.length() > 0) keys.append(", "); keys.append(CommandManager.keyName(k)); }
        Fonts.draw(c, "Открыть меню: " + keys + "   -   команды: .help", x, ry + 6, TXT3, false, S_BODY, false);
        ry += 22;
        Fonts.draw(c, "Шрифт: Inter (SIL OFL 1.1), встроен в код", x, ry + 6, TXT3, false, S_SMALL, false);
    }

    // ---------- input ----------
    private void setFromMouse(double mx) {
        double f = Math.max(0, Math.min(1, (mx - dragX) / dragW));
        dragging.set(dragging.min + f * (dragging.max - dragging.min));
    }

    @Override
    public boolean mouseClicked(double rawMx, double rawMy, int button) {
        double[] log = toLogical(rawMx, rawMy);
        double mx = log[0], my = log[1];
        listening = null;
        for (Hit h : hits) {
            if (!h.in(mx, my)) continue;
            switch (h.kind) {
                case 0 -> {
                    Module m = (Module) h.ref;
                    if (button == 0) { m.toggle(); ReallinClient.modules.save(); }
                    else if (button == 2) { listening = m; }
                    else if (button == 1 && !m.settings.isEmpty()) { if (!expanded.remove(m)) expanded.add(m); }
                }
                case 1 -> {
                    Module m = (Module) h.ref;
                    if (button == 0 || button == 1) { if (!expanded.remove(m)) expanded.add(m); }
                }
                case 2 -> { if (button == 0) { Setting.Bool b = (Setting.Bool) h.ref; b.value = !b.value; ReallinClient.modules.save(); } }
                case 3 -> { if (button == 0) { dragging = (Setting.Num) h.ref; dragX = h.x; dragW = h.w; setFromMouse(mx); } }
                case 6 -> {
                    Setting.Mode md = (Setting.Mode) h.ref;
                    if (button == 0) md.cycle();
                    else if (button == 1) md.index = (md.index + md.options.length - 1) % md.options.length;
                    ReallinClient.modules.save();
                }
                case 8 -> {
                    if (button == 0) {
                        ColorPick pick = (ColorPick) h.ref;
                        pick.col().value = pick.rgb();
                        ReallinClient.modules.save();
                    }
                }
                case 10 -> { if (button == 0) { ReallinClient.modules.resetAll(); ModuleManager.msg("Все настройки сброшены"); } }
                case 11 -> { if (button == 0) tab = (Tab) h.ref; }
                case 20 -> { if (button == 0) { ReallinClient.modules.save(); ModuleManager.msg("Конфиг сохранён"); } }
                case 21 -> {
                    if (button == 0) {
                        boolean ok = ReallinClient.modules.loadFrom(ReallinClient.modules.configFile());
                        ModuleManager.msg(ok ? "Конфиг загружен" : "Файл конфига не найден");
                    }
                }
                case 22 -> {
                    if (button == 0) {
                        String n = (String) h.ref;
                        boolean ok = ReallinClient.modules.loadProfile(n);
                        ModuleManager.msg(ok ? ("Профиль загружен: " + n) : ("Профиль не найден: " + n));
                    }
                }
                case 23 -> {
                    if (button == 0) {
                        String n = (String) h.ref;
                        boolean ok = ReallinClient.modules.deleteProfile(n);
                        ModuleManager.msg(ok ? ("Профиль удалён: " + n) : ("Профиль не найден: " + n));
                    }
                }
                default -> {}
            }
            return true;
        }
        return super.mouseClicked(rawMx, rawMy, button);
    }

    @Override
    public boolean mouseDragged(double rawMx, double rawMy, int button, double dx, double dy) {
        if (dragging != null) { double[] log = toLogical(rawMx, rawMy); setFromMouse(log[0]); return true; }
        return super.mouseDragged(rawMx, rawMy, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double rawMx, double rawMy, int button) {
        if (dragging != null) { dragging = null; ReallinClient.modules.save(); return true; }
        return super.mouseReleased(rawMx, rawMy, button);
    }

    @Override
    public boolean mouseScrolled(double rawMx, double rawMy, double horizontal, double vertical) {
        double[] log = toLogical(rawMx, rawMy);
        double mx = log[0], my = log[1];
        for (ScrollRect r : scrollRects) {
            if (mx >= r.x() && mx < r.x() + r.w() && my >= r.y() && my < r.y() + r.h()) {
                if (r.maxScroll() > 0) {
                    float cur = scroll.getOrDefault(r.key(), 0f);
                    scroll.put(r.key(), Math.max(0f, Math.min(r.maxScroll(), cur - (float) vertical * 34f)));
                }
                return true;
            }
        }
        return super.mouseScrolled(rawMx, rawMy, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (listening != null) {
            listening.key = (key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_DELETE) ? -1 : key;
            listening = null;
            ReallinClient.modules.save();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }
}
