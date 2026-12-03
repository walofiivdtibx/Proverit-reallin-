package com.reallin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Экран Alt Manager. Оформление повторяет Click GUI: те же цвета, скругления (Draw), шрифт Inter (Fonts),
 * масштаб/прозрачность/акцент/анимации берутся из модуля Interface. Весь текст идёт через Fonts, геометрия - через Draw.
 * Анимации привязаны ко времени (не к FPS), в кадре нет выделений памяти, кроме редких перестроений списка.
 */
public class AltManagerScreen extends Screen {
    private enum Modal { NONE, ADD, DELETE, MS }

    // размеры (логические пиксели, как в ClickGuiScreen)
    private static final int PANEL_W = 780, PANEL_H = 500, MARGIN = 16, PAD = 16, STATUS_H = 28;
    private static final int ROW_H = 44, ROW_GAP = 6, SIDE_W = 212;
    private static final float S_BODY = Fonts.MD, S_SMALL = Fonts.SM, S_TITLE = Fonts.LG;
    private static final int TXT = 0xFFF2F5FB, TXT2 = 0xFFB4BED3, TXT3 = 0xFF7A869F, AMBER = 0xFFFFC55C, RED = 0xFFFF5C7A, GOOD = 0xFF4BE08A;
    private static final int[] AVATAR = { 0xFF3C8CFF, 0xFF4FD1E8, 0xFF8A5CFF, 0xFF5CFF8A, 0xFFFF5C7A, 0xFFFFC55C };

    // виды действий (kind у Hit)
    private static final int K_ROW = 1, K_SWITCH = 2, K_ADD = 3, K_RANDOM = 4, K_MS = 5, K_DELETE = 6, K_REFRESH = 7, K_BACK = 8, K_SEARCH = 9,
            K_OK = 20, K_CANCEL = 21, K_COPY = 22, K_OPEN = 23, K_RETRY = 24, K_CLIENTID = 25, K_FIELD = 26;

    private record Hit(int x, int y, int w, int h, int kind, Object ref) {
        boolean in(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    /** Строка списка. hov/sel - текущие значения анимации (меняются на месте, без аллокаций). */
    private static final class Entry {
        final AltAccount a;
        final long bornNs;      // 0 - появилась не сейчас
        final long ghostNs;     // 0 - живая; иначе момент удаления (строка схлопывается и исчезает)
        final String sub;
        float hov, sel;
        Entry(AltAccount a, long bornNs, long ghostNs) {
            this.a = a; this.bornNs = bornNs; this.ghostNs = ghostNs;
            this.sub = a.type == AltAccount.Type.MICROSOFT
                    ? "Microsoft  -  лицензия  -  " + a.uuid.toString().substring(0, 8)
                    : "Offline  -  " + a.uuid.toString().substring(0, 8);
        }
    }

    private static final class TextField {
        final int max;
        String text = "";
        TextField(int max) { this.max = max; }
        void type(char ch) { if (ch >= 32 && ch != 127 && text.length() < max) text += ch; }
        void back() { if (!text.isEmpty()) text = text.substring(0, text.length() - 1); }
        void paste(String s) { if (s != null) for (int i = 0; i < s.length(); i++) type(s.charAt(i)); }
    }

    private final Screen parent;
    private final AltManager mgr = AltManager.INSTANCE;
    private final List<Hit> hits = new ArrayList<>();
    private final List<Hit> modalHits = new ArrayList<>();
    private final List<Entry> entries = new ArrayList<>();
    private final float[] btnHover = new float[32];

    private long openNs, lastNs;
    private float k = 1f, ga = 1f, g = 1f;           // k - шаг сглаживания кадра, g - общая прозрачность появления, ga - текущая прозрачность рисования
    private double hoverX = -9999, hoverY = -9999;
    private int builtVersion = -1;
    private String builtFilter = "";
    private boolean ghosts;

    private final TextField search = new TextField(32);
    private boolean searchFocus;
    private String selectedId, revealId, lastClickId;
    private long lastClickMs;
    private float scrollTarget, scrollCur;
    private int listX, listY, listW, listH;

    private Modal modal = Modal.NONE;
    private float modalT;
    private final TextField modalField = new TextField(40);
    private String modalError = "", deleteId;
    private boolean msNeedId;
    private AltManager.LoginFlow flow;

    public AltManagerScreen(Screen parent) {
        super(Text.literal("Alt Manager"));
        this.parent = parent;
    }

    @Override public boolean shouldPause() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public void close() { MinecraftClient.getInstance().setScreen(parent); }

    @Override
    protected void init() {
        if (openNs == 0) openNs = System.nanoTime();
        mgr.refreshSessionName();
    }

    @Override
    public void removed() { if (flow != null) flow.cancel(); }

    private InterfaceModule ui() { return ReallinClient.modules.interfaceModule; }
    private int accent() { return ui().accent.value | 0xFF000000; }
    private float op() { return (float) (ui().opacity.value / 100.0); }

    // ------------------------------------------------------------------ рисование (с учётом общей прозрачности ga)

    private int a(int col) { return Draw.mulAlpha(col, ga); }
    private void rr(DrawContext c, int x, int y, int w, int h, int r, int col) { Draw.rrect(c, x, y, w, h, r, a(col)); }
    private void rrv(DrawContext c, int x, int y, int w, int h, int r, int t, int b) { Draw.rrectV(c, x, y, w, h, r, a(t), a(b)); }
    private void bd(DrawContext c, int x, int y, int w, int h, int r, int col) { Draw.border(c, x, y, w, h, r, a(col)); }
    private void fill(DrawContext c, int x1, int y1, int x2, int y2, int col) { c.fill(x1, y1, x2, y2, a(col)); }

    private void txt(DrawContext c, String s, int x, int cy, int col, boolean bold, float sc) {
        int col2 = a(col);
        if ((col2 >>> 24) == 0) return; // Fonts.draw трактует нулевую альфу как "непрозрачный"
        Fonts.draw(c, s, x, cy, col2, bold, sc, false);
    }
    private void txtR(DrawContext c, String s, int right, int cy, int col, boolean bold, float sc) { txt(c, s, right - Fonts.width(s, bold, sc), cy, col, bold, sc); }
    private void txtC(DrawContext c, String s, int cx, int cy, int col, boolean bold, float sc) { txt(c, s, cx - Fonts.width(s, bold, sc) / 2, cy, col, bold, sc); }

    private boolean hover(int x, int y, int w, int h) {
        return modal == Modal.NONE && hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h;
    }
    private boolean hoverModal(int x, int y, int w, int h) { return hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h; }

    private double[] toLogical(double mx, double my) {
        float s = (float) ui().scale.value;
        double px = width / 2.0, py = height / 2.0;
        return new double[] { px + (mx - px) / s, py + (my - py) / s };
    }

    // ------------------------------------------------------------------ список

    private AltAccount selected() { return mgr.find(selectedId); }

    /** Перестраивает строки при изменении данных/фильтра. Новые строки получают анимацию появления, удалённые - схлопывания. */
    private void rebuild(long now) {
        String f = search.text.trim().toLowerCase(Locale.ROOT);
        boolean filterChanged = !f.equals(builtFilter);
        List<AltAccount> src = mgr.accounts();
        List<Entry> next = new ArrayList<>(src.size() + 2);
        Set<String> have = new HashSet<>();
        boolean first = builtVersion < 0;
        boolean anim = ui().animations.value && !filterChanged && !first;
        if (anim) {
            for (Entry e : entries) {
                AltAccount cur = mgr.find(e.a.id);
                if (cur != null) {
                    if (!matches(cur, f)) continue;
                    Entry ne = new Entry(cur, e.bornNs, 0);
                    ne.hov = e.hov; ne.sel = e.sel;
                    next.add(ne); have.add(cur.id);
                } else if (e.ghostNs != 0 && now - e.ghostNs < 190_000_000L) {
                    next.add(e);
                } else if (e.ghostNs == 0) {
                    next.add(new Entry(e.a, 0, now));
                }
            }
        }
        for (AltAccount acc : src) {
            if (have.contains(acc.id) || !matches(acc, f)) continue;
            boolean isNew = anim;
            if (anim) for (Entry e : entries) if (e.a.id.equals(acc.id)) { isNew = false; break; }
            next.add(new Entry(acc, isNew ? now : 0, 0));
        }
        entries.clear();
        entries.addAll(next);
        ghosts = false;
        for (Entry e : entries) if (e.ghostNs != 0) { ghosts = true; break; }
        builtVersion = mgr.version();
        builtFilter = f;
        if (selectedId != null && mgr.find(selectedId) == null) selectedId = null;
    }

    private static boolean matches(AltAccount a, String f) { return f.isEmpty() || a.name.toLowerCase(Locale.ROOT).contains(f); }

    private float rowFactor(Entry e, long now) {
        if (e.ghostNs != 0) return Math.max(0f, 1f - (now - e.ghostNs) / 1.8e8f);
        if (e.bornNs != 0) { float t = Math.min(1f, (now - e.bornNs) / 2.2e8f); return 1f - (1f - t) * (1f - t); }
        return 1f;
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(DrawContext c, int rawMx, int rawMy, float delta) {
        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0.016f : Math.min(0.1f, (now - lastNs) / 1.0e9f);
        lastNs = now;
        boolean animated = ui().animations.value;
        k = animated ? 1f - (float) Math.exp(-dt * 14f) : 1f;
        float open = animated ? Math.min(1f, (now - openNs) / 2.2e8f) : 1f;
        open = 1f - (1f - open) * (1f - open) * (1f - open);
        g = open; ga = g;
        modalT += ((modal != Modal.NONE ? 1f : 0f) - modalT) * k;
        if (modalT < 0.003f && modal == Modal.NONE) modalT = 0f;

        float scale = (float) ui().scale.value;
        double[] log = toLogical(rawMx, rawMy);
        hoverX = log[0]; hoverY = log[1];

        if (mgr.version() != builtVersion || !search.text.trim().toLowerCase(Locale.ROOT).equals(builtFilter)
                || (ghosts && anyGhostDone(now))) rebuild(now);

        if (modal == Modal.MS && flow != null && flow.state == AltManager.LoginFlow.State.DONE) { flow = null; modal = Modal.NONE; }

        hits.clear();
        modalHits.clear();

        renderBackground(c, rawMx, rawMy, delta);
        c.fillGradient(0, 0, width, height, Draw.mulAlpha(0x8C060912, g), Draw.mulAlpha(0xCC040610, g));

        float s2 = scale * (0.97f + 0.03f * open);
        c.getMatrices().push();
        c.getMatrices().translate(width / 2.0, height / 2.0 + (1f - open) * 10.0, 0);
        c.getMatrices().scale(s2, s2, 1f);
        c.getMatrices().translate(-width / 2.0, -height / 2.0, 0);

        int accent = accent();
        float op = op();
        int pw = Math.min(PANEL_W, Math.round(width / scale) - MARGIN * 2);
        int ph = Math.min(PANEL_H, Math.round(height / scale) - MARGIN * 2);
        int px = (width - pw) / 2, py = (height - ph) / 2;

        ga = g;
        if (g > 0.01f) Draw.shadow(c, px, py, pw, ph, 14, 6, Math.round(10 * g));
        rrv(c, px, py, pw, ph, 14, Draw.mulAlpha(0xFF111831, 0.45f + 0.55f * op), Draw.mulAlpha(0xFF070A15, 0.45f + 0.55f * op));
        bd(c, px, py, pw, ph, 14, 0x24FFFFFF);
        int half = (pw - 40) / 2;
        Draw.rectH(c, px + 20, py, half, 2, Draw.alpha(accent, 0), Draw.alpha(accent, Math.round(220 * g)));
        Draw.rectH(c, px + 20 + half, py, pw - 40 - half, 2, Draw.alpha(accent, Math.round(220 * g)), Draw.alpha(accent, 0));

        int bodyL = px + PAD, bodyT = py + PAD, bodyR = px + pw - PAD, bodyB = py + ph - STATUS_H - 4;
        boolean compact = pw < 560;

        // заголовок
        txt(c, "Alt Manager", bodyL, bodyT + 11, TXT, true, S_TITLE);
        String ses = "Сессия: " + (mgr.sessionName().isEmpty() ? "-" : mgr.sessionName());
        int sesW = Fonts.width(ses, false, S_SMALL);
        txtR(c, Fonts.trim(ses, Math.max(60, bodyR - bodyL - 150), false, S_SMALL), bodyR, bodyT + 11, TXT3, false, S_SMALL);
        fill(c, bodyL, bodyT + 28, bodyR, bodyT + 29, 0x1AFFFFFF);

        int areaTop = bodyT + 40;
        int sideW = compact ? 0 : SIDE_W;
        listX = bodyL;
        listW = compact ? bodyR - bodyL : bodyR - bodyL - sideW - PAD;

        // поле поиска
        searchBox(c, listX, areaTop, listW, 28, accent);
        listY = areaTop + 36;
        int actionsH = compact ? 2 * 30 + 6 : 0;
        int listBottom = compact ? bodyB - actionsH - 10 : bodyB;
        listH = Math.max(40, listBottom - listY);

        list(c, now, accent, op);

        if (compact) actions(c, bodyL, bodyB - actionsH, bodyR - bodyL, actionsH, 4, accent, op);
        else {
            int sx = listX + listW + PAD;
            sessionCard(c, sx, areaTop, sideW, accent, op);
            int by = areaTop + 86;
            actions(c, sx, by, sideW, bodyB - by, 1, accent, op);
        }

        // статус-бар
        int sy = py + ph - STATUS_H;
        fill(c, px + 14, sy, px + pw - 14, sy + 1, 0x16FFFFFF);
        int cy = sy + STATUS_H / 2 + 1;
        rr(c, px + 20, cy - 3, 6, 6, 3, accent);
        txt(c, "Minecraft 1.21.4", px + 33, cy, TXT3, false, S_SMALL);
        txtR(c, ReallinClient.NAME, px + pw - 20, cy, TXT3, false, S_SMALL);
        boolean toast = !mgr.status().isEmpty() && System.currentTimeMillis() - mgr.statusAt() < 6000;
        String msg = toast ? mgr.status()
                : "ЛКМ: выбрать   Двойной клик / Enter: войти   Del: удалить   Колесо: прокрутка   Esc: назад";
        int hintMax = pw - 33 - 130 - 40 - Fonts.width("Minecraft 1.21.4", false, S_SMALL);
        if (hintMax > 200) txtC(c, Fonts.trim(msg, hintMax, false, S_SMALL), px + pw / 2, cy, toast ? (mgr.statusOk() ? GOOD : RED) : TXT3, false, S_SMALL);

        if (modalT > 0f) modalLayer(c, accent, op);
        c.getMatrices().pop();
    }

    private boolean anyGhostDone(long now) {
        for (Entry e : entries) if (e.ghostNs != 0 && now - e.ghostNs >= 190_000_000L) return true;
        return false;
    }

    private void searchBox(DrawContext c, int x, int y, int w, int h, int accent) {
        boolean foc = searchFocus && modal == Modal.NONE;
        boolean hov = hover(x, y, w, h);
        rrv(c, x, y, w, h, 8, hov || foc ? 0xFF1B2444 : 0xFF141C34, 0xFF0E1426);
        bd(c, x, y, w, h, 8, foc ? Draw.alpha(accent, 200) : 0x1CFFFFFF);
        String shown = search.text;
        if (shown.isEmpty() && !foc) txt(c, "Поиск по нику...", x + 12, y + h / 2, TXT3, false, S_BODY);
        else txt(c, Fonts.trim(shown, w - 50, false, S_BODY), x + 12, y + h / 2, TXT, false, S_BODY);
        if (foc && (System.currentTimeMillis() / 500) % 2 == 0) {
            int cx = x + 12 + Fonts.width(Fonts.trim(shown, w - 50, false, S_BODY), false, S_BODY) + 1;
            fill(c, cx, y + 7, cx + 1, y + h - 7, TXT);
        }
        String cnt = mgr.loaded() ? (entries.size() == mgr.accounts().size() ? mgr.accounts().size() + "" : entries.size() + "/" + mgr.accounts().size()) : "...";
        txtR(c, cnt, x + w - 10, y + h / 2, TXT3, false, S_SMALL);
        hits.add(new Hit(x, y, w, h, K_SEARCH, null));
    }

    private void list(DrawContext c, long now, int accent, float op) {
        int x = listX, y = listY, w = listW, h = listH;
        if (!mgr.loaded()) { txt(c, "Загрузка...", x + 4, y + 14, TXT3, false, S_BODY); return; }
        if (entries.isEmpty()) {
            boolean filtered = !search.text.trim().isEmpty();
            txt(c, filtered ? "Ничего не найдено" : "Аккаунтов пока нет", x + 4, y + 14, TXT2, false, S_BODY);
            if (!filtered) txt(c, Fonts.trim("Нажмите Random или Add Account, чтобы создать первый профиль", w - 8, false, S_SMALL), x + 4, y + 34, TXT3, false, S_SMALL);
            return;
        }

        int total = 0;
        for (Entry e : entries) total += Math.round((ROW_H + ROW_GAP) * rowFactor(e, now));
        total = Math.max(0, total - ROW_GAP);
        int maxScroll = Math.max(0, total - h);

        if (revealId != null) { // прокрутить к строке (после добавления / навигации с клавиатуры)
            int yy = 0;
            for (Entry e : entries) {
                int fh = Math.round((ROW_H + ROW_GAP) * rowFactor(e, now));
                if (e.a.id.equals(revealId)) {
                    if (yy < scrollTarget) scrollTarget = yy;
                    else if (yy + ROW_H > scrollTarget + h) scrollTarget = yy + ROW_H - h;
                    break;
                }
                yy += fh;
            }
            revealId = null;
        }
        scrollTarget = Math.max(0f, Math.min(maxScroll, scrollTarget));
        scrollCur += (scrollTarget - scrollCur) * k;
        if (Math.abs(scrollTarget - scrollCur) < 0.4f) scrollCur = scrollTarget;
        int off = Math.round(scrollCur);

        int clipT = y, clipB = y + h;
        c.enableScissor(x - 6, clipT, x + w + 8, clipB);
        int ry = y - off;
        float saved = ga;
        for (Entry e : entries) {
            float f = rowFactor(e, now);
            int slot = Math.round((ROW_H + ROW_GAP) * f);
            if (ry + ROW_H < clipT) { ry += slot; continue; }
            if (ry > clipB) break;
            ga = saved * f;
            drawRow(c, e, x + Math.round((1f - f) * 18f), ry, w - 8, accent, op, clipT, clipB, e.ghostNs == 0);
            ry += slot;
        }
        ga = saved;
        if (maxScroll > 0) {
            int trackH = h - 4;
            int thumbH = Math.max(18, trackH * Math.min(h, total) / Math.max(1, total));
            int thumbY = clipT + 2 + Math.round((trackH - thumbH) * (float) off / maxScroll);
            rr(c, x + w + 1, thumbY, 3, thumbH, 1, Draw.alpha(accent, 170));
        }
        c.disableScissor();
    }

    private void drawRow(DrawContext c, Entry e, int x, int y, int w, int accent, float op, int clipT, int clipB, boolean live) {
        AltAccount acc = e.a;
        boolean active = mgr.isActive(acc);
        boolean sel = acc.id.equals(selectedId);
        boolean hov = live && hoverY >= clipT && hoverY < clipB && hover(x, y, w, ROW_H);
        e.hov += ((hov ? 1f : 0f) - e.hov) * k;
        e.sel += ((sel ? 1f : 0f) - e.sel) * k;
        float emph = Math.max(e.sel, active ? 0.55f : 0f);
        float cardOp = 0.4f + 0.6f * op;

        if (e.sel > 0.02f) rr(c, x - 3, y - 3, w + 6, ROW_H + 6, 12, Draw.alpha(accent, Math.round(30 * e.sel)));
        int top = Draw.lerp(Draw.lerp(0xFF141C34, 0xFF1A2442, e.hov), Draw.lerp(0xFF141C34, accent, 0.26f), emph);
        int bot = Draw.lerp(Draw.lerp(0xFF0E1426, 0xFF131B33, e.hov), Draw.lerp(0xFF0E1426, accent, 0.12f), emph);
        rrv(c, x, y, w, ROW_H, 9, Draw.mulAlpha(top, cardOp), Draw.mulAlpha(bot, cardOp));
        bd(c, x, y, w, ROW_H, 9, Draw.lerp(0x1CFFFFFF, Draw.alpha(accent, 170), emph));
        if (active) rr(c, x + 5, y + 10, 3, ROW_H - 20, 1, GOOD);

        int col = AVATAR[(acc.name.hashCode() & 0x7FFFFFFF) % AVATAR.length];
        rr(c, x + 14, y + 6, 32, 32, 8, Draw.alpha(col, 54));
        bd(c, x + 14, y + 6, 32, 32, 8, Draw.alpha(col, 150));
        txtC(c, acc.name.substring(0, 1).toUpperCase(Locale.ROOT), x + 30, y + 22, col, true, 1.2f);

        // чипы справа
        int rx = x + w - 10;
        int chipsW = 0;
        String type = acc.type == AltAccount.Type.MICROSOFT ? "MICROSOFT" : "OFFLINE";
        int typeCol = acc.type == AltAccount.Type.MICROSOFT ? accent : TXT3;
        int tw = Fonts.width(type, true, S_SMALL) + 14;
        rr(c, rx - tw, y + ROW_H / 2 - 9, tw, 18, 6, Draw.alpha(typeCol, 38));
        txtC(c, type, rx - tw / 2, y + ROW_H / 2, typeCol, true, S_SMALL);
        chipsW += tw + 6;
        if (active) {
            String s = "АКТИВЕН";
            int aw = Fonts.width(s, true, S_SMALL) + 14;
            rr(c, rx - chipsW - aw, y + ROW_H / 2 - 9, aw, 18, 6, Draw.alpha(GOOD, 44));
            txtC(c, s, rx - chipsW - aw / 2, y + ROW_H / 2, GOOD, true, S_SMALL);
            chipsW += aw + 6;
        }
        int nameMax = Math.max(30, w - 58 - chipsW - 14);
        txt(c, Fonts.trim(acc.name, nameMax, true, S_BODY), x + 56, y + 16, TXT, true, S_BODY);
        txt(c, Fonts.trim(e.sub, nameMax, false, S_SMALL), x + 56, y + 31, TXT3, false, S_SMALL);

        if (live) {
            int y1 = Math.max(y, clipT), y2 = Math.min(y + ROW_H, clipB);
            if (y2 > y1) hits.add(new Hit(x, y1, w, y2 - y1, K_ROW, acc.id));
        }
    }

    // ------------------------------------------------------------------ правая колонка / кнопки

    private void sessionCard(DrawContext c, int x, int y, int w, int accent, float op) {
        int h = 78;
        rrv(c, x, y, w, h, 10, Draw.mulAlpha(0xFF141C34, 0.4f + 0.6f * op), Draw.mulAlpha(0xFF0E1426, 0.4f + 0.6f * op));
        bd(c, x, y, w, h, 10, 0x1CFFFFFF);
        rr(c, x + 8, y + 10, 3, h - 20, 1, accent);
        txt(c, "ТЕКУЩАЯ СЕССИЯ", x + 20, y + 14, TXT3, true, S_SMALL);
        String n = mgr.sessionName().isEmpty() ? "-" : mgr.sessionName();
        txt(c, Fonts.trim(n, w - 34, true, S_TITLE), x + 20, y + 36, TXT, true, S_TITLE);
        AltAccount act = mgr.active();
        String sub = act == null ? "не из списка" : act.type == AltAccount.Type.MICROSOFT ? "Microsoft-аккаунт" : "Offline-профиль";
        txt(c, sub, x + 20, y + 58, act == null ? TXT3 : GOOD, false, S_SMALL);
    }

    private void actions(DrawContext c, int x, int y, int w, int availH, int cols, int accent, float op) {
        AltAccount sel = selected();
        boolean canSwitch = sel != null && !mgr.switching() && mgr.loaded();
        boolean ready = mgr.loaded();
        String[] labels = { "Войти", "Add Account", "Random", "Microsoft", "Удалить", "Обновить", "Назад" };
        int[] kinds = { K_SWITCH, K_ADD, K_RANDOM, K_MS, K_DELETE, K_REFRESH, K_BACK };
        boolean[] en = { canSwitch, ready, ready, ready, sel != null && ready, true, true };
        int n = labels.length;
        int rows = (n + cols - 1) / cols;
        int gap = 6;
        int bh = Math.max(22, Math.min(34, (availH - (rows - 1) * gap) / rows));
        int bw = (w - (cols - 1) * gap) / cols;
        for (int i = 0; i < n; i++) {
            int bx = x + (i % cols) * (bw + gap), by = y + (i / cols) * (bh + gap);
            button(c, labels[i], bx, by, bw, bh, kinds[i], en[i], kinds[i] == K_DELETE, kinds[i] == K_SWITCH, accent, op);
        }
    }

    private void button(DrawContext c, String label, int x, int y, int w, int h, int kind, boolean enabled, boolean danger, boolean primary, int accent, float op) {
        boolean hov = enabled && hover(x, y, w, h);
        btnHover[kind] += ((hov ? 1f : 0f) - btnHover[kind]) * k;
        float t = btnHover[kind];
        int base = danger ? RED : accent;
        float save = ga;
        if (!enabled) ga = save * 0.45f;
        rrv(c, x, y, w, h, 9, Draw.mulAlpha(Draw.lerp(0xFF141C34, 0xFF1C2646, t), 0.4f + 0.6f * op), Draw.mulAlpha(0xFF0E1426, 0.4f + 0.6f * op));
        if (primary && enabled) rr(c, x, y, w, h, 9, Draw.alpha(base, 30));
        bd(c, x, y, w, h, 9, Draw.lerp(primary && enabled ? Draw.alpha(base, 120) : 0x1CFFFFFF, Draw.alpha(base, 200), t));
        if (t > 0.02f) rr(c, x, y, w, h, 9, Draw.alpha(base, Math.round(24 * t)));
        rr(c, x + 8, y + 7, 3, h - 14, 1, base);
        txt(c, Fonts.trim(label, w - 28, true, S_BODY), x + 20, y + h / 2, TXT, true, S_BODY);
        ga = save;
        if (enabled) hits.add(new Hit(x, y, w, h, kind, null));
    }

    // ------------------------------------------------------------------ модальные окна

    private void modalLayer(DrawContext c, int accent, float op) {
        float me = modalT;
        float saveG = g;
        Modal m = modal == Modal.NONE ? lastModal : modal;
        c.fill(0, 0, width, height, Draw.mulAlpha(0xB0050810, me * g));
        int mw = Math.min(400, Math.round(width / (float) ui().scale.value) - 32);
        int mh = switch (m) { case ADD -> 168; case DELETE -> 132; case MS -> msHeight(); default -> 100; };
        int mx = (width - mw) / 2, my = (height - mh) / 2;
        float sc = 0.94f + 0.06f * me;
        c.getMatrices().push();
        c.getMatrices().translate(width / 2.0, height / 2.0, 0);
        c.getMatrices().scale(sc, sc, 1f);
        c.getMatrices().translate(-width / 2.0, -height / 2.0, 0);
        ga = me * g;
        Draw.shadow(c, mx, my, mw, mh, 12, 5, Math.round(12 * ga));
        rrv(c, mx, my, mw, mh, 12, 0xFF131B35, 0xFF0A0F20);
        bd(c, mx, my, mw, mh, 12, Draw.alpha(accent, 150));
        Draw.rectH(c, mx + 16, my, mw - 32, 2, Draw.alpha(accent, 0), Draw.alpha(accent, Math.round(200 * ga)));

        int ix = mx + 18, iw = mw - 36;
        if (modal != Modal.NONE) {
            switch (m) {
                case ADD -> modalAdd(c, ix, my, iw, mh, accent);
                case DELETE -> modalDelete(c, ix, my, iw, mh);
                case MS -> modalMs(c, ix, my, iw, mh, accent);
                default -> {}
            }
        }
        c.getMatrices().pop();
        ga = saveG;
    }

    private Modal lastModal = Modal.NONE;

    private void field(DrawContext c, int x, int y, int w, String placeholder, int accent) {
        rrv(c, x, y, w, 30, 8, 0xFF1B2444, 0xFF111833);
        bd(c, x, y, w, 30, 8, Draw.alpha(accent, 200));
        String s = modalField.text;
        if (s.isEmpty()) txt(c, placeholder, x + 12, y + 15, TXT3, false, S_BODY);
        else txt(c, Fonts.trim(s, w - 24, false, S_BODY), x + 12, y + 15, TXT, false, S_BODY);
        if ((System.currentTimeMillis() / 500) % 2 == 0)
            fill(c, x + 12 + Fonts.width(Fonts.trim(s, w - 24, false, S_BODY), false, S_BODY) + 1, y + 7, x + 13 + Fonts.width(Fonts.trim(s, w - 24, false, S_BODY), false, S_BODY) + 1, y + 23, TXT);
        modalHits.add(new Hit(x, y, w, 30, K_FIELD, null));
    }

    private void mbtn(DrawContext c, String label, int x, int y, int w, int kind, boolean enabled, boolean danger, int accent) {
        boolean hov = enabled && hoverModal(x, y, w, 30);
        btnHover[kind] += ((hov ? 1f : 0f) - btnHover[kind]) * k;
        float t = btnHover[kind];
        int base = danger ? RED : accent;
        float save = ga;
        if (!enabled) ga = save * 0.4f;
        rrv(c, x, y, w, 30, 9, Draw.lerp(0xFF161F3A, 0xFF1F2A50, t), 0xFF0E1426);
        rr(c, x, y, w, 30, 9, Draw.alpha(base, Math.round(26 + 30 * t)));
        bd(c, x, y, w, 30, 9, Draw.lerp(Draw.alpha(base, 120), Draw.alpha(base, 220), t));
        txtC(c, label, x + w / 2, y + 15, TXT, true, S_BODY);
        ga = save;
        if (enabled) modalHits.add(new Hit(x, y, w, 30, kind, null));
    }

    private String addError() {
        String t = modalField.text.trim();
        if (t.isEmpty()) return null;
        String e = NickGenerator.validateCustom(t);
        if (e != null) return e;
        for (AltAccount a : mgr.accounts()) if (a.type == AltAccount.Type.OFFLINE && a.name.equalsIgnoreCase(t)) return "Такой аккаунт уже есть";
        return null;
    }

    private void modalAdd(DrawContext c, int x, int my, int w, int mh, int accent) {
        txt(c, "Add Account", x, my + 24, TXT, true, S_TITLE);
        txt(c, "Offline-профиль: только ник, без проверки лицензии", x, my + 46, TXT3, false, S_SMALL);
        field(c, x, my + 60, w, "Ник (3-16: A-Z a-z 0-9 _)", accent);
        String err = !modalError.isEmpty() ? modalError : addError();
        txt(c, err == null ? "Enter - добавить, Esc - отмена" : Fonts.trim(err, w, false, S_SMALL), x, my + 104, err == null ? TXT3 : RED, false, S_SMALL);
        boolean ok = !modalField.text.trim().isEmpty() && addError() == null;
        int bw = (w - 8) / 2;
        mbtn(c, "Добавить", x, my + mh - 40, bw, K_OK, ok, false, accent);
        mbtn(c, "Отмена", x + bw + 8, my + mh - 40, bw, K_CANCEL, true, false, accent);
    }

    private void modalDelete(DrawContext c, int x, int my, int w, int mh) {
        AltAccount a = mgr.find(deleteId);
        txt(c, "Удалить аккаунт?", x, my + 24, TXT, true, S_TITLE);
        txt(c, Fonts.trim(a == null ? "-" : a.name, w, true, S_BODY), x, my + 52, TXT, true, S_BODY);
        String note = a != null && a.type == AltAccount.Type.MICROSOFT ? "Сохранённый вход Microsoft будет стёрт с диска." : "Профиль будет удалён из списка.";
        txt(c, note, x, my + 74, TXT3, false, S_SMALL);
        int bw = (w - 8) / 2;
        int acc = accent();
        mbtn(c, "Удалить", x, my + mh - 40, bw, K_OK, a != null, true, acc);
        mbtn(c, "Отмена", x + bw + 8, my + mh - 40, bw, K_CANCEL, true, false, acc);
    }

    private int msHeight() {
        if (msNeedId) return 250;
        if (flow == null) return 110;
        return switch (flow.state) { case WAITING -> 220; case ERROR -> 160; default -> 120; };
    }

    private void modalMs(DrawContext c, int x, int my, int w, int mh, int accent) {
        txt(c, "Microsoft", x, my + 24, TXT, true, S_TITLE);
        int by = my + mh - 40;
        int bw = (w - 8) / 2;
        if (msNeedId) {
            txt(c, "Нужен Client ID приложения Azure (public client).", x, my + 46, TXT2, false, S_SMALL);
            String[] help = { "1. portal.azure.com - App registrations - New registration",
                    "2. Accounts: Personal Microsoft accounts",
                    "3. Authentication - Allow public client flows = Yes",
                    "4. Mojang должен одобрить приложение: aka.ms/AppRegInfo" };
            for (int i = 0; i < help.length; i++) txt(c, Fonts.trim(help[i], w, false, S_SMALL), x, my + 66 + i * 15, TXT3, false, S_SMALL);
            field(c, x, my + 134, w, "Client ID (xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx)", accent);
            if (!modalError.isEmpty()) txt(c, Fonts.trim(modalError, w, false, S_SMALL), x, my + 176, RED, false, S_SMALL);
            mbtn(c, "Продолжить", x, by, bw, K_OK, true, false, accent);
            mbtn(c, "Отмена", x + bw + 8, by, bw, K_CANCEL, true, false, accent);
            return;
        }
        if (flow == null) { txt(c, "Подготовка...", x, my + 56, TXT2, false, S_BODY); return; }
        switch (flow.state) {
            case REQUESTING -> {
                txt(c, "Связь с Microsoft...", x, my + 54, TXT2, false, S_BODY);
                mbtn(c, "Отмена", x, by, w, K_CANCEL, true, false, accent);
            }
            case WAITING -> {
                txt(c, "Откройте страницу и введите код:", x, my + 46, TXT2, false, S_SMALL);
                txt(c, Fonts.trim(flow.verificationUri, w, true, S_BODY), x, my + 68, accent, true, S_BODY);
                rrv(c, x, my + 86, w, 44, 10, 0xFF1B2444, 0xFF111833);
                bd(c, x, my + 86, w, 44, 10, Draw.alpha(accent, 160));
                txtC(c, flow.userCode, x + w / 2, my + 108, TXT, true, 1.7f);
                long left = Math.max(0, (flow.expiresAtMs - System.currentTimeMillis()) / 1000);
                txt(c, "Ожидание подтверждения... осталось " + left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60, x, my + 146, TXT3, false, S_SMALL);
                txt(c, "Пароль вводится только на сайте Microsoft", x, my + 162, TXT3, false, S_SMALL);
                int b3 = (w - 12) / 3;
                mbtn(c, "Код", x, by, b3, K_COPY, true, false, accent);
                mbtn(c, "Открыть", x + b3 + 6, by, b3, K_OPEN, true, false, accent);
                mbtn(c, "Отмена", x + 2 * (b3 + 6), by, b3, K_CANCEL, true, false, accent);
            }
            case FINISHING -> {
                txt(c, "Вход подтверждён, получаем профиль...", x, my + 54, TXT2, false, S_BODY);
                mbtn(c, "Отмена", x, by, w, K_CANCEL, true, false, accent);
            }
            case DONE -> { txt(c, "Готово", x, my + 54, GOOD, true, S_BODY); }
            case ERROR -> {
                txt(c, "Не удалось войти", x, my + 48, RED, true, S_BODY);
                String e = flow.error.isEmpty() ? "Неизвестная ошибка" : flow.error;
                // перенос по ширине: максимум 3 строки
                int line = 0, start = 0;
                while (start < e.length() && line < 3) {
                    int end = e.length();
                    while (end > start + 1 && Fonts.width(e.substring(start, end), false, S_SMALL) > w) end = Math.max(start + 1, lastSpace(e, start, end));
                    txt(c, e.substring(start, end).trim(), x, my + 70 + line * 15, TXT2, false, S_SMALL);
                    start = end; line++;
                }
                int b3 = (w - 12) / 3;
                mbtn(c, "Повторить", x, by, b3, K_RETRY, true, false, accent);
                mbtn(c, "Client ID", x + b3 + 6, by, b3, K_CLIENTID, true, false, accent);
                mbtn(c, "Закрыть", x + 2 * (b3 + 6), by, b3, K_CANCEL, true, false, accent);
            }
        }
    }

    private static int lastSpace(String s, int start, int end) {
        int i = s.lastIndexOf(' ', end - 1);
        return i > start ? i : end - 1;
    }

    // ------------------------------------------------------------------ действия

    private void openModal(Modal m) {
        modal = m; lastModal = m; modalError = ""; modalField.text = ""; searchFocus = false;
    }

    private void closeModal() {
        if (flow != null) { flow.cancel(); flow = null; }
        modal = Modal.NONE;
    }

    private void startMicrosoft() {
        openModal(Modal.MS);
        if (mgr.msClientId().isEmpty()) { msNeedId = true; return; }
        msNeedId = false;
        flow = mgr.startMicrosoftLogin();
    }

    private void confirm() {
        switch (modal) {
            case ADD -> {
                String t = modalField.text.trim();
                String err = mgr.addOffline(t);
                if (err != null) { modalError = err; return; }
                for (AltAccount a : mgr.accounts()) if (a.type == AltAccount.Type.OFFLINE && a.name.equalsIgnoreCase(t)) { selectedId = a.id; revealId = a.id; }
                closeModal();
            }
            case DELETE -> { mgr.remove(deleteId); if (deleteId != null && deleteId.equals(selectedId)) selectedId = null; closeModal(); }
            case MS -> {
                if (msNeedId) {
                    String err = mgr.setClientId(modalField.text);
                    if (err != null) { modalError = err; return; }
                    msNeedId = false; modalError = "";
                    flow = mgr.startMicrosoftLogin();
                }
            }
            default -> {}
        }
    }

    private void doSwitch() {
        AltAccount a = selected();
        if (a != null && !mgr.switching()) mgr.switchTo(a.id);
    }

    private void doDelete() {
        AltAccount a = selected();
        if (a == null) return;
        deleteId = a.id;
        openModal(Modal.DELETE);
    }

    private void doRandom() {
        AltAccount a = mgr.addRandom();
        if (a != null) { selectedId = a.id; revealId = a.id; }
    }

    private void move(int dir) {
        if (entries.isEmpty()) return;
        int i = -1;
        for (int j = 0; j < entries.size(); j++) if (entries.get(j).a.id.equals(selectedId)) { i = j; break; }
        int n = Math.max(0, Math.min(entries.size() - 1, i + dir));
        if (i < 0) n = dir > 0 ? 0 : entries.size() - 1;
        selectedId = entries.get(n).a.id;
        revealId = selectedId;
    }

    private void clipboardSet(String s) { GLFW.glfwSetClipboardString(MinecraftClient.getInstance().getWindow().getHandle(), s); }
    private String clipboardGet() { return GLFW.glfwGetClipboardString(MinecraftClient.getInstance().getWindow().getHandle()); }

    /** Открывает только страницы Microsoft (адрес приходит с сервера - произвольные ссылки не запускаем). */
    private static void openBrowser(String url) {
        try {
            URI u = URI.create(url);
            String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            boolean okHost = h.equals("microsoft.com") || h.endsWith(".microsoft.com") || h.endsWith(".live.com")
                    || h.equals("login.microsoftonline.com") || h.equals("aka.ms");
            if (!"https".equalsIgnoreCase(u.getScheme()) || !okHost) return;
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            ProcessBuilder pb = os.contains("win") ? new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", u.toString())
                    : os.contains("mac") ? new ProcessBuilder("open", u.toString()) : new ProcessBuilder("xdg-open", u.toString());
            pb.start();
        } catch (Exception ignored) {}
    }

    private void handle(int kind, Object ref, int button) {
        switch (kind) {
            case K_ROW -> {
                String id = (String) ref;
                long now = System.currentTimeMillis();
                selectedId = id;
                if (button == 0 && id.equals(lastClickId) && now - lastClickMs < 350) { doSwitch(); lastClickId = null; }
                else { lastClickId = id; lastClickMs = now; }
            }
            case K_SWITCH -> doSwitch();
            case K_ADD -> openModal(Modal.ADD);
            case K_RANDOM -> doRandom();
            case K_MS -> startMicrosoft();
            case K_DELETE -> doDelete();
            case K_REFRESH -> mgr.reload(true);
            case K_BACK -> close();
            case K_SEARCH -> searchFocus = true;
            case K_OK -> confirm();
            case K_CANCEL -> closeModal();
            case K_COPY -> { if (flow != null) clipboardSet(flow.userCode); }
            case K_OPEN -> { if (flow != null) openBrowser(flow.verificationUri); }
            case K_RETRY -> { if (flow != null) flow.cancel(); flow = mgr.msClientId().isEmpty() ? null : mgr.startMicrosoftLogin(); if (flow == null) msNeedId = true; }
            case K_CLIENTID -> { if (flow != null) flow.cancel(); flow = null; msNeedId = true; modalField.text = mgr.msClientId(); modalError = ""; }
            default -> {}
        }
    }

    // ------------------------------------------------------------------ ввод

    @Override
    public boolean mouseClicked(double rawMx, double rawMy, int button) {
        double[] l = toLogical(rawMx, rawMy);
        List<Hit> layer = modal != Modal.NONE ? modalHits : hits;
        boolean onSearch = false;
        for (Hit h : layer) {
            if (!h.in(l[0], l[1])) continue;
            if (h.kind == K_SEARCH) onSearch = true;
            if (h.kind != K_SEARCH) searchFocus = false;
            if (h.kind != K_FIELD) handle(h.kind, h.ref, button);
            return true;
        }
        if (!onSearch && modal == Modal.NONE) searchFocus = false;
        return modal != Modal.NONE || super.mouseClicked(rawMx, rawMy, button);
    }

    @Override
    public boolean mouseScrolled(double rawMx, double rawMy, double horizontal, double vertical) {
        if (modal == Modal.NONE) {
            double[] l = toLogical(rawMx, rawMy);
            if (l[0] >= listX && l[0] < listX + listW + 8 && l[1] >= listY && l[1] < listY + listH) {
                scrollTarget -= (float) vertical * 48f;
                return true;
            }
        }
        return super.mouseScrolled(rawMx, rawMy, horizontal, vertical);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (modal != Modal.NONE) {
            if (modal == Modal.ADD || (modal == Modal.MS && msNeedId)) { modalField.type(chr); modalError = ""; }
            return true;
        }
        if (chr >= 32 && chr != 127) { search.type(chr); searchFocus = true; return true; }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        boolean ctrl = (mods & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SUPER)) != 0;
        if (modal != Modal.NONE) {
            boolean typing = modal == Modal.ADD || (modal == Modal.MS && msNeedId);
            if (key == GLFW.GLFW_KEY_ESCAPE) { closeModal(); return true; }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                if (modal == Modal.ADD && (modalField.text.trim().isEmpty() || addError() != null)) return true;
                confirm();
                return true;
            }
            if (typing && key == GLFW.GLFW_KEY_BACKSPACE) { modalField.back(); modalError = ""; return true; }
            if (typing && ctrl && key == GLFW.GLFW_KEY_V) { modalField.paste(clipboardGet()); modalError = ""; return true; }
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (!search.text.isEmpty()) { search.text = ""; return true; }
            close();
            return true;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE) { search.back(); return true; }
        if (ctrl && key == GLFW.GLFW_KEY_V) { search.paste(clipboardGet()); searchFocus = true; return true; }
        if (key == GLFW.GLFW_KEY_UP) { move(-1); return true; }
        if (key == GLFW.GLFW_KEY_DOWN) { move(1); return true; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { doSwitch(); return true; }
        if (key == GLFW.GLFW_KEY_DELETE) { doDelete(); return true; }
        return super.keyPressed(key, scan, mods);
    }
}
