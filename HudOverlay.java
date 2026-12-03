package com.reallin;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UseCooldownComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** HUD-карточки и редактор позиций (открывается вместе с чатом). Позиции сохраняются независимо. */
final class HudOverlay {
    private static final MinecraftClient MC = MinecraftClient.getInstance();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("reallin-hud.properties");

    private static final int CARDS = 5; // 0 watermark, 1 target, 2 effects, 3 binds, 4 cooldowns
    private static final String[] IDS = { "watermark", "target", "effects", "binds", "cooldowns" };
    private static final String[] TITLES = { "WATERMARK", "TARGET HUD", "EFFECTS", "BINDS", "COOLDOWNS" };
    private static final int[] X = { 10, -1, 10, 10, 10 };
    private static final int[] Y = { 10, -1, 46, 120, 200 };
    private static final int[] W = { 190, 240, 190, 190, 190 }; // реально используется только W[1] (ширина Target HUD)
    private static final int[] H = { 24, 64, 42, 42, 42 };       // оставлено для совместимости со старым конфигом
    /** Размер карточки в текущем кадре (до масштаба HUD) - нужен редактору. */
    private static final int[] curW = new int[CARDS], curH = new int[CARDS];

    private static final int BG_TOP = 0xFF151C30, BG_BOT = 0xFF0A0F1B;
    private static final int TXT = 0xFFF2F5FB, TXT2 = 0xFFAAB5CC, TXT3 = 0xFF6F7B95;
    private static final int GOOD = 0xFF4BE08A, WARN = 0xFFFFC55C, BAD = 0xFFFF5470;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    private static int drag = -1, dragDx, dragDy;
    private static boolean wasDown, resizing, loaded;
    private static int startMouseX, startWidth, mouseX, mouseY;
    private static int fps, frames;
    private static long fpsStamp;
    // кеши строк: раньше форматирование шло каждый кадр, хотя значения меняются раз в секунду / по событию
    private static String fpsText = "0 FPS", timeText = "", pingText = "";
    private static long timeSec = -1;
    private static int pingMs = Integer.MIN_VALUE;
    private static double lastDist = Double.NaN;
    private static String distText = "";
    private static float lastHp = Float.NaN, lastMaxHp = Float.NaN;
    private static String hpText = "";
    private static final double[] CUR_X = new double[1], CUR_Y = new double[1]; // вместо new double[1] каждый кадр в редакторе

    private HudOverlay() {}

    private record Seg(String text, int color, boolean bold) {}
    private record Row(String left, String right, int dot, int rightColor, ItemStack icon, float progress, boolean chip) {}

    // ------------------------------------------------------------------ главный цикл

    static void render(DrawContext c, net.minecraft.client.render.RenderTickCounter tickCounter) {
        if (MC.player == null || MC.world == null || MC.options.hudHidden) return;
        load();
        updateFps();
        boolean editing = MC.currentScreen instanceof ChatScreen;
        int sw = MC.getWindow().getScaledWidth(), sh = MC.getWindow().getScaledHeight();
        if (X[1] < 0) { X[1] = sw / 2 + 24; Y[1] = sh / 2 + 24; }
        int accent = hudAccent();
        ModuleManager mm = ReallinClient.modules;

        if (mm.watermark.isEnabled()) drawWatermark(c, accent, editing);
        if (mm.targetHud.isEnabled()) {
            LivingEntity target = currentTarget();
            if (target != null) drawTarget(c, target, accent);
            else if (editing) drawTarget(c, MC.player, accent); // предпросмотр на себе, чтобы было что двигать
        }
        if (mm.effectsHud.isEnabled()) drawEffects(c, accent, editing);
        if (mm.bindsHud.isEnabled()) drawBinds(c, accent, editing);
        if (mm.cooldownsHud.isEnabled()) drawCooldowns(c, accent, editing, tickCounter.getTickDelta(false));

        if (editing) {
            drawEditor(c, accent, sw, sh);
            updateDrag(sw, sh);
        } else {
            if (drag >= 0) save();
            drag = -1;
            resizing = false;
            wasDown = false;
        }
    }

    private static boolean enabled(int i) {
        ModuleManager m = ReallinClient.modules;
        return switch (i) {
            case 0 -> m.watermark.isEnabled();
            case 1 -> m.targetHud.isEnabled();
            case 2 -> m.effectsHud.isEnabled();
            case 3 -> m.bindsHud.isEnabled();
            default -> m.cooldownsHud.isEnabled();
        };
    }

    private static LivingEntity currentTarget() {
        LivingEntity aim = ReallinClient.modules.aimAssist.getTarget();
        if (aim != null) return aim;
        return ReallinClient.modules.triggerBot.getHudTarget();
    }

    private static void updateFps() {
        long now = System.currentTimeMillis();
        frames++;
        if (now - fpsStamp >= 1000) { fps = frames; frames = 0; fpsStamp = now; fpsText = fps + " FPS"; }
    }

    private static String clock() {
        long sec = System.currentTimeMillis() / 1000;
        if (sec != timeSec) { timeSec = sec; timeText = LocalTime.now().format(TIME_FMT); }
        return timeText;
    }

    private static float hudScale() { return (float) ReallinClient.modules.hudStyle.scale.value; }

    private static void begin(DrawContext c, int i) {
        float s = hudScale();
        c.getMatrices().push();
        c.getMatrices().translate((float) X[i], (float) Y[i], 0f);
        c.getMatrices().scale(s, s, 1f);
    }

    private static void end(DrawContext c, int i, int w, int h) {
        curW[i] = w;
        curH[i] = h;
        c.getMatrices().pop();
    }

    // ------------------------------------------------------------------ watermark

    private static void drawWatermark(DrawContext c, int accent, boolean editing) {
        Watermark w = ReallinClient.modules.watermark;
        List<Seg> segs = new ArrayList<>();
        if (w.showName()) segs.add(new Seg(ReallinClient.NAME, w.textColor() | 0xFF000000, true));
        if (w.showNick() && MC.player != null) segs.add(new Seg(MC.player.getName().getString(), TXT, false));
        if (w.showTime()) segs.add(new Seg(clock(), TXT2, false));
        if (w.showPing() && MC.player != null) {
            PlayerListEntry e = MC.getNetworkHandler() == null ? null : MC.getNetworkHandler().getPlayerListEntry(MC.player.getUuid());
            if (e == null) segs.add(new Seg("-- ms", TXT3, false));
            else {
                int ms = e.getLatency();
                if (ms != pingMs) { pingMs = ms; pingText = ms + " ms"; }
                segs.add(new Seg(pingText, ms <= 80 ? GOOD : ms <= 150 ? WARN : BAD, false));
            }
        }
        if (w.showFps()) segs.add(new Seg(fpsText, fps >= 60 ? TXT : fps >= 30 ? WARN : BAD, false));
        if (segs.isEmpty()) {
            if (!editing) return;
            segs.add(new Seg("Watermark", TXT3, false));
        }

        int padL = 18, padR = 12, gap = 9;
        int width = padL + padR;
        for (int i = 0; i < segs.size(); i++) {
            width += Fonts.width(segs.get(i).text(), segs.get(i).bold(), Fonts.MD);
            if (i < segs.size() - 1) width += gap * 2 + 1;
        }
        int height = 26;

        begin(c, 0);
        panel(c, width, height, accent);
        Draw.rrect(c, 8, 7, 3, height - 14, 1, accent);
        int x = padL;
        for (int i = 0; i < segs.size(); i++) {
            Seg s = segs.get(i);
            Fonts.draw(c, s.text(), x, height / 2, s.color(), s.bold(), Fonts.MD, false);
            x += Fonts.width(s.text(), s.bold(), Fonts.MD);
            if (i < segs.size() - 1) {
                x += gap;
                c.fill(x, 8, x + 1, height - 8, 0x26FFFFFF);
                x += gap + 1;
            }
        }
        end(c, 0, width, height);
    }

    // ------------------------------------------------------------------ target

    private static void drawTarget(DrawContext c, LivingEntity target, int accent) {
        int w = Math.max(200, Math.min(420, W[1]));
        int h = 64;
        begin(c, 1);
        panel(c, w, h, accent);

        // Портрет
        int tile = 44, tx = 10, ty = (h - tile) / 2;
        Draw.rrect(c, tx, ty, tile, tile, 6, 0xFF1B2338);
        boolean skinDrawn = false;
        if (target instanceof PlayerEntity player && MC.getNetworkHandler() != null) {
            PlayerListEntry entry = MC.getNetworkHandler().getPlayerListEntry(player.getUuid());
            if (entry != null) {
                Identifier skin = entry.getSkinTextures().texture();
                int fs = tile - 6;
                // лицо (u=8,v=8) и слой шляпы (u=40,v=8): область 8x8 пикселей скина растягивается до fs x fs
                c.drawTexture(RenderLayer::getGuiTextured, skin, tx + 3, ty + 3, 8f, 8f, fs, fs, 8, 8, 64, 64, 0xFFFFFFFF);
                c.drawTexture(RenderLayer::getGuiTextured, skin, tx + 3, ty + 3, 40f, 8f, fs, fs, 8, 8, 64, 64, 0xFFFFFFFF);
                skinDrawn = true;
            }
        }
        Draw.border(c, tx, ty, tile, tile, 6, Draw.alpha(accent, 140));
        String name = target.getName().getString();
        if (!skinDrawn) {
            String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.ROOT);
            Fonts.drawCentered(c, initial, tx + tile / 2, ty + tile / 2, TXT, true, Fonts.LG, false);
        }

        int cx = tx + tile + 10;
        double distance = MC.player.distanceTo(target);
        if (distance != lastDist) { lastDist = distance; distText = String.format(Locale.ROOT, "%.1f", distance); }
        String dist = distText;
        int dw = Fonts.width(dist, false, Fonts.MD);
        String shown = Fonts.trim(name, Math.max(20, w - cx - dw - 22), true, Fonts.MD);
        Fonts.draw(c, shown, cx, 15, TXT, true, Fonts.MD, false);
        Fonts.drawRight(c, dist, w - 11, 15, TXT2, false, Fonts.MD, false);

        // Реальная броня цели
        EquipmentSlot[] slots = { EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET };
        int ix = cx;
        for (EquipmentSlot slot : slots) {
            ItemStack stack = target.getEquippedStack(slot);
            Draw.rrect(c, ix - 1, 26, 18, 18, 4, 0x22FFFFFF);
            if (!stack.isEmpty()) {
                c.drawItem(stack, ix, 27);
                if (stack.isDamageable()) {
                    int maxDamage = Math.max(1, stack.getMaxDamage());
                    int remaining = Math.max(0, maxDamage - stack.getDamage());
                    int bar = Math.round(16f * remaining / maxDamage);
                    c.fill(ix, 45, ix + 16, 47, 0xFF2A3345);
                    if (bar > 0) c.fill(ix, 45, ix + bar, 47, remaining * 3 < maxDamage ? BAD : remaining * 3 < maxDamage * 2 ? WARN : GOOD);
                }
            }
            ix += 21;
        }

        float max = Math.max(1f, target.getMaxHealth());
        float hp = Math.max(0f, Math.min(max, target.getHealth()));
        if (hp != lastHp || max != lastMaxHp) { lastHp = hp; lastMaxHp = max; hpText = String.format(Locale.ROOT, "%.0f/%.0f", hp, max); }
        int hpw = Fonts.width(hpText, false, Fonts.SM);
        int barX = cx, barY = 51, barW = Math.max(30, w - cx - hpw - 22);
        Draw.rrect(c, barX, barY, barW, 6, 3, 0xFF273044);
        int fill = Math.round(barW * hp / max);
        if (fill > 0) Draw.rrect(c, barX, barY, Math.max(4, fill), 6, 3, Draw.lerp(BAD, GOOD, hp / max));
        Fonts.drawRight(c, hpText, w - 11, barY + 3, TXT, false, Fonts.SM, false);
        end(c, 1, w, h);
    }

    // ------------------------------------------------------------------ списки: effects / binds / cooldowns

    private static String roman(int n) {
        String[] r = { "", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X" };
        return n >= 0 && n < r.length ? r[n] : String.valueOf(n);
    }

    private static void drawEffects(DrawContext c, int accent, boolean editing) {
        if (MC.player == null) return;
        List<Row> rows = new ArrayList<>();
        int total = 0;
        for (StatusEffectInstance e : MC.player.getStatusEffects()) {
            if (ReallinClient.modules.fullbright.isOwnEffect(e)) continue; // наш клиентский Night Vision не показываем
            total++;
            if (rows.size() >= 8) continue;
            String name = e.getEffectType().value().getName().getString();
            if (e.getAmplifier() > 0) name += " " + roman(e.getAmplifier() + 1);
            String time;
            int color = TXT2;
            if (e.isInfinite()) time = "inf";
            else {
                int seconds = Math.max(0, e.getDuration() / 20);
                time = seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
                if (seconds < 10) color = BAD;
                else if (seconds < 30) color = WARN;
            }
            int dot = e.getEffectType().value().getColor() | 0xFF000000;
            rows.add(new Row(name, time, dot, color, null, -1f, false));
        }
        if (rows.isEmpty() && !editing) return;
        listCard(c, 2, "EFFECTS", accent, rows, total, "Нет активных эффектов");
    }

    private static void drawBinds(DrawContext c, int accent, boolean editing) {
        List<Row> rows = new ArrayList<>();
        int total = 0;
        for (Module m : ReallinClient.modules.list) {
            if (!m.isEnabled() || m.key <= 0) continue;
            total++;
            if (rows.size() < 8) rows.add(new Row(m.name, CommandManager.keyName(m.key), 0, accent, null, -1f, true));
        }
        if (rows.isEmpty() && !editing) return;
        listCard(c, 3, "BINDS", accent, rows, total, "Нет включённых биндов");
    }

    private static void drawCooldowns(DrawContext c, int accent, boolean editing, float tickDelta) {
        if (MC.player == null) return;
        List<ItemStack> cooling = new ArrayList<>();
        for (ItemStack stack : MC.player.getInventory().main) {
            if (!stack.isEmpty() && stack.get(DataComponentTypes.USE_COOLDOWN) != null && MC.player.getItemCooldownManager().isCoolingDown(stack)) cooling.add(stack);
        }
        for (ItemStack stack : MC.player.getInventory().offHand) {
            if (!stack.isEmpty() && stack.get(DataComponentTypes.USE_COOLDOWN) != null && MC.player.getItemCooldownManager().isCoolingDown(stack)) cooling.add(stack);
        }
        if (cooling.isEmpty() && !editing) return;
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < Math.min(6, cooling.size()); i++) {
            ItemStack stack = cooling.get(i);
            UseCooldownComponent component = stack.get(DataComponentTypes.USE_COOLDOWN);
            float left = Math.max(0f, Math.min(1f, MC.player.getItemCooldownManager().getCooldownProgress(stack, tickDelta)));
            float secondsLeft = component == null ? 0 : component.seconds() * left;
            rows.add(new Row(stack.getName().getString(), String.format(Locale.ROOT, "%.1fs", secondsLeft), 0, TXT2, stack, left, false));
        }
        listCard(c, 4, "COOLDOWNS", accent, rows, cooling.size(), "Нет предметов на кулдауне");
    }

    private static void listCard(DrawContext c, int idx, String title, int accent, List<Row> rows, int total, String empty) {
        boolean hasIcon = false;
        for (Row r : rows) if (r.icon() != null) hasIcon = true;
        int rowH = hasIcon ? 26 : 19;
        int headerH = 24;
        int maxL = 0, maxR = 0;
        for (Row r : rows) {
            int lw = Fonts.width(r.left(), false, Fonts.MD) + (r.dot() != 0 ? 12 : 0) + (r.icon() != null ? 24 : 0);
            int rw = Fonts.width(r.right(), false, Fonts.MD) + (r.chip() ? 12 : 0);
            maxL = Math.max(maxL, lw);
            maxR = Math.max(maxR, rw);
        }
        int w = rows.isEmpty() ? Fonts.width(empty, false, Fonts.SM) + 28 : 12 + maxL + 20 + maxR + 12;
        w = Math.max(160, Math.min(320, w));
        int bodyH = Math.max(1, rows.size()) * rowH;
        int h = headerH + bodyH + 6;

        begin(c, idx);
        panel(c, w, h, accent);
        Fonts.draw(c, title, 12, headerH / 2 + 1, accent, true, Fonts.SM, false);
        if (total > 0) Fonts.drawRight(c, String.valueOf(total), w - 12, headerH / 2 + 1, TXT3, false, Fonts.SM, false);
        c.fill(10, headerH, w - 10, headerH + 1, 0x1CFFFFFF);

        int ry = headerH + 3;
        if (rows.isEmpty()) {
            Fonts.draw(c, empty, 12, ry + rowH / 2, TXT3, false, Fonts.SM, false);
        }
        for (Row r : rows) {
            int cy = ry + rowH / 2 - (r.progress() >= 0 ? 3 : 0);
            int lx = 12;
            if (r.icon() != null) { c.drawItem(r.icon(), 10, ry + 2); lx = 34; }
            if (r.dot() != 0) { Draw.rrect(c, lx, cy - 3, 6, 6, 3, r.dot()); lx += 12; }
            int rw = Fonts.width(r.right(), false, Fonts.MD) + (r.chip() ? 12 : 0);
            String left = Fonts.trim(r.left(), w - lx - rw - 24, false, Fonts.MD);
            Fonts.draw(c, left, lx, cy, TXT, false, Fonts.MD, false);
            if (r.chip()) {
                Draw.rrect(c, w - 12 - rw, cy - 8, rw, 16, 5, Draw.alpha(accent, 40));
                Fonts.drawCentered(c, r.right(), w - 12 - rw / 2, cy, accent, false, Fonts.MD, false);
            } else {
                Fonts.drawRight(c, r.right(), w - 12, cy, r.rightColor(), false, Fonts.MD, false);
            }
            if (r.progress() >= 0) {
                int bx = 12, bw = w - 24, by = ry + rowH - 7;
                Draw.rrect(c, bx, by, bw, 3, 1, 0xFF273044);
                int f = Math.round(bw * r.progress());
                if (f > 0) Draw.rrect(c, bx, by, Math.max(2, f), 3, 1, accent);
            }
            ry += rowH;
        }
        end(c, idx, w, h);
    }

    // ------------------------------------------------------------------ оформление панели

    private static void panel(DrawContext c, int w, int h, int accent) {
        HudStyle st = ReallinClient.modules.hudStyle;
        float op = (float) (st.opacity.value / 100.0);
        if (st.rgb.value) Draw.rrect(c, -3, -3, w + 6, h + 6, 10, Draw.alpha(accent, 46));
        Draw.shadow(c, 0, 0, w, h, 7, 4, 12);
        Draw.rrectV(c, 0, 0, w, h, 7, Draw.mulAlpha(BG_TOP, op), Draw.mulAlpha(BG_BOT, op));
        Draw.border(c, 0, 0, w, h, 7, st.rgb.value ? Draw.alpha(accent, 170) : 0x30FFFFFF);
        int fade = Draw.alpha(accent, 0), solid = Draw.alpha(accent, 255);
        int half = Math.max(1, (w - 20) / 2);
        Draw.rectH(c, 10, 0, half, 1, fade, solid);
        Draw.rectH(c, 10 + half, 0, Math.max(1, w - 20 - half), 1, solid, fade);
    }

    private static int hudAccent() {
        HudStyle style = ReallinClient.modules.hudStyle;
        if (!style.rgb.value) return ReallinClient.modules.interfaceModule.accent.value | 0xFF000000;
        float hue = (float) ((System.currentTimeMillis() * style.rgbSpeed.value / 10000.0) % 1.0);
        return 0xFF000000 | (java.awt.Color.HSBtoRGB(hue, 0.78f, 1.0f) & 0x00FFFFFF);
    }

    // ------------------------------------------------------------------ редактор

    private static void drawEditor(DrawContext c, int accent, int sw, int sh) {
        c.fill(0, 0, sw, 20, 0xD2070B14);
        c.fill(0, 20, sw, 21, Draw.alpha(accent, 150));
        String hint = "HUD EDITOR   -   ЛКМ: перетащить карточку   -   правый край Target HUD: ширина   -   закрой чат, чтобы сохранить";
        Fonts.draw(c, Fonts.trim(hint, sw - 16, false, Fonts.SM), 8, 10, TXT, false, Fonts.SM, false);

        float s = hudScale();
        for (int i = 0; i < CARDS; i++) {
            if (!enabled(i) || curW[i] <= 0) continue;
            int bw = Math.round(curW[i] * s), bh = Math.round(curH[i] * s);
            boolean hot = drag == i || (drag < 0 && mouseX >= X[i] && mouseX <= X[i] + bw && mouseY >= Y[i] && mouseY <= Y[i] + bh);
            Draw.border(c, X[i] - 2, Y[i] - 2, bw + 4, bh + 4, 9, hot ? accent : Draw.alpha(accent, 120));
            int lw = Fonts.width(TITLES[i], true, Fonts.SM) + 12;
            Draw.rrect(c, X[i] - 2, Y[i] - 17, lw, 14, 5, Draw.alpha(accent, hot ? 230 : 150));
            Fonts.draw(c, TITLES[i], X[i] + 4, Y[i] - 10, 0xFF06101E, true, Fonts.SM, false);
            if (i == 1) Draw.rrect(c, X[i] + bw - 4, Y[i] + bh / 2 - 9, 4, 18, 2, hot ? accent : Draw.alpha(accent, 170));
        }
    }

    private static void updateDrag(int sw, int sh) {
        long window = MC.getWindow().getHandle();
        double[] mx = CUR_X, my = CUR_Y;
        GLFW.glfwGetCursorPos(window, mx, my);
        double scale = MC.getWindow().getScaleFactor();
        int x = (int) (mx[0] / scale), y = (int) (my[0] / scale);
        mouseX = x;
        mouseY = y;
        boolean down = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        float s = hudScale();

        if (down && !wasDown && drag < 0) {
            for (int i = CARDS - 1; i >= 0; i--) {
                if (!enabled(i) || curW[i] <= 0) continue;
                int bw = Math.round(curW[i] * s), bh = Math.round(curH[i] * s);
                if (x < X[i] || x > X[i] + bw || y < Y[i] || y > Y[i] + bh) continue;
                drag = i;
                dragDx = x - X[i];
                dragDy = y - Y[i];
                resizing = i == 1 && x >= X[i] + bw - 10;
                startMouseX = x;
                startWidth = W[1];
                break;
            }
        }
        if (down && drag >= 0) {
            int bw = Math.round(curW[drag] * s), bh = Math.round(curH[drag] * s);
            if (resizing) W[1] = Math.max(200, Math.min(420, startWidth + Math.round((x - startMouseX) / s)));
            else {
                X[drag] = Math.max(0, Math.min(Math.max(0, sw - bw), x - dragDx));
                Y[drag] = Math.max(24, Math.min(Math.max(24, sh - bh), y - dragDy));
            }
        }
        if (!down && wasDown && drag >= 0) { drag = -1; resizing = false; save(); }
        wasDown = down;
    }

    // ------------------------------------------------------------------ конфиг

    private static void load() {
        if (loaded) return;
        loaded = true;
        if (!Files.exists(FILE)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(FILE)) {
            p.load(in);
            for (int i = 0; i < CARDS; i++) {
                X[i] = Integer.parseInt(p.getProperty(IDS[i] + ".x", String.valueOf(X[i])));
                Y[i] = Integer.parseInt(p.getProperty(IDS[i] + ".y", String.valueOf(Y[i])));
                W[i] = Integer.parseInt(p.getProperty(IDS[i] + ".w", String.valueOf(W[i])));
                H[i] = Integer.parseInt(p.getProperty(IDS[i] + ".h", String.valueOf(H[i])));
            }
        } catch (Exception ignored) {}
        if (X[1] <= 0 && Y[1] <= 0) X[1] = -1; // старый дефолт 0,0 перекрывал watermark - пересчитаем под экран
        W[1] = Math.max(200, Math.min(420, W[1]));
    }

    private static void save() {
        Properties p = new Properties();
        for (int i = 0; i < CARDS; i++) {
            p.setProperty(IDS[i] + ".x", String.valueOf(X[i]));
            p.setProperty(IDS[i] + ".y", String.valueOf(Y[i]));
            p.setProperty(IDS[i] + ".w", String.valueOf(W[i]));
            p.setProperty(IDS[i] + ".h", String.valueOf(H[i]));
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try { p.store(bo, "Reallin HUD layout"); } catch (Exception e) { return; }
        AsyncIO.write(FILE, bo.toByteArray()); // запись в фоне: игровой поток не ждёт диск
    }
}
