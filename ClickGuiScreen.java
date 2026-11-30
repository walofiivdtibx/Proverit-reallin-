package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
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
 * Премиальный GUI: сайдбар-бренд (лого, реальные вкладки Main/Config/HUD/Profiles/About,
 * портрет) + справа содержимое текущей вкладки. На Main это те же 4 колонки
 * (Combat/Movement/Visuals/Others), каждый модуль - отдельная карточка со своим фоном,
 * мягкой подсветкой при наведении и свечением, когда включён. Настройки модуля по умолчанию свёрнуты: ЛКМ включает функцию, СКМ назначает бинд, ПКМ открывает настройки.
 *
 *
 * Картинки (портрет и 4 иконки колонок) задекодированы из Base64 в Assets.java через
 * DynamicTextures - не файлы в resources, поэтому не может быть ошибки пути/регистрации
 * (та самая причина чёрно-фиолетового квадрата в прошлой версии).
 *
 * Честные упрощения:
 *  - Accent Color крутится по 6 пресетам, а не полный RGB-пикер.
 *  - Blur - более тёмная заливка фона, настоящий гауссов блюр нужен через шейдер.
 *  - На вкладке Profiles сохранение нового профиля - через чат-команду .profile save <имя>.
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

    private static final int PANEL_W = 1000, PANEL_H = 610, MARGIN = 20;
    private static final int SIDEBAR_W = 184, STATUS_H = 22, PAD = 16, COL_GAP = 16;
    private static final int ROW_BOOL = 20, ROW_NUM = 30, ROW_MODE = 20, ROW_COLOR = 20, MOD_GAP = 8, HEADER_H = 20, CARD_PAD = 6;
    private static final int CHEV_W = 13;

    private static final int[] PALETTE = {
            0xFF3C8CFF, 0xFF4FD1E8, 0xFF8A5CFF, 0xFF5CFF8A, 0xFFFF5C7A, 0xFFFFC55C
    };

    private record Hit(int x, int y, int w, int h, int kind, Object ref) {
        boolean in(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    /** key - либо Module.Category (колонки Main/HUD), либо сервисный объект (список профилей). */
    private record ScrollRect(Object key, int x, int y, int w, int h, int maxScroll) {}

    private final Map<Object, Float> anim = new HashMap<>();
    private final List<Hit> hits = new ArrayList<>();
    private final List<ScrollRect> scrollRects = new ArrayList<>();
    private final Map<Object, Float> scroll = new HashMap<>();
    private final Object profileScrollKey = new Object();
    /** Не static: при каждом новом открытии GUI все карточки снова свёрнуты. */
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

    // ---------- вспомогательное ----------
    private float anim(Object k, float target) {
        if (!animated()) { anim.put(k, target); return target; }
        float v = anim.getOrDefault(k, target);
        v += (target - v) * 0.28f;
        if (Math.abs(target - v) < 0.005f) v = target;
        anim.put(k, v);
        return v;
    }

    private static int channel(int c, int shift) { return (c >> shift) & 0xFF; }

    private static int lerp(int a, int b, float t) {
        int r = 0;
        for (int s = 0; s <= 24; s += 8) r |= (channel(a, s) + Math.round((channel(b, s) - channel(a, s)) * t)) << s;
        return r;
    }

    private static int withAlpha(int argb, int alpha) { return (alpha << 24) | (argb & 0x00FFFFFF); }

    private boolean hover(int x, int y, int w, int h) { return hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h; }

    private static void rrect(DrawContext c, int x, int y, int w, int h, int r, int col) {
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r <= 0) { c.fill(x, y, x + w, y + h, col); return; }
        c.fill(x, y + r, x + w, y + h - r, col);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(r * r - dy * dy));
            c.fill(x + inset, y + i, x + w - inset, y + i + 1, col);
            c.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, col);
        }
    }

    /** Тонкая рамка толщиной 1px по краю прямоугольника. */
    private static void rborder(DrawContext c, int x, int y, int w, int h, int r, int col) {
        rrect(c, x, y, w, h, r, col);
        if (w > 2 && h > 2) c.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0); // вырезаем середину (под ней дорисует вызывающий)
    }

    private void glowSwitch(DrawContext c, int x, int y, float t, int accent) {
        if (t > 0.02f) rrect(c, x - 2, y - 2, 30, 17, 8, withAlpha(accent, Math.round(55 * t)));
        rrect(c, x, y, 26, 13, 7, lerp(0xFF2A344A, accent, t));
        rrect(c, x + 2 + Math.round(t * 13), y + 2, 9, 9, 5, 0xFFF4F7FC);
    }

    /** Иконка из Assets (Base64), затонированная в заданный цвет через color-мультипликатор drawTexture. */
    private void icon(DrawContext c, String key, String base64, int x, int y, int size, int tint) {
        Identifier id = DynamicTextures.get(key, base64);
        if (id == null) return; // не смогли декодировать - просто ничего не рисуем, без квадрата-заглушки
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

    private void addHit(int x, int y, int w, int h, int kind, Object ref, int clipT, int clipB) {
        int y1 = Math.max(y, clipT), y2 = Math.min(y + h, clipB);
        if (y2 > y1) hits.add(new Hit(x, y1, w, y2 - y1, kind, ref));
    }

    // ---------- мышь <-> логические координаты (под GUI Scale) ----------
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
        c.fill(0, 0, width, height, blur ? 0xD2070B14 : 0xA0070B14);

        c.getMatrices().push();
        c.getMatrices().translate(width / 2.0, height / 2.0, 0);
        c.getMatrices().scale(scale, scale, 1f);
        c.getMatrices().translate(-width / 2.0, -height / 2.0, 0);

        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        int accent = accent();
        int alpha = (int) Math.round(ui().opacity.value / 100.0 * 0xEC);

        int pw = Math.min(PANEL_W, width - MARGIN * 2);
        int ph = Math.min(PANEL_H, height - MARGIN * 2);
        int px = (width - pw) / 2, py = (height - ph) / 2;

        // глубина: мягкая тень снаружи + сам фон + тонкая световая линия по верхней грани
        rrect(c, px - 4, py - 1, pw + 8, ph + 8, 16, 0x3A000000);
        rrect(c, px - 1, py, pw + 2, ph + 2, 14, 0x20000000);
        rrect(c, px, py, pw, ph, 13, withAlpha(0x0A0E1A, alpha));
        c.fill(px + 13, py + 1, px + pw - 13, py + 2, withAlpha(0xFFFFFFFF, 12));

        int bodyTop = py + PAD, bodyBottom = py + ph - STATUS_H - 8;
        int bodyLeft = px + PAD, bodyRight = px + pw - PAD;

        sidebar(c, tr, bodyLeft, bodyTop, SIDEBAR_W, bodyBottom - bodyTop, accent, alpha);

        int contentX = bodyLeft + SIDEBAR_W + PAD;
        c.fill(contentX - PAD / 2, bodyTop, contentX - PAD / 2 + 1, bodyBottom, withAlpha(0xFFFFFFFF, 18));

        int contentW = bodyRight - contentX, contentH = bodyBottom - bodyTop;
        switch (tab) {
            case MAIN -> {
                int colGapTotal = COL_GAP * (COLS.length - 1);
                int colW = (contentW - colGapTotal) / COLS.length;
                int cx = contentX;
                for (int i = 0; i < COLS.length; i++) {
                    column(c, tr, COLS[i], COL_TITLES[i], COL_ICONS[i], COL_ICON_B64[i], cx, bodyTop, colW, contentH, accent, alpha);
                    if (i < COLS.length - 1) c.fill(cx + colW + COL_GAP / 2, bodyTop, cx + colW + COL_GAP / 2 + 1, bodyBottom, withAlpha(0xFFFFFFFF, 16));
                    cx += colW + COL_GAP;
                }
            }
            case HUD -> column(c, tr, Module.Category.HUD, "HUD", null, null, contentX, bodyTop, contentW, contentH, accent, alpha);
            case CONFIG -> configPanel(c, tr, contentX, bodyTop, contentW, contentH, accent, alpha);
            case PROFILES -> profilesPanel(c, tr, contentX, bodyTop, contentW, contentH, accent, alpha);
            case ABOUT -> aboutPanel(c, tr, contentX, bodyTop, contentW, contentH);
        }

        // статус-бар снизу, во всю ширину - под сайдбаром и контентом сразу
        int sy = py + ph - STATUS_H;
        c.fill(px, sy, px + pw, sy + 1, withAlpha(0xFFFFFFFF, 16));
        rrect(c, px + 12, sy + (STATUS_H - 6) / 2, 6, 6, 3, accent);
        c.drawText(tr, "Minecraft 1.21.4", px + 24, sy + 7, 0xFF8C96AD, false);
        String rr = "Reallin Client";
        int rrx = px + pw - 12 - tr.getWidth(rr);
        c.drawText(tr, rr, rrx, sy + 7, 0xFF8C96AD, false);
        rrect(c, rrx - 12, sy + (STATUS_H - 6) / 2, 6, 6, 3, accent);

        c.getMatrices().pop();
    }

    private void sidebar(DrawContext c, TextRenderer tr, int x, int y, int w, int h, int accent, int alpha) {
        rrect(c, x, y, w, h, 11, withAlpha(0x0D1424, alpha));
        c.fill(x + 12, y + 1, x + w - 12, y + 2, withAlpha(0xFFFFFFFF, 10));

        int ty = y + 16;
        c.drawText(tr, "\u2726 Reallin", x + 14, ty, accent, true);
        ty += 12;
        c.drawText(tr, "Client v0.1.0", x + 14, ty, 0xFF6E7892, false);
        ty += 16;
        c.fill(x + 14, ty, x + w - 14, ty + 1, withAlpha(0xFFFFFFFF, 22));
        ty += 12;

        for (int i = 0; i < NAV_LABELS.length; i++) {
            boolean active = tab == NAV_TABS[i];
            boolean hov = hover(x + 10, ty, w - 20, 22);
            float t = anim("nav#" + i, active ? 1f : 0f);
            int bg = active ? withAlpha(accent, Math.round(44 * Math.max(t, 1f))) : hov ? withAlpha(0xFFFFFFFF, 10) : 0;
            if (bg != 0) rrect(c, x + 10, ty, w - 20, 22, 7, bg);
            if (t > 0.02f) rrect(c, x - 2, ty - 2, 30, 17 + 10, 8, withAlpha(accent, Math.round(30 * t))); // мягкое свечение активной вкладки
            if (active) c.fill(x + 10, ty + 3, x + 12, ty + 19, accent);
            c.drawText(tr, NAV_LABELS[i], x + 20, ty + 7, active ? 0xFFF2F6FC : (hov ? 0xFFC3CBDC : 0xFF9BA5BD), active);
            hits.add(new Hit(x + 10, ty, w - 20, 22, 11, NAV_TABS[i]));
            ty += 26;
        }

        ty += 4;
        c.fill(x + 14, ty, x + w - 14, ty + 1, withAlpha(0xFFFFFFFF, 18));
        ty += 10;

        // Портрет: заполняет остаток сайдбара, пропорции сохраняются, обрезается по рамке.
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

    private void column(DrawContext c, TextRenderer tr, Module.Category cat, String title, String iconKey, String iconB64,
                         int x, int y, int w, int maxH, int accent, int alpha) {
        if (iconKey != null) icon(c, iconKey, iconB64, x, y, 16, accent);
        c.drawText(tr, title, x + (iconKey != null ? 21 : 0), y + 3, 0xFFE6EEF7, true);
        c.fill(x, y + HEADER_H + 3, x + w, y + HEADER_H + 4, withAlpha(0xFFFFFFFF, 20));

        int listY = y + HEADER_H + 12;
        int listH = maxH - (HEADER_H + 12);
        List<Module> mods = ReallinClient.modules.byCategory(cat);

        if (mods.isEmpty()) {
            c.drawText(tr, "No modules yet", x, listY, 0xFF5B6478, false);
            c.drawText(tr, "(ready to extend)", x, listY + 12, 0xFF454D5E, false);
            scrollRects.add(new ScrollRect(cat, x, listY, w, listH, 0));
            return;
        }

        int contentH = 0;
        for (Module m : mods) {
            contentH += HEADER_H + CARD_PAD * 2;
            if (expanded.contains(m)) for (Setting s : m.settings) contentH += rowH(s);
            contentH += MOD_GAP;
        }
        int viewH = Math.min(contentH, listH);
        int maxScroll = Math.max(0, contentH - viewH);
        float tgt = Math.max(0f, Math.min(maxScroll, scroll.getOrDefault(cat, 0f)));
        scroll.put(cat, tgt);
        int off = Math.round(anim(cat, tgt));
        scrollRects.add(new ScrollRect(cat, x, listY, w, viewH, maxScroll));

        int clipT = listY, clipB = listY + viewH;
        c.enableScissor(x, clipT, x + w, clipB);
        int ry = listY - off;

        for (Module m : mods) {
            boolean open = expanded.contains(m);
            boolean on = m.isEnabled();
            int cardH = HEADER_H + CARD_PAD * 2 + (open ? settingsHeight(m) : 0);
            boolean hov = hover(x, ry, w, cardH);

            // карточка: фон + мягкое свечение/рамка, если включена
            float onCard = anim("card#" + System.identityHashCode(m), on ? 1f : 0f);
            if (onCard > 0.02f) rrect(c, x - 2, ry - 2, w + 4, cardH + 4, 10, withAlpha(accent, Math.round(26 * onCard)));
            int cardBg = hov ? withAlpha(0xFF151D30, (int) (alpha * 0.9f)) : withAlpha(0xFF10172A, (int) (alpha * 0.75f));
            rrect(c, x, ry, w, cardH, 8, cardBg);
            if (onCard > 0.02f) {
                int bc = withAlpha(accent, Math.round(120 * onCard));
                c.fill(x, ry, x + w, ry + 1, bc);
                c.fill(x, ry + cardH - 1, x + w, ry + cardH, bc);
                c.fill(x, ry, x + 1, ry + cardH, bc);
                c.fill(x + w - 1, ry, x + w, ry + cardH, bc);
            }

            int hy = ry + CARD_PAD;
            if (on) c.fill(x + CARD_PAD - 2, hy + 2, x + CARD_PAD, hy + HEADER_H - 2, accent);
            c.drawText(tr, open ? "\u25be" : "\u25b8", x + CARD_PAD + 4, hy + 5, on ? accent : 0xFF8C96AD, false);
            c.drawText(tr, m.name, x + CARD_PAD + CHEV_W, hy + 4, on ? 0xFFF2F6FC : 0xFFB9C2D4, on);

            if (listening == m) {
                String l = "[press a key]";
                c.drawText(tr, l, x + w - CARD_PAD - 26 - tr.getWidth(l) - 4, hy + 4, 0xFFFFC55C, false);
            } else if (m.key > 0) {
                String l = "[" + CommandManager.keyName(m.key) + "]";
                c.drawText(tr, l, x + w - CARD_PAD - 26 - tr.getWidth(l) - 4, hy + 4, 0xFF5B6478, false);
            }

            addHit(x + CARD_PAD, hy, w - CARD_PAD * 2, HEADER_H, 0, m, clipT, clipB); // ЛКМ toggle, СКМ bind, ПКМ expand

            int sy2 = hy + HEADER_H;
            if (open) {
                for (Setting s : m.settings) {
                    int rh = rowH(s);
                    int sx = x + CARD_PAD, sw = w - CARD_PAD * 2;
                    if (s instanceof Setting.Bool b) {
                        rrect(c, x + 2, sy2 + 1, w - 4, rh - 2, 5, b.value ? withAlpha(accent, 34) : withAlpha(0xFFFFFFFF, 5));
                        c.drawText(tr, settingLabel(s.name), sx + CHEV_W, sy2 + 4, b.value ? 0xFFF4F6FA : 0xFFB9C2D4, b.value);
                        addHit(x, sy2, w, rh, 2, s, clipT, clipB);
                    } else if (s instanceof Setting.Num num) {
                        c.drawText(tr, settingLabel(s.name), sx + CHEV_W, sy2 + 1, 0xFFB9C2D4, false);
                        String v = num.display();
                        c.drawText(tr, v, sx + sw - tr.getWidth(v), sy2 + 1, accent, false);
                        int tx = sx + CHEV_W, tw = sw - CHEV_W, ty2 = sy2 + 15;
                        float frac = (float) ((num.value - num.min) / (num.max - num.min));
                        float af = anim("num#" + System.identityHashCode(s), frac);
                        rrect(c, tx, ty2, tw, 4, 2, 0xFF1C2436);
                        rrect(c, tx, ty2, Math.max(4, Math.round(tw * af)), 4, 2, accent);
                        rrect(c, tx + Math.round((tw - 8) * af), ty2 - 2, 8, 8, 4, 0xFFF4F7FC);
                        addHit(tx, sy2 + 10, tw, 16, 3, s, clipT, clipB);
                    } else if (s instanceof Setting.Mode md) {
                        c.drawText(tr, settingLabel(s.name), sx + CHEV_W, sy2 + 4, 0xFFB9C2D4, false);
                        String v = md.get() + " \u25be";
                        int vw = tr.getWidth(v) + 12;
                        rrect(c, sx + sw - vw, sy2 + 1, vw, 16, 5, 0xFF1C2438);
                        c.drawText(tr, v, sx + sw - vw + 6, sy2 + 5, accent, false);
                        addHit(x, sy2, w, rh, 6, s, clipT, clipB);
                    } else if (s instanceof Setting.Color col) {
                        c.drawText(tr, settingLabel(s.name), sx + CHEV_W, sy2 + 4, 0xFFB9C2D4, false);
                        rrect(c, sx + sw - 16, sy2 + 2, 16, 16, 4, col.value);
                        addHit(sx + sw - 16, sy2 + 2, 16, 16, 7, col, clipT, clipB);
                    }
                    sy2 += rh;
                }
            }
            ry += cardH + MOD_GAP;
        }

        if (maxScroll > 0) {
            int trackH = viewH - 4;
            int thumbH = Math.max(14, trackH * viewH / contentH);
            int thumbY = clipT + 2 + Math.round((trackH - thumbH) * (maxScroll == 0 ? 0f : (float) off / maxScroll));
            rrect(c, x + w - 3, thumbY, 2, thumbH, 1, withAlpha(accent, 140));
        }
        c.disableScissor();
    }

    private static int settingsHeight(Module m) {
        int h = 0;
        for (Setting s : m.settings) h += rowH(s);
        return h;
    }

    private void configPanel(DrawContext c, TextRenderer tr, int x, int y, int w, int h, int accent, int alpha) {
        c.drawText(tr, "Config", x, y + 3, 0xFFE6EEF7, true);
        c.fill(x, y + HEADER_H + 3, x + w, y + HEADER_H + 4, withAlpha(0xFFFFFFFF, 20));
        int ry = y + HEADER_H + 16;

        c.drawText(tr, "Файл: " + ReallinClient.modules.configFile(), x, ry, 0xFF8C96AD, false);
        ry += 22;

        int bw = Math.min(220, w), bh = 22;
        String[] labels = { "SAVE CONFIG", "RELOAD CONFIG", "RESET DEFAULTS" };
        int[] kinds = { 20, 21, 10 };
        for (int i = 0; i < labels.length; i++) {
            boolean hov = hover(x, ry, bw, bh);
            rrect(c, x, ry, bw, bh, 7, withAlpha(hov ? 0xFF222D46 : 0x1C2438, alpha));
            if (hov) rrect(c, x, ry, bw, bh, 7, withAlpha(accent, 25));
            c.drawText(tr, labels[i], x + bw / 2 - tr.getWidth(labels[i]) / 2, ry + 7, 0xFFC7CFDD, false);
            hits.add(new Hit(x, ry, bw, bh, kinds[i], null));
            ry += bh + 10;
        }

        ry += 4;
        c.drawText(tr, "Настройки сохраняются автоматически при изменении.", x, ry, 0xFF5B6478, false);
        ry += 12;
        c.drawText(tr, "Эти кнопки - для ручного сохранения / отката / сброса.", x, ry, 0xFF5B6478, false);
    }

    private void profilesPanel(DrawContext c, TextRenderer tr, int x, int y, int w, int h, int accent, int alpha) {
        c.drawText(tr, "Profiles", x, y + 3, 0xFFE6EEF7, true);
        c.fill(x, y + HEADER_H + 3, x + w, y + HEADER_H + 4, withAlpha(0xFFFFFFFF, 20));

        int top = y + HEADER_H + 16;
        c.drawText(tr, "Сохранить текущие настройки как профиль:", x, top, 0xFF8C96AD, false);
        top += 11;
        c.drawText(tr, "  .profile save <имя>   (в чате)", x, top, 0xFF5B6478, false);
        top += 18;

        List<String> names = ReallinClient.modules.listProfiles();
        if (names.isEmpty()) {
            c.drawText(tr, "Сохранённых профилей пока нет", x, top, 0xFF5B6478, false);
            return;
        }

        int listH = h - (top - y);
        int rowH2 = 24;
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
            boolean hov = hover(x, ry, w, rowH2 - 4);
            rrect(c, x, ry, w, rowH2 - 4, 6, withAlpha(hov ? 0xFF151D30 : 0xFF10172A, (int) (alpha * 0.75f)));
            c.drawText(tr, name, x + 8, ry + 7, 0xFFE6EEF7, false);

            String del = "Del", load = "Load";
            int delW = tr.getWidth(del) + 12, loadW = tr.getWidth(load) + 12;
            int delX = x + w - 6 - delW, loadX = delX - loadW - 6;
            rrect(c, loadX, ry + 3, loadW, 16, 5, withAlpha(accent, 50));
            c.drawText(tr, load, loadX + 6, ry + 7, accent, false);
            rrect(c, delX, ry + 3, delW, 16, 5, withAlpha(0xFFFF5C7A, 50));
            c.drawText(tr, del, delX + 6, ry + 7, 0xFFFF5C7A, false);

            addHit(loadX, ry + 2, loadW, 18, 22, name, clipT, clipB);
            addHit(delX, ry + 2, delW, 18, 23, name, clipT, clipB);
            ry += rowH2;
        }
        c.disableScissor();
    }

    private void aboutPanel(DrawContext c, TextRenderer tr, int x, int y, int w, int h) {
        c.drawText(tr, "About", x, y + 3, 0xFFE6EEF7, true);
        c.fill(x, y + HEADER_H + 3, x + w, y + HEADER_H + 4, withAlpha(0xFFFFFFFF, 20));
        int ry = y + HEADER_H + 18;
        String[] lines = {
                "Reallin Client v0.1.0",
                "Minecraft 1.21.4 \u2022 Fabric",
                "",
                "Combat: AimAssist, TriggerBot",
                "Visuals: Fullbright, Interface",
                "HUD: Watermark",
                "",
                "Личный клиент для одиночного тестирования.",
        };
        for (String l : lines) { c.drawText(tr, l, x, ry, 0xFFB9C2D4, false); ry += 12; }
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
                    else if (button == 1) { if (!expanded.remove(m)) expanded.add(m); }
                }
                case 2 -> { if (button == 0) { Setting.Bool b = (Setting.Bool) h.ref; b.value = !b.value; ReallinClient.modules.save(); } }
                case 3 -> { if (button == 0) { dragging = (Setting.Num) h.ref; dragX = h.x; dragW = h.w; setFromMouse(mx); } }
                case 6 -> { if (button == 0) { ((Setting.Mode) h.ref).cycle(); ReallinClient.modules.save(); } }
                case 7 -> {
                    if (button == 0) {
                        Setting.Color col = (Setting.Color) h.ref;
                        int idx = 0;
                        for (int i = 0; i < PALETTE.length; i++) if (PALETTE[i] == (col.value | 0xFF000000)) { idx = i; break; }
                        col.value = PALETTE[(idx + 1) % PALETTE.length];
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
                    scroll.put(r.key(), Math.max(0f, Math.min(r.maxScroll(), cur - (float) vertical * 26f)));
                }
                return true; // колесо обрабатывает только область под курсором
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
