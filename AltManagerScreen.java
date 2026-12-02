package com.reallin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Полноценный Alt Manager, визуально согласованный с ClickGUI клиента
 * (цвета, скругления, Fonts, анимации, акценты).
 *
 * Offline-профили: добавление, генерация 16-символьных ников, удаление, переключение без рестарта.
 * Microsoft: полный OAuth device-code / browser flow в клиенте без внешних зависимостей
 * намеренно не реализован (сложность + безопасность токенов). Можно добавить текущую MSA-сессию
 * как профиль; смена offline-ника никогда не выдаётся за Microsoft-авторизацию.
 */
public class AltManagerScreen extends Screen {
    private static final int PANEL_W = 720, PANEL_H = 480;
    private static final int PAD = 16, R = 9;
    private static final float S_BODY = Fonts.MD, S_SMALL = Fonts.SM, S_TITLE = Fonts.LG;
    private static final int TXT = 0xFFF2F5FB, TXT2 = 0xFFB4BED3, TXT3 = 0xFF7A869F;
    private static final int AMBER = 0xFFFFC55C, RED = 0xFFFF5C7A, GREEN = 0xFF5CFF8A;

    private final Screen parent;
    private final Map<Object, Float> anim = new HashMap<>();
    private final List<Hit> hits = new ArrayList<>();
    private double hoverX = -9999, hoverY = -9999;
    private float openT = 0f;
    private int scroll;
    private int selected = -1;
    private boolean adding;
    private TextFieldWidget nameField;
    private String status = "";
    private int statusColor = TXT2;
    private long statusUntil;

    private record Hit(int x, int y, int w, int h, int kind, int index) {
        boolean in(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    public AltManagerScreen(Screen parent) {
        super(Text.literal("Alt Manager"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        openT = 0f;
        nameField = new TextFieldWidget(textRenderer, 0, 0, 200, 20, Text.literal(""));
        nameField.setMaxLength(16);
        nameField.setVisible(false);
        addSelectableChild(nameField);
        AccountManager.get(); // init + ensure current
        refreshSelection();
    }

    private void refreshSelection() {
        List<Account> list = AccountManager.get().list();
        String active = AccountManager.get().activeName();
        selected = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).name.equalsIgnoreCase(active)) {
                selected = i;
                break;
            }
        }
    }

    private boolean animated() {
        InterfaceModule ui = null;
        for (Module m : ReallinClient.modules.list) {
            if (m instanceof InterfaceModule im) { ui = im; break; }
        }
        return ui == null || ui.animations.value;
    }

    private float anim(Object k, float target) {
        if (!animated()) { anim.put(k, target); return target; }
        float v = anim.getOrDefault(k, target);
        v += (target - v) * 0.22f;
        if (Math.abs(v - target) < 0.004f) v = target;
        anim.put(k, v);
        return v;
    }

    private int accent() {
        for (Module m : ReallinClient.modules.list) {
            if (m instanceof InterfaceModule im) return im.accent.value;
        }
        return 0xFF3C8CFF;
    }

    private float opacity() {
        for (Module m : ReallinClient.modules.list) {
            if (m instanceof InterfaceModule im) return (float) (im.opacity.value / 100.0);
        }
        return 0.9f;
    }

    @Override
    public void render(DrawContext c, int mx, int my, float delta) {
        hoverX = mx; hoverY = my;
        hits.clear();
        openT = anim("open", 1f);

        // фон
        this.renderBackground(c, mx, my, delta);
        int acc = accent();
        float op = opacity() * openT;

        int pw = PANEL_W, ph = PANEL_H;
        int px = (width - pw) / 2;
        int py = (height - ph) / 2;
        // лёгкий scale-in
        if (openT < 0.99f) {
            float s = 0.92f + 0.08f * openT;
            // просто рисуем с альфой, без сложного scale (стабильнее FPS)
        }

        // панель
        Draw.shadow(c, px, py, pw, ph, 14, 4, 18);
        Draw.rrectV(c, px, py, pw, ph, 14, Draw.mulAlpha(0xFF141C34, op), Draw.mulAlpha(0xFF0E1426, op));
        Draw.border(c, px, py, pw, ph, 14, Draw.alpha(acc, Math.round(120 * op)));

        // заголовок
        Fonts.draw(c, "Alt Manager", px + PAD, py + 22, TXT, true, S_TITLE, false);
        Fonts.drawRight(c, AccountManager.get().list().size() + " профилей", px + pw - PAD, py + 22, TXT3, false, S_SMALL, false);
        c.fill(px + PAD, py + 36, px + pw - PAD, py + 37, 0x1AFFFFFF);

        // подсказка
        Fonts.draw(c, "Offline-профили • смена ника не является Microsoft-авторизацией", px + PAD, py + 48, TXT3, false, S_SMALL, false);

        // список
        int listX = px + PAD;
        int listY = py + 68;
        int listW = pw - PAD * 2 - 180;
        int listH = ph - 68 - 56;

        Draw.rrect(c, listX, listY, listW, listH, R, Draw.mulAlpha(0xFF0A101C, op));
        Draw.border(c, listX, listY, listW, listH, R, 0x14FFFFFF);

        List<Account> accounts = AccountManager.get().list();
        int rowH = 36;
        int contentH = accounts.size() * rowH;
        int maxScroll = Math.max(0, contentH - listH + 8);
        scroll = Math.max(0, Math.min(maxScroll, scroll));

        c.enableScissor(listX, listY, listX + listW, listY + listH);
        int ry = listY + 4 - scroll;
        for (int i = 0; i < accounts.size(); i++) {
            Account a = accounts.get(i);
            boolean sel = i == selected;
            boolean act = a.name.equalsIgnoreCase(AccountManager.get().activeName());
            boolean hov = mx >= listX && mx < listX + listW && my >= ry && my < ry + rowH - 2 && my >= listY && my < listY + listH;
            float ht = anim("rowh#" + i, hov || sel ? 1f : 0f);
            float at = anim("rowa#" + i, act ? 1f : 0f);

            int bg = Draw.lerp(0x00000000, Draw.alpha(acc, 40), ht);
            if (sel) bg = Draw.lerp(bg, Draw.alpha(acc, 70), 0.7f);
            if (bg != 0) Draw.rrect(c, listX + 4, ry, listW - 8, rowH - 4, 7, bg);

            // индикатор активного
            if (at > 0.05f) {
                Draw.rrect(c, listX + 8, ry + 8, 4, rowH - 20, 2, Draw.alpha(GREEN, Math.round(255 * at)));
            }

            String label = a.name;
            int nameCol = act ? TXT : Draw.lerp(TXT2, TXT, ht);
            Fonts.draw(c, label, listX + 20, ry + (rowH - 4) / 2, nameCol, act || sel, S_BODY, false);

            String typeTag = a.isMicrosoft() ? "MSA" : "OFF";
            int tagCol = a.isMicrosoft() ? AMBER : TXT3;
            Fonts.drawRight(c, typeTag, listX + listW - 12, ry + (rowH - 4) / 2, tagCol, false, S_SMALL, false);

            hits.add(new Hit(listX + 4, ry, listW - 8, rowH - 4, 1, i)); // select
            ry += rowH;
        }
        c.disableScissor();

        // правая колонка кнопок
        int bx = listX + listW + 14;
        int by = listY;
        int bw = 166;
        int bh = 36;

        button(c, "Add Account", bx, by, bw, bh, 10, acc, false, op); by += bh + 8;
        button(c, "Random", bx, by, bw, bh, 11, acc, false, op); by += bh + 8;
        button(c, "Switch", bx, by, bw, bh, 12, acc, false, op); by += bh + 8;
        button(c, "Delete", bx, by, bw, bh, 13, RED, true, op); by += bh + 16;
        button(c, "Refresh", bx, by, bw, bh, 14, acc, false, op); by += bh + 8;
        button(c, "Back", bx, by, bw, bh, 15, TXT3, false, op);

        // статус
        if (System.currentTimeMillis() < statusUntil && status != null && !status.isEmpty()) {
            Fonts.draw(c, status, px + PAD, py + ph - 28, statusColor, false, S_SMALL, false);
        } else {
            String cur = AccountManager.get().activeName();
            Fonts.draw(c, "Активный: " + (cur == null || cur.isEmpty() ? "—" : cur), px + PAD, py + ph - 28, TXT2, false, S_SMALL, false);
        }

        // модальное добавление
        if (adding) {
            int mw = 360, mh = 160;
            int mx0 = (width - mw) / 2, my0 = (height - mh) / 2;
            Draw.rrect(c, 0, 0, width, height, 0, 0x99000000);
            Draw.rrectV(c, mx0, my0, mw, mh, 12, 0xFF1A2442, 0xFF0E1426);
            Draw.border(c, mx0, my0, mw, mh, 12, Draw.alpha(acc, 180));
            Fonts.draw(c, "Новый offline-профиль", mx0 + 18, my0 + 24, TXT, true, S_TITLE, false);
            Fonts.draw(c, "1–16 символов: A-Z a-z 0-9 _", mx0 + 18, my0 + 46, TXT3, false, S_SMALL, false);

            nameField.setX(mx0 + 18);
            nameField.setY(my0 + 64);
            nameField.setWidth(mw - 36);
            nameField.setVisible(true);
            nameField.render(c, mx, my, delta);

            int bwy = my0 + mh - 44;
            button(c, "Создать", mx0 + 18, bwy, 140, 32, 20, acc, false, 1f);
            button(c, "Отмена", mx0 + 170, bwy, 140, 32, 21, TXT3, false, 1f);
        } else {
            nameField.setVisible(false);
        }

        super.render(c, mx, my, delta);
    }

    private void button(DrawContext c, String label, int x, int y, int w, int h, int kind, int base, boolean danger, float op) {
        boolean hov = hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h;
        float ht = anim("btn#" + kind, hov ? 1f : 0f);
        int top = Draw.lerp(0xFF141C34, 0xFF1A2442, ht);
        int bot = Draw.lerp(0xFF0E1426, 0xFF131B33, ht);
        Draw.rrectV(c, x, y, w, h, R, Draw.mulAlpha(top, op), Draw.mulAlpha(bot, op));
        Draw.border(c, x, y, w, h, R, hov ? Draw.alpha(base, 200) : 0x1CFFFFFF);
        if (hov) Draw.rrect(c, x, y, w, h, R, Draw.alpha(base, 28));
        Fonts.draw(c, label, x + w / 2 - Fonts.width(label, true, S_BODY) / 2, y + h / 2, TXT, true, S_BODY, false);
        hits.add(new Hit(x, y, w, h, kind, -1));
    }

    private void setStatus(String msg, int col) {
        status = msg;
        statusColor = col;
        statusUntil = System.currentTimeMillis() + 3500;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);

        if (adding) {
            // клики по кнопкам модалки обрабатываются через hits
            for (Hit h : hits) {
                if (h.in(mx, my)) {
                    if (h.kind == 20) { // Создать
                        String n = nameField.getText().trim();
                        if (!NicknameGenerator.isValid(n)) {
                            setStatus("Недопустимый ник (1–16: A-Za-z0-9_)", RED);
                            return true;
                        }
                        if (AccountManager.get().exists(n)) {
                            setStatus("Такой профиль уже есть", RED);
                            return true;
                        }
                        if (AccountManager.get().addOffline(n)) {
                            setStatus("Добавлен: " + n, GREEN);
                            adding = false;
                            nameField.setText("");
                            refreshSelection();
                        } else {
                            setStatus("Не удалось добавить", RED);
                        }
                        return true;
                    }
                    if (h.kind == 21) {
                        adding = false;
                        nameField.setText("");
                        return true;
                    }
                }
            }
            return true; // блочим клики под модалкой
        }

        for (Hit h : hits) {
            if (!h.in(mx, my)) continue;
            switch (h.kind) {
                case 1 -> { // select row
                    selected = h.index;
                    return true;
                }
                case 10 -> { // Add
                    adding = true;
                    nameField.setText("");
                    nameField.setFocused(true);
                    setFocused(nameField);
                    return true;
                }
                case 11 -> { // Random
                    Account a = AccountManager.get().addRandom();
                    if (a != null) {
                        setStatus("Сгенерирован: " + a.name, GREEN);
                        refreshSelection();
                        // выбираем новый
                        List<Account> list = AccountManager.get().list();
                        for (int i = 0; i < list.size(); i++) {
                            if (list.get(i).name.equals(a.name)) { selected = i; break; }
                        }
                    } else {
                        setStatus("Не удалось сгенерировать уникальный ник", RED);
                    }
                    return true;
                }
                case 12 -> { // Switch
                    List<Account> list = AccountManager.get().list();
                    if (selected < 0 || selected >= list.size()) {
                        setStatus("Сначала выберите профиль", AMBER);
                        return true;
                    }
                    Account target = list.get(selected);
                    if (AccountManager.get().switchTo(target.name)) {
                        setStatus("Переключено на " + target.name + (target.isOffline() ? " (offline)" : ""), GREEN);
                        refreshSelection();
                    } else {
                        setStatus("Ошибка переключения", RED);
                    }
                    return true;
                }
                case 13 -> { // Delete
                    List<Account> list = AccountManager.get().list();
                    if (selected < 0 || selected >= list.size()) {
                        setStatus("Сначала выберите профиль", AMBER);
                        return true;
                    }
                    String name = list.get(selected).name;
                    if (AccountManager.get().remove(name)) {
                        setStatus("Удалён: " + name, TXT2);
                        selected = -1;
                        refreshSelection();
                    } else {
                        setStatus("Не удалось удалить", RED);
                    }
                    return true;
                }
                case 14 -> { // Refresh
                    AccountManager.get().load();
                    AccountManager.get(); // ensure
                    refreshSelection();
                    setStatus("Список обновлён", TXT2);
                    return true;
                }
                case 15 -> { // Back
                    close();
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        scroll -= (int) (v * 24);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (adding) {
                adding = false;
                nameField.setText("");
                return true;
            }
            close();
            return true;
        }
        if (adding && keyCode == GLFW.GLFW_KEY_ENTER) {
            // имитируем «Создать»
            String n = nameField.getText().trim();
            if (NicknameGenerator.isValid(n) && !AccountManager.get().exists(n) && AccountManager.get().addOffline(n)) {
                setStatus("Добавлен: " + n, GREEN);
                adding = false;
                nameField.setText("");
                refreshSelection();
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(parent);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
