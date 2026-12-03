package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * Alt Manager: список профилей, Add Account / Random / Microsoft / Refresh, поиск, переключение и удаление.
 * Оформление и приёмы - как в ClickGuiScreen (Draw, Fonts, InterfaceModule: масштаб, прозрачность, анимации, акцент).
 * Все анимации считаются по реальному времени (dt), а не по числу кадров, и отключаются настройкой Animations.
 */
public class AltManagerScreen extends Screen {
    private static final int PANEL_W = 640, PANEL_H = 480, MARGIN = 16, PAD = 16, STATUS_H = 28;
    private static final int ROW_H = 46, ROW_GAP = 6, TOOL_H = 30;
    private static final float S_BODY = Fonts.MD, S_SMALL = Fonts.SM, S_TITLE = Fonts.LG;
    private static final int TXT = 0xFFF2F5FB, TXT2 = 0xFFB4BED3, TXT3 = 0xFF7A869F;
    private static final int AMBER = 0xFFFFC55C, RED = 0xFFFF5C7A, GREEN = 0xFF4BE08A;

    // виды зон клика
    private static final int K_ADD = 0, K_RANDOM = 1, K_MS = 2, K_REFRESH = 3, K_SEARCH = 4, K_DLG_OK = 5, K_DLG_CANCEL = 6,
            K_DLG_COPY = 7, K_DLG_OPEN = 8, K_DLG_RETRY = 9, K_DLG_FIELD = 10, K_ROW = 11, K_USE = 12, K_DEL = 13,
            K_RELOGIN = 14, K_DLG_BG = 15, K_DLG_CHANGE_ID = 16, K_LIST = 17, BTN_COUNT = 18;

    private enum Dialog { NONE, ADD, MS }

    private record Hit(int x, int y, int w, int h, int kind, Object ref) {
        boolean in(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    private record Toast(String text, boolean ok, long until) {}

    /** Анимационное состояние одной строки списка. */
    private static final class RowState {
        float hover, sel, act, appear, y = Float.NaN, useHover, delHover, delay;
        int avatar;
    }

    /** Однострочное поле ввода. */
    private static final class Field {
        final StringBuilder sb = new StringBuilder();
        final int max;
        final IntPredicate allowed;
        final String placeholder;
        int caret;
        float focus;

        Field(int max, IntPredicate allowed, String placeholder) { this.max = max; this.allowed = allowed; this.placeholder = placeholder; }

        String text() { return sb.toString(); }

        void set(String s) { sb.setLength(0); caret = 0; insert(s); }

        void insert(String s) {
            for (int i = 0; i < s.length() && sb.length() < max; i++) {
                char ch = s.charAt(i);
                if (!allowed.test(ch)) continue;
                sb.insert(caret++, ch);
            }
        }

        /** @return true, если клавиша обработана. */
        boolean key(int key, int mods) {
            boolean ctrl = (mods & GLFW.GLFW_MOD_CONTROL) != 0;
            if (ctrl && key == GLFW.GLFW_KEY_V) {
                String clip = MinecraftClient.getInstance().keyboard.getClipboard();
                if (clip != null) insert(clip.strip());
                return true;
            }
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> { if (caret > 0) sb.deleteCharAt(--caret); }
                case GLFW.GLFW_KEY_DELETE -> { if (caret < sb.length()) sb.deleteCharAt(caret); }
                case GLFW.GLFW_KEY_LEFT -> caret = Math.max(0, caret - 1);
                case GLFW.GLFW_KEY_RIGHT -> caret = Math.min(sb.length(), caret + 1);
                case GLFW.GLFW_KEY_HOME -> caret = 0;
                case GLFW.GLFW_KEY_END -> caret = sb.length();
                default -> { return false; }
            }
            return true;
        }
    }

    private final Screen parent;
    private final List<Hit> hits = new ArrayList<>();
    private final Map<AltAccount, RowState> states = new IdentityHashMap<>();
    private final List<Toast> toasts = new ArrayList<>();
    private final float[] btnHover = new float[BTN_COUNT];
    private final Field search = new Field(24, ch -> ch >= 32 && ch != 127, "Поиск...");
    private final Field nickField = new Field(AltAccount.MAX_LEN, ch -> (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_', "Ник (3-16 символов)");
    private final Field clientIdField = new Field(64, ch -> ch > 32 && ch < 127, "Azure Client ID");

    private List<AltAccount> all = List.of();
    private List<AltAccount> view = new ArrayList<>();
    private int seenRevision = -1;
    private String seenFilter = "";
    private AltAccount selected, confirmDelete, ensureVisible, lastClickRow;
    private long confirmUntil, lastClickMs;
    private float scroll, scrollTarget, open, dlgT;
    private long lastNs;
    private float dt;
    private double hoverX = -9999, hoverY = -9999;
    private Field focus;
    private Dialog dialog = Dialog.NONE;
    private boolean attempted;
    private AltManager.MsLogin login;
    private boolean askClientId;
    private String wrapKey = "";
    private List<String> wrapped = List.of();

    public AltManagerScreen(Screen parent) {
        super(Text.literal("Alt Manager"));
        this.parent = parent;
    }

    @Override public boolean shouldPause() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public void close() { client.setScreen(parent); }
    @Override public void removed() { if (login != null) login.cancel(); }

    // ------------------------------------------------------------------ вспомогательное

    private InterfaceModule ui() { return ReallinClient.modules.interfaceModule; }
    private boolean animated() { return ui().animations.value; }
    private int accent() { return ui().accent.value | 0xFF000000; }
    private float op() { return (float) (ui().opacity.value / 100.0); }

    private float approach(float cur, float target, float speed) {
        if (!animated()) return target;
        float v = cur + (target - cur) * Math.min(1f, dt * speed);
        return Math.abs(target - v) < 0.004f ? target : v;
    }

    private boolean hover(int x, int y, int w, int h) { return hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h; }

    private void toast(String text, boolean ok) {
        toasts.add(new Toast(text, ok, System.currentTimeMillis() + (ok ? 3000 : 4500)));
        while (toasts.size() > 3) toasts.remove(0);
    }

    private void addHit(int x, int y, int w, int h, int kind, Object ref, int clipT, int clipB) {
        int y1 = Math.max(y, clipT), y2 = Math.min(y + h, clipB);
        if (y2 > y1) hits.add(new Hit(x, y1, w, y2 - y1, kind, ref));
    }

    private List<String> wrap(String s, int maxW, boolean bold, float scale) {
        String key = s + "|" + maxW;
        if (key.equals(wrapKey)) return wrapped;
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            String t = line.length() == 0 ? word : line + " " + word;
            if (line.length() > 0 && Fonts.width(t, bold, scale) > maxW) { out.add(line.toString()); line.setLength(0); line.append(word); }
            else { line.setLength(0); line.append(t); }
        }
        if (line.length() > 0) out.add(line.toString());
        wrapKey = key;
        wrapped = out;
        return out;
    }

    private void openUrl(String url) {
        try {
            Object os = Util.getOperatingSystem();
            for (Method m : os.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1 && p[0] == URI.class) { m.setAccessible(true); m.invoke(os, URI.create(url)); return; }
            }
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ данные

    private void rebuild() {
        all = AltManager.rows();
        String f = search.text().trim().toLowerCase(Locale.ROOT);
        view = new ArrayList<>(all.size());
        for (AltAccount a : all) if (f.isEmpty() || a.name.toLowerCase(Locale.ROOT).contains(f)) view.add(a);
        states.keySet().removeIf(a -> !all.contains(a));
        for (AltAccount a : all) {
            if (states.containsKey(a)) continue;
            RowState rs = new RowState();
            rs.avatar = java.awt.Color.HSBtoRGB((Math.abs(a.name.hashCode()) % 360) / 360f, 0.55f, 0.85f) | 0xFF000000;
            rs.delay = seenRevision < 0 ? Math.min(0.3f, view.indexOf(a) * 0.035f) : 0f; // при открытии строки появляются каскадом
            states.put(a, rs);
        }
        if (selected != null && !all.contains(selected)) selected = null;
        if (confirmDelete != null && !all.contains(confirmDelete)) confirmDelete = null;
        seenRevision = AltManager.revision;
        seenFilter = search.text();
        scrollTarget = Math.max(0, Math.min(scrollTarget, Math.max(0, view.size() * (ROW_H + ROW_GAP) - ROW_GAP)));
    }

    // ------------------------------------------------------------------ рендер

    @Override
    public void render(DrawContext c, int rawMx, int rawMy, float delta) {
        long now = System.nanoTime();
        dt = lastNs == 0 ? 0f : Math.min(0.05f, (now - lastNs) / 1.0e9f);
        lastNs = now;
        if (seenRevision != AltManager.revision || !seenFilter.equals(search.text())) rebuild();
        if (confirmDelete != null && System.currentTimeMillis() > confirmUntil) confirmDelete = null;
        for (int i = 0; i < toasts.size(); i++) if (System.currentTimeMillis() > toasts.get(i).until()) { toasts.remove(i); i--; }
        if (login != null) pollLogin();

        open = approach(open, 1f, 12f);
        dlgT = approach(dlgT, dialog == Dialog.NONE ? 0f : 1f, 16f);

        float scale = (float) ui().scale.value;
        double px0 = width / 2.0, py0 = height / 2.0;
        hoverX = px0 + (rawMx - px0) / scale;
        hoverY = py0 + (rawMy - py0) / scale;
        hits.clear();

        this.renderBackground(c, rawMx, rawMy, delta);
        c.fillGradient(0, 0, width, height, Draw.mulAlpha(0x8C060912, open), Draw.mulAlpha(0xCC040610, open));

        float eff = scale * (0.96f + 0.04f * open);
        c.getMatrices().push();
        c.getMatrices().translate(width / 2.0, height / 2.0, 0);
        c.getMatrices().scale(eff, eff, 1f);
        c.getMatrices().translate(-width / 2.0, -height / 2.0, 0);

        int accent = accent();
        float op = op();
        int pw = Math.min(PANEL_W, Math.round(width / scale) - MARGIN * 2);
        int ph = Math.min(PANEL_H, Math.round(height / scale) - MARGIN * 2);
        int px = (width - pw) / 2, py = (height - ph) / 2;
        float pa = 0.45f + 0.55f * op;

        Draw.shadow(c, px, py, pw, ph, 14, 6, 10);
        Draw.rrectV(c, px, py, pw, ph, 14, Draw.mulAlpha(0xFF111831, pa), Draw.mulAlpha(0xFF070A15, pa));
        Draw.border(c, px, py, pw, ph, 14, 0x24FFFFFF);
        int half = (pw - 40) / 2;
        Draw.rectH(c, px + 20, py, half, 2, Draw.alpha(accent, 0), Draw.alpha(accent, 220));
        Draw.rectH(c, px + 20 + half, py, pw - 40 - half, 2, Draw.alpha(accent, 220), Draw.alpha(accent, 0));

        int x = px + PAD, w = pw - PAD * 2;
        int y = py + PAD;
        boolean blocked = dialog != Dialog.NONE;

        // заголовок
        Fonts.draw(c, "Alt Manager", x, y + 11, TXT, true, S_TITLE, false);
        int count = all.size() - 1;
        Fonts.drawRight(c, count + (count == 1 ? " профиль" : " профилей"), x + w, y + 11, TXT3, false, S_SMALL, false);
        c.fill(x, y + 28, x + w, y + 29, 0x1AFFFFFF);

        toolbar(c, x, y + 38, w, accent, blocked);

        int listTop = y + 38 + TOOL_H + 12, listBottom = py + ph - STATUS_H - 6;
        list(c, x, listTop, w, listBottom - listTop, accent, op, blocked);

        // статус-бар
        int sy = py + ph - STATUS_H;
        c.fill(px + 14, sy, px + pw - 14, sy + 1, 0x16FFFFFF);
        int cy = sy + STATUS_H / 2 + 1;
        Draw.rrect(c, px + 20, cy - 3, 6, 6, 3, accent);
        String cur = "Сессия: " + AltManager.currentName();
        Fonts.draw(c, cur, px + 33, cy, TXT2, false, S_SMALL, false);
        int curW = Fonts.width(cur, false, S_SMALL);
        int hintMax = pw - 33 - curW - 150;
        if (hintMax > 160) Fonts.drawCentered(c, Fonts.trim("Enter: выбрать   Del: удалить   F5: обновить   Esc: назад", hintMax, false, S_SMALL),
                px + 33 + curW + (pw - 33 - curW - 130) / 2, cy, TXT3, false, S_SMALL, false);
        Fonts.drawRight(c, ReallinClient.NAME, px + pw - 20, cy, TXT3, false, S_SMALL, false);

        if (dialog != Dialog.NONE) dialog(c, px, py, pw, ph, accent);
        toasts(c, px, py, pw, ph, sy);

        c.getMatrices().pop();
    }

    // ------------------------------------------------------------------ кнопки / поля

    private void button(DrawContext c, String label, int kind, int x, int y, int w, int h, int accent, boolean primary, boolean enabled) {
        boolean hov = enabled && hover(x, y, w, h);
        btnHover[kind] = approach(btnHover[kind], hov ? 1f : 0f, 16f);
        float t = btnHover[kind];
        int base = accent;
        int top = Draw.lerp(primary ? Draw.lerp(0xFF141C34, accent, 0.32f) : 0xFF141C34, primary ? Draw.lerp(0xFF1A2442, accent, 0.45f) : 0xFF1A2442, t);
        Draw.rrectV(c, x, y, w, h, 8, enabled ? top : 0xFF10162A, enabled ? 0xFF0E1426 : 0xFF0C1122);
        Draw.border(c, x, y, w, h, 8, enabled ? Draw.lerp(primary ? Draw.alpha(base, 130) : 0x1CFFFFFF, Draw.alpha(base, 200), t) : 0x10FFFFFF);
        if (t > 0.02f) Draw.rrect(c, x, y, w, h, 8, Draw.alpha(base, Math.round(24 * t)));
        Fonts.drawCentered(c, label, x + w / 2, y + h / 2, enabled ? Draw.lerp(TXT2, TXT, Math.max(t, primary ? 1f : 0f)) : TXT3, true, S_BODY, false);
        if (enabled) hits.add(new Hit(x, y, w, h, kind, null));
    }

    private int btnW(String label) { return Fonts.width(label, true, S_BODY) + 28; }

    private void drawField(DrawContext c, Field f, int x, int y, int w, int h, int accent, boolean focused, boolean error) {
        f.focus = approach(f.focus, focused ? 1f : 0f, 16f);
        Draw.rrect(c, x, y, w, h, 8, 0xFF0C1122);
        Draw.border(c, x, y, w, h, 8, error ? Draw.alpha(RED, 200) : Draw.lerp(0x24FFFFFF, Draw.alpha(accent, 220), f.focus));
        String s = f.text();
        int cy = y + h / 2, avail = w - 22;
        if (s.isEmpty()) {
            Fonts.draw(c, f.placeholder, x + 11, cy, TXT3, false, S_BODY, false);
        } else {
            int off = 0;
            while (off < f.caret && Fonts.width(s.substring(off, f.caret), false, S_BODY) > avail) off++;
            c.enableScissor(x + 6, y, x + w - 6, y + h);
            Fonts.draw(c, off == 0 ? s : s.substring(off), x + 11, cy, TXT, false, S_BODY, false);
            c.disableScissor();
            if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
                int cx = x + 11 + Fonts.width(s.substring(off, f.caret), false, S_BODY);
                c.fill(cx, cy - 7, cx + 1, cy + 7, accent);
            }
            return;
        }
        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) c.fill(x + 11, cy - 7, x + 12, cy + 7, accent);
    }

    // ------------------------------------------------------------------ панель инструментов

    private void toolbar(DrawContext c, int x, int y, int w, int accent, boolean blocked) {
        String[] labels = { "Add Account", "Random", "Microsoft", "Refresh" };
        int[] kinds = { K_ADD, K_RANDOM, K_MS, K_REFRESH };
        int cx = x;
        for (int i = 0; i < labels.length; i++) {
            int bw = btnW(labels[i]);
            button(c, labels[i], kinds[i], cx, y, bw, TOOL_H, accent, i == 0, !blocked);
            cx += bw + 8;
        }
        int fw = x + w - cx;
        if (fw >= 110) {
            drawField(c, search, cx, y, fw, TOOL_H, accent, !blocked && focus == search, false);
            if (!blocked) hits.add(new Hit(cx, y, fw, TOOL_H, K_SEARCH, null));
        }
    }

    // ------------------------------------------------------------------ список

    private void list(DrawContext c, int x, int top, int w, int h, int accent, float op, boolean blocked) {
        int step = ROW_H + ROW_GAP;
        int contentH = Math.max(0, view.size() * step - ROW_GAP);
        int viewH = h;
        int maxScroll = Math.max(0, contentH - viewH);

        if (ensureVisible != null) {
            int i = view.indexOf(ensureVisible);
            if (i >= 0) {
                int rt = i * step;
                if (rt < scrollTarget) scrollTarget = rt;
                else if (rt + ROW_H > scrollTarget + viewH) scrollTarget = rt + ROW_H - viewH;
            }
            ensureVisible = null;
        }
        scrollTarget = Math.max(0, Math.min(maxScroll, scrollTarget));
        scroll = approach(scroll, scrollTarget, 18f);
        scroll = Math.max(0f, Math.min(maxScroll, scroll)); // список мог сократиться: строки не должны уезжать за край
        int off = Math.round(scroll);

        if (view.isEmpty()) {
            Fonts.draw(c, "Ничего не найдено", x + 4, top + 12, TXT3, false, S_BODY, false);
            return;
        }

        int clipT = top, clipB = top + h;
        hits.add(new Hit(x, top, w, h, K_LIST, null));
        c.enableScissor(x - 6, clipT, x + w + 8, clipB);
        boolean inClip = !blocked && hoverY >= clipT && hoverY < clipB;
        int sbw = maxScroll > 0 ? 10 : 0;
        int rw = w - sbw;

        for (int i = 0; i < view.size(); i++) {
            AltAccount a = view.get(i);
            RowState rs = states.get(a);
            if (rs == null) continue;
            float ty = i * step;
            rs.y = Float.isNaN(rs.y) ? ty : approach(rs.y, ty, 16f);
            if (rs.delay > 0) { rs.delay -= dt; if (!animated()) rs.delay = 0; }
            else rs.appear = approach(rs.appear, 1f, 10f);
            int ry = top - off + Math.round(rs.y);
            if (ry + ROW_H < clipT || ry > clipB) continue;
            row(c, a, rs, x, ry, rw, accent, op, clipT, clipB, inClip);
        }

        if (all.size() == 1 && search.text().isEmpty()) {
            Fonts.draw(c, "Профилей пока нет. Нажмите Add Account или Random.", x + 4, top + step + 16, TXT3, false, S_BODY, false);
        }

        if (maxScroll > 0) {
            int trackH = h - 4;
            int thumbH = Math.max(18, trackH * viewH / Math.max(1, contentH));
            int thumbY = clipT + 2 + Math.round((trackH - thumbH) * (float) off / maxScroll);
            Draw.rrect(c, x + w - 3, thumbY, 3, thumbH, 1, Draw.alpha(accent, 170));
        }
        c.disableScissor();
    }

    private void row(DrawContext c, AltAccount a, RowState rs, int x, int y, int w, int accent, float op, int clipT, int clipB, boolean inClip) {
        boolean active = AltManager.isActive(a);
        boolean sel = a == selected;
        boolean busy = AltManager.busy() == a;
        boolean hov = inClip && hover(x, y, w, ROW_H);
        rs.hover = approach(rs.hover, hov ? 1f : 0f, 16f);
        rs.sel = approach(rs.sel, sel ? 1f : 0f, 16f);
        rs.act = approach(rs.act, active ? 1f : 0f, 10f);

        float ap = rs.appear;
        int dx = Math.round((1f - ap) * 14f);
        int rx = x + dx;
        float cardOp = (0.4f + 0.6f * op) * ap;
        float hs = Math.max(rs.hover * 0.6f, rs.sel);

        if (rs.act > 0.02f) Draw.rrect(c, rx - 3, y - 3, w + 6, ROW_H + 6, 12, Draw.alpha(accent, Math.round(30 * rs.act * ap)));
        int top = Draw.lerp(Draw.lerp(0xFF141C34, 0xFF1A2442, hs), Draw.lerp(0xFF141C34, accent, 0.26f), rs.act);
        int bot = Draw.lerp(Draw.lerp(0xFF0E1426, 0xFF131B33, hs), Draw.lerp(0xFF0E1426, accent, 0.12f), rs.act);
        Draw.rrectV(c, rx, y, w, ROW_H, 9, Draw.mulAlpha(top, cardOp), Draw.mulAlpha(bot, cardOp));
        Draw.border(c, rx, y, w, ROW_H, 9, Draw.lerp(Draw.lerp(0x1CFFFFFF, Draw.alpha(accent, 110), rs.sel), Draw.alpha(accent, 170), rs.act));
        if (rs.act > 0.5f) Draw.rrect(c, rx + 6, y + 9, 3, ROW_H - 18, 1, accent);

        // аватар: цветная плитка с первой буквой ника
        int ax = rx + 16, ay = y + (ROW_H - 30) / 2;
        Draw.rrectV(c, ax, ay, 30, 30, 8, Draw.lerp(rs.avatar, 0xFFFFFFFF, 0.18f), Draw.lerp(rs.avatar, 0xFF000000, 0.35f));
        Fonts.drawCentered(c, a.name.isEmpty() ? "?" : a.name.substring(0, 1).toUpperCase(Locale.ROOT), ax + 15, ay + 15, 0xFFFFFFFF, true, S_BODY, false);

        addHit(rx, y, w, ROW_H, K_ROW, a, clipT, clipB); // добавляется раньше кнопок: зоны проверяются с конца

        // кнопки справа
        int bh = 26, by = y + (ROW_H - bh) / 2;
        int rightEdge = rx + w - 10;
        String useLabel = active ? "Active" : (a.type == AltAccount.Type.MICROSOFT && a.needsRelogin ? "Re-login" : "Use");
        int useW = Math.max(62, Fonts.width(useLabel, true, S_SMALL) + 22);
        boolean canUse = !active && !busy;
        int useX;
        int delX = 0, delW = 0;
        if (a.removable()) {
            boolean confirm = a == confirmDelete;
            String delLabel = confirm ? "Confirm?" : "Delete";
            delW = Math.max(64, Fonts.width("Confirm?", true, S_SMALL) + 22);
            delX = rightEdge - delW;
            boolean dh = inClip && !busy && hover(delX, by, delW, bh);
            rs.delHover = approach(rs.delHover, dh || confirm ? 1f : 0f, 16f);
            Draw.rrect(c, delX, by, delW, bh, 7, Draw.alpha(RED, Math.round(34 + 70 * rs.delHover)));
            Draw.border(c, delX, by, delW, bh, 7, Draw.alpha(RED, Math.round(60 + 150 * rs.delHover)));
            Fonts.drawCentered(c, delLabel, delX + delW / 2, by + bh / 2, Draw.lerp(RED, 0xFFFFFFFF, rs.delHover * 0.6f), true, S_SMALL, false);
            if (!busy) addHit(delX, by, delW, bh, K_DEL, a, clipT, clipB);
            useX = delX - 8 - useW;
        } else useX = rightEdge - useW;
        boolean uh = inClip && canUse && hover(useX, by, useW, bh);
        rs.useHover = approach(rs.useHover, uh ? 1f : 0f, 16f);
        if (active) {
            Draw.rrect(c, useX, by, useW, bh, 7, Draw.alpha(accent, 40));
            Fonts.drawCentered(c, useLabel, useX + useW / 2, by + bh / 2, accent, true, S_SMALL, false);
        } else if (busy) {
            String dots = ".".repeat(1 + (int) (System.currentTimeMillis() / 300 % 3));
            Draw.rrect(c, useX, by, useW, bh, 7, Draw.alpha(accent, 40));
            Fonts.drawCentered(c, dots, useX + useW / 2, by + bh / 2, accent, true, S_BODY, false);
        } else {
            Draw.rrect(c, useX, by, useW, bh, 7, Draw.alpha(accent, Math.round(55 + 70 * rs.useHover)));
            Draw.border(c, useX, by, useW, bh, 7, Draw.alpha(accent, Math.round(80 + 140 * rs.useHover)));
            Fonts.drawCentered(c, useLabel, useX + useW / 2, by + bh / 2, Draw.lerp(accent, 0xFFFFFFFF, rs.useHover * 0.6f), true, S_SMALL, false);
            addHit(useX, by, useW, bh, a.type == AltAccount.Type.MICROSOFT && a.needsRelogin ? K_RELOGIN : K_USE, a, clipT, clipB);
        }

        // имя и подпись
        int tx = ax + 30 + 12;
        int nameMax = useX - 12 - tx;
        Fonts.draw(c, Fonts.trim(a.name, Math.max(40, nameMax), true, S_BODY), tx, y + 16, active ? TXT : Draw.lerp(TXT2, TXT, hs), true, S_BODY, false);
        String typeText; int typeCol;
        switch (a.type) {
            case MICROSOFT -> { typeText = a.needsRelogin ? "MICROSOFT - нужен вход" : "MICROSOFT"; typeCol = a.needsRelogin ? AMBER : GREEN; }
            case LAUNCHER -> { typeText = "ЛАУНЧЕР"; typeCol = accent; }
            default -> { typeText = "OFFLINE"; typeCol = AMBER; }
        }
        int chipW = Fonts.width(typeText, true, S_SMALL) + 12;
        Draw.rrect(c, tx, y + 26, chipW, 14, 5, Draw.alpha(typeCol, 40));
        Fonts.drawCentered(c, typeText, tx + chipW / 2, y + 33, typeCol, true, S_SMALL, false);
        if (active) {
            int cx2 = tx + chipW + 6;
            String t2 = "АКТИВЕН";
            int cw2 = Fonts.width(t2, true, S_SMALL) + 12;
            Draw.rrect(c, cx2, y + 26, cw2, 14, 5, Draw.alpha(accent, 60));
            Fonts.drawCentered(c, t2, cx2 + cw2 / 2, y + 33, accent, true, S_SMALL, false);
        }
    }

    // ------------------------------------------------------------------ диалоги

    private void dialog(DrawContext c, int px, int py, int pw, int ph, int accent) {
        c.fill(px, py, px + pw, py + ph, Draw.alpha(0x04060F, Math.round(170 * dlgT)));
        int dw = Math.min(400, pw - 40);
        List<String> lines = List.of();
        String title;
        int dh;
        boolean msCid = dialog == Dialog.MS && (askClientId || login == null);
        AltManager.MsLogin.State st = login == null ? null : login.state;
        int inner = dw - 40;

        if (dialog == Dialog.ADD) {
            title = "Add Account";
            dh = 246;
        } else if (msCid) {
            title = "Microsoft: Client ID";
            lines = wrap("Для входа нужен Azure Client ID приложения (public client flow), одобренного Mojang: aka.ms/AppRegistration. Пароль клиент не видит - вход происходит на сайте Microsoft.", inner, false, S_SMALL);
            dh = 150 + lines.size() * 15;
        } else if (st == AltManager.MsLogin.State.ERROR) {
            title = "Ошибка входа";
            lines = wrap(login.error, inner, false, S_BODY);
            dh = 122 + lines.size() * 17;
        } else if (st == AltManager.MsLogin.State.WAITING) {
            title = "Вход через Microsoft";
            dh = 262;
        } else {
            title = "Вход через Microsoft";
            dh = 130;
        }

        int dx = px + (pw - dw) / 2;
        int dy = py + (ph - dh) / 2 + Math.round((1f - dlgT) * 14f);
        hits.add(new Hit(dx, dy, dw, dh, K_DLG_BG, null));
        Draw.shadow(c, dx, dy, dw, dh, 12, 6, 12);
        Draw.rrectV(c, dx, dy, dw, dh, 12, 0xFF151D38, 0xFF0A0F20);
        Draw.border(c, dx, dy, dw, dh, 12, Draw.alpha(accent, 120));
        Draw.rectH(c, dx + 16, dy, dw - 32, 2, Draw.alpha(accent, 0), Draw.alpha(accent, 200));
        Fonts.draw(c, title, dx + 20, dy + 26, TXT, true, S_TITLE, false);

        int bx = dx + 20, bw = dw - 40, cy = dy + 52;
        int btnY = dy + dh - 20 - 30;

        if (dialog == Dialog.ADD) {
            String t = nickField.text();
            String err = nickError(t);
            boolean showErr = err != null && (!t.isEmpty() || attempted);
            drawField(c, nickField, bx, cy, bw, 34, accent, true, showErr);
            hits.add(new Hit(bx, cy, bw, 34, K_DLG_FIELD, null));
            String counter = t.length() + "/" + AltAccount.MAX_LEN;
            Fonts.drawRight(c, counter, bx + bw, cy + 48, TXT3, false, S_SMALL, false);
            Fonts.draw(c, Fonts.trim(showErr ? err : "Допустимы A-Z, a-z, 0-9 и _", bw - 50, false, S_SMALL), bx, cy + 48, showErr ? RED : TXT3, false, S_SMALL, false);
            List<String> note = wrap("Offline-профиль - только ник. Это не вход в Microsoft: серверы с проверкой лицензии такой ник не примут.", bw, false, S_SMALL);
            int ny = cy + 72;
            for (String s : note) { Fonts.draw(c, s, bx, ny, AMBER, false, S_SMALL, false); ny += 15; }
            int w2 = 100, w1 = 110;
            button(c, "Cancel", K_DLG_CANCEL, bx + bw - w2, btnY, w2, 30, accent, false, true);
            button(c, "Create", K_DLG_OK, bx + bw - w2 - 8 - w1, btnY, w1, 30, accent, true, err == null);
        } else if (msCid) {
            int ly = cy;
            for (String s : lines) { Fonts.draw(c, s, bx, ly, TXT2, false, S_SMALL, false); ly += 15; }
            drawField(c, clientIdField, bx, ly + 4, bw, 34, accent, true, false);
            hits.add(new Hit(bx, ly + 4, bw, 34, K_DLG_FIELD, null));
            boolean ok = clientIdField.text().trim().length() >= 8;
            button(c, "Cancel", K_DLG_CANCEL, bx + bw - 100, btnY, 100, 30, accent, false, true);
            button(c, "Continue", K_DLG_OK, bx + bw - 100 - 8 - 110, btnY, 110, 30, accent, true, ok);
        } else if (st == AltManager.MsLogin.State.ERROR) {
            int ly = cy;
            for (String s : lines) { Fonts.draw(c, s, bx, ly, RED, false, S_BODY, false); ly += 17; }
            button(c, "Close", K_DLG_CANCEL, bx + bw - 90, btnY, 90, 30, accent, false, true);
            button(c, "Retry", K_DLG_RETRY, bx + bw - 90 - 8 - 90, btnY, 90, 30, accent, true, true);
            int idW = btnW("Client ID");
            button(c, "Client ID", K_DLG_CHANGE_ID, bx, btnY, idW, 30, accent, false, true);
        } else if (st == AltManager.MsLogin.State.WAITING) {
            Fonts.draw(c, "Откройте страницу и введите код:", bx, cy, TXT2, false, S_BODY, false);
            Fonts.draw(c, Fonts.trim(login.url, bw, false, S_SMALL), bx, cy + 20, accent, false, S_SMALL, false);
            int codeH = 52;
            Draw.rrect(c, bx, cy + 38, bw, codeH, 9, 0xFF0C1122);
            Draw.border(c, bx, cy + 38, bw, codeH, 9, Draw.alpha(accent, 150));
            Fonts.drawCentered(c, login.userCode, bx + bw / 2, cy + 38 + codeH / 2, TXT, true, 1.9f, false);
            long left = Math.max(0, (login.expiresAt - System.currentTimeMillis()) / 1000);
            String wait = "Ожидание подтверждения" + ".".repeat(1 + (int) (System.currentTimeMillis() / 400 % 3)) + "  (" + left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60 + ")";
            Fonts.draw(c, wait, bx, cy + 38 + codeH + 16, TXT3, false, S_SMALL, false);
            int cw = btnW("Copy code"), ow = btnW("Open page");
            button(c, "Copy code", K_DLG_COPY, bx, btnY, cw, 30, accent, false, true);
            button(c, "Open page", K_DLG_OPEN, bx + cw + 8, btnY, ow, 30, accent, false, true);
            button(c, "Cancel", K_DLG_CANCEL, bx + bw - 90, btnY, 90, 30, accent, false, true);
        } else {
            Fonts.draw(c, "Связь с Microsoft" + ".".repeat(1 + (int) (System.currentTimeMillis() / 400 % 3)), bx, cy + 8, TXT2, false, S_BODY, false);
            button(c, "Cancel", K_DLG_CANCEL, bx + bw - 90, btnY, 90, 30, accent, false, true);
        }
    }

    private String nickError(String t) {
        String e = AltAccount.validateName(t);
        if (e != null) return e;
        if (AltManager.store().hasOffline(t)) return "Профиль с таким ником уже есть";
        return null;
    }

    /** Следит за входом Microsoft: при получении кода копирует его и открывает страницу, при успехе закрывает окно. */
    private void pollLogin() {
        if (login.state == AltManager.MsLogin.State.WAITING && !login.introDone) {
            login.introDone = true;
            try { client.keyboard.setClipboard(login.userCode); } catch (Throwable ignored) {}
            openUrl(login.url);
        }
        if (login.state == AltManager.MsLogin.State.SUCCESS) {
            String name = login.resultName;
            login = null;
            closeDialog();
            toast("Microsoft-аккаунт добавлен: " + name, true);
            for (AltAccount a : AltManager.store().list()) if (a.name.equals(name)) { selected = a; ensureVisible = a; }
        }
    }

    private void closeDialog() {
        if (login != null) { login.cancel(); login = null; }
        dialog = Dialog.NONE;
        focus = null;
        attempted = false;
        askClientId = false;
    }

    private void openAdd() {
        dialog = Dialog.ADD;
        nickField.set("");
        attempted = false;
        focus = nickField;
        dlgT = animated() ? 0f : 1f;
    }

    private void openMicrosoft() {
        dialog = Dialog.MS;
        dlgT = animated() ? 0f : 1f;
        if (AltManager.store().msClientId().isEmpty()) { askClientId = true; clientIdField.set(""); focus = clientIdField; }
        else startLogin();
    }

    private void startLogin() {
        askClientId = false;
        focus = null;
        login = AltManager.startMicrosoftLogin();
    }

    // ------------------------------------------------------------------ тосты

    private void toasts(DrawContext c, int px, int py, int pw, int ph, int statusY) {
        long now = System.currentTimeMillis();
        int y = statusY - 8;
        for (int i = toasts.size() - 1; i >= 0; i--) {
            Toast t = toasts.get(i);
            long left = t.until() - now;
            float a = Math.max(0.06f, Math.min(1f, left / 300f));
            int maxW = pw - 60;
            String s = Fonts.trim(t.text(), maxW - 28, false, S_BODY);
            int w = Fonts.width(s, false, S_BODY) + 28, h = 26;
            int x = px + (pw - w) / 2;
            y -= h;
            int col = t.ok() ? GREEN : RED;
            Draw.shadow(c, x, y, w, h, 8, 3, 10);
            Draw.rrect(c, x, y, w, h, 8, Draw.mulAlpha(0xF0101830, a));
            Draw.border(c, x, y, w, h, 8, Draw.alpha(col, Math.round(170 * a)));
            Draw.rrect(c, x + 6, y + 6, 3, h - 12, 1, Draw.alpha(col, Math.round(255 * a)));
            Fonts.draw(c, s, x + 16, y + h / 2, Draw.mulAlpha(TXT, a), false, S_BODY, false);
            y -= 6;
        }
    }

    // ------------------------------------------------------------------ действия

    private void doSwitch(AltAccount a) {
        if (a.type == AltAccount.Type.MICROSOFT && a.needsRelogin) { openMicrosoft(); return; }
        AltManager.switchTo(a, (ok, msg) -> toast(msg, ok));
    }

    private void doDelete(AltAccount a) {
        if (!a.removable()) return;
        if (a == confirmDelete) {
            int idx = view.indexOf(a);
            confirmDelete = null;
            String n = a.name;
            if (AltManager.remove(a)) {
                toast("Удалён профиль: " + n, true);
                rebuild();
                if (!view.isEmpty()) { selected = view.get(Math.min(Math.max(0, idx), view.size() - 1)); ensureVisible = selected; }
            } else toast("Не удалось удалить профиль", false);
        } else {
            confirmDelete = a;
            confirmUntil = System.currentTimeMillis() + 3000;
        }
    }

    private void submitAdd() {
        attempted = true;
        String t = nickField.text();
        String err = nickError(t);
        if (err != null) return;
        try {
            AltAccount a = AltManager.addOffline(t);
            closeDialog();
            rebuild();
            selected = a;
            ensureVisible = a;
            toast("Создан профиль: " + a.name, true);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage(), false);
        }
    }

    private void submitClientId() {
        String id = clientIdField.text().trim();
        if (id.length() < 8) return;
        AltManager.store().setMsClientId(id);
        startLogin();
    }

    // ------------------------------------------------------------------ ввод

    @Override
    public boolean mouseClicked(double rawMx, double rawMy, int button) {
        float scale = (float) ui().scale.value;
        double mx = width / 2.0 + (rawMx - width / 2.0) / scale, my = height / 2.0 + (rawMy - height / 2.0) / scale;
        if (button != 0) return true;
        AltAccount prevConfirm = confirmDelete;
        for (int i = hits.size() - 1; i >= 0; i--) { // последние нарисованные - сверху
            Hit h = hits.get(i);
            if (!h.in(mx, my)) continue;
            if (dialog != Dialog.NONE && h.kind != K_DLG_BG && h.kind < K_DLG_OK) continue; // под диалогом кликать нельзя
            if (dialog != Dialog.NONE && (h.kind == K_ROW || h.kind == K_USE || h.kind == K_DEL || h.kind == K_RELOGIN || h.kind == K_LIST)) continue;
            if (h.kind != K_DEL) confirmDelete = null;
            handleHit(h, prevConfirm);
            return true;
        }
        if (dialog == Dialog.NONE) { confirmDelete = null; focus = null; }
        return true;
    }

    private void handleHit(Hit h, AltAccount prevConfirm) {
        switch (h.kind) {
            case K_ADD -> openAdd();
            case K_RANDOM -> {
                try {
                    AltAccount a = AltManager.addRandom();
                    rebuild();
                    selected = a;
                    ensureVisible = a;
                    toast("Создан профиль: " + a.name, true);
                } catch (IllegalArgumentException e) { toast(e.getMessage(), false); }
            }
            case K_MS -> openMicrosoft();
            case K_REFRESH -> refreshList();
            case K_SEARCH -> focus = search;
            case K_LIST -> focus = null;
            case K_DLG_FIELD -> focus = dialog == Dialog.ADD ? nickField : clientIdField;
            case K_DLG_OK -> { if (dialog == Dialog.ADD) submitAdd(); else submitClientId(); }
            case K_DLG_CANCEL -> closeDialog();
            case K_DLG_COPY -> { if (login != null) { client.keyboard.setClipboard(login.userCode); toast("Код скопирован", true); } }
            case K_DLG_OPEN -> { if (login != null) openUrl(login.url); }
            case K_DLG_RETRY -> { if (login != null) login.cancel(); startLogin(); }
            case K_DLG_CHANGE_ID -> {
                if (login != null) { login.cancel(); login = null; }
                askClientId = true;
                clientIdField.set(AltManager.store().msClientId());
                focus = clientIdField;
            }
            case K_USE -> { AltAccount a = (AltAccount) h.ref; selected = a; doSwitch(a); }
            case K_RELOGIN -> { selected = (AltAccount) h.ref; openMicrosoft(); }
            case K_DEL -> {
                AltAccount a = (AltAccount) h.ref;
                selected = a;
                confirmDelete = prevConfirm; // doDelete сам решает, это первый клик или подтверждение
                doDelete(a);
            }
            case K_ROW -> {
                AltAccount a = (AltAccount) h.ref;
                long now = System.currentTimeMillis();
                if (a == lastClickRow && now - lastClickMs < 350) { doSwitch(a); lastClickRow = null; }
                else { lastClickRow = a; lastClickMs = now; }
                selected = a;
                focus = null;
            }
            default -> {}
        }
    }

    private void refreshList() {
        String warn = AltManager.reload();
        rebuild();
        if (warn != null) toast(warn, false);
        else toast("Список обновлён: " + (all.size() - 1) + " профилей", true);
    }

    @Override
    public boolean mouseScrolled(double rawMx, double rawMy, double horizontal, double vertical) {
        if (dialog != Dialog.NONE) return true;
        scrollTarget -= (float) vertical * 40f;
        return true;
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (focus != null) {
            focus.insert(String.valueOf(chr));
            return true;
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (dialog != Dialog.NONE) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { closeDialog(); return true; }
            if (enter) {
                if (dialog == Dialog.ADD) submitAdd();
                else if (askClientId || login == null) submitClientId();
                else if (login.state == AltManager.MsLogin.State.ERROR) { login.cancel(); startLogin(); }
                return true;
            }
            if (focus != null && focus.key(key, mods)) return true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (focus == search && !search.text().isEmpty()) { search.set(""); return true; }
            if (focus != null) { focus = null; return true; }
            close();
            return true;
        }
        if (focus == search && search.key(key, mods)) return true;
        if (key == GLFW.GLFW_KEY_F5) { refreshList(); return true; }
        if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP) {
            if (view.isEmpty()) return true;
            int i = selected == null ? -1 : view.indexOf(selected);
            i = key == GLFW.GLFW_KEY_DOWN ? Math.min(view.size() - 1, i + 1) : Math.max(0, i < 0 ? 0 : i - 1);
            selected = view.get(i);
            ensureVisible = selected;
            confirmDelete = null;
            return true;
        }
        if (enter && selected != null) { doSwitch(selected); return true; }
        if (key == GLFW.GLFW_KEY_DELETE && selected != null && focus == null) { doDelete(selected); return true; }
        return super.keyPressed(key, scan, mods);
    }
}
