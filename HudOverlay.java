package com.reallin;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.item.ItemStack;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UseCooldownComponent;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.client.gui.screen.ChatScreen;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Properties;

/** HUD cards and the in-chat drag editor. All positions are saved independently. */
final class HudOverlay {
    private static final MinecraftClient MC = MinecraftClient.getInstance();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("reallin-hud.properties");
    private static final int[] X = { 10, 0, 10, 10, 10 };
    private static final int[] Y = { 10, 0, 76, 130, 184 };
    private static final int[] W = { 190, 236, 190, 190, 190 };
    private static final int[] H = { 24, 58, 42, 42, 42 };
    private static final String[] IDS = { "watermark", "target", "effects", "binds", "cooldowns" };
    private static int drag = -1, dragDx, dragDy;
    private static boolean wasDown;
    private static boolean resizing;
    private static int startMouseX, startMouseY, startWidth, startHeight;
    private static boolean loaded;
    private static int fps;
    private static long fpsStamp;
    private static int frames;

    private HudOverlay() {}

    static void render(DrawContext c, net.minecraft.client.render.RenderTickCounter tickCounter) {
        if (MC.player == null || MC.world == null || MC.options.hudHidden) return;
        load();
        updateFps();
        boolean editing = MC.currentScreen instanceof ChatScreen;
        int sw = MC.getWindow().getScaledWidth(), sh = MC.getWindow().getScaledHeight();
        int accent = hudAccent();

        if (ReallinClient.modules.watermark.isEnabled()) drawWatermark(c, accent);
        LivingEntity target = currentTarget();
        if (ReallinClient.modules.targetHud.isEnabled() && target != null) drawTarget(c, target, accent);
        if (ReallinClient.modules.effectsHud.isEnabled()) drawEffects(c, accent);
        if (ReallinClient.modules.bindsHud.isEnabled()) drawBinds(c, accent);
        if (ReallinClient.modules.cooldownsHud.isEnabled()) drawCooldowns(c, accent, tickCounter.getTickDelta(false));
        if (editing) {
            drawEditor(c, accent, sw, sh);
            updateDrag(sw, sh);
        } else {
            drag = -1;
            wasDown = false;
        }
    }

    private static LivingEntity currentTarget() {
        LivingEntity aim = ReallinClient.modules.aimAssist.getTarget();
        if (aim != null) return aim;
        return ReallinClient.modules.triggerBot.getHudTarget();
    }

    private static void updateFps() {
        long now = System.currentTimeMillis();
        frames++;
        if (now - fpsStamp >= 1000) { fps = frames; frames = 0; fpsStamp = now; }
    }

    private static void drawWatermark(DrawContext c, int accent) {
        Watermark w = ReallinClient.modules.watermark;
        StringBuilder b = new StringBuilder();
        if (w.showName()) b.append("Reallin Client");
        if (w.showNick() && MC.player != null) append(b, MC.player.getName().getString());
        if (w.showTime()) append(b, LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        if (w.showPing()) {
            PlayerListEntry e = MC.getNetworkHandler() == null ? null : MC.getNetworkHandler().getPlayerListEntry(MC.player.getUuid());
            append(b, e == null ? "Ping: --" : "Ping: " + e.getLatency());
        }
        if (w.showFps()) append(b, fps + " FPS");
        if (b.length() == 0) return;
        int width = Math.max(100, W[0]);
        String watermarkText = MC.textRenderer.trimToWidth(b.toString(), width - 23);
        panel(c, X[0], Y[0], width, H[0], accent, 0xE90D111A);
        c.fill(X[0] + 8, Y[0] + 7, X[0] + 10, Y[0] + H[0] - 7, accent);
        c.drawText(MC.textRenderer, watermarkText, X[0] + 15, Y[0] + 8, 0xFFF0F2F7, false);
    }

    private static void append(StringBuilder b, String value) {
        if (b.length() > 0) b.append("  ·  ");
        b.append(value);
    }

    private static void drawTarget(DrawContext c, LivingEntity target, int accent) {
        int x = X[1], y = Y[1], w = W[1], h = H[1];
        panel(c, x, y, w, h, accent, 0xF00D111A);
        // Portrait tile. Player skin is used when the target is in the tab list.
        c.fill(x + 8, y + 8, x + 48, y + 48, 0xFF202735);
        boolean skinDrawn = false;
        if (target instanceof PlayerEntity player && MC.getNetworkHandler() != null) {
            PlayerListEntry entry = MC.getNetworkHandler().getPlayerListEntry(player.getUuid());
            if (entry != null) {
                Identifier skin = entry.getSkinTextures().texture();
                c.drawTexture(RenderLayer::getGuiTextured, skin, x + 8, y + 8, 8, 8, 8, 8, 64, 64, 64, 64, 0xFFFFFFFF);
                c.drawTexture(RenderLayer::getGuiTextured, skin, x + 8, y + 8, 40, 8, 8, 8, 64, 64, 64, 64, 0xFFFFFFFF);
                skinDrawn = true;
            }
        }
        if (!skinDrawn) {
            String initial = target.getName().getString();
            initial = initial.isEmpty() ? "?" : initial.substring(0, 1).toUpperCase();
            int iw = MC.textRenderer.getWidth(initial);
            c.drawText(MC.textRenderer, initial, x + 28 - iw / 2, y + 24, 0xFFE6EAF2, true);
        }

        String name = target.getName().getString();
        double distance = MC.player.distanceTo(target);
        String dist = String.format(java.util.Locale.ROOT, "%.1f", distance);
        int dw = MC.textRenderer.getWidth(dist);
        String shownName = MC.textRenderer.trimToWidth(name, Math.max(12, w - 74 - dw));
        c.drawText(MC.textRenderer, shownName, x + 56, y + 7, 0xFFF4F6FA, true);
        c.drawText(MC.textRenderer, dist, x + w - 9 - dw, y + 7, 0xFFADB6C8, false);

        // Actual armor worn by the target, not the local player's equipment.
        EquipmentSlot[] slots = { EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET };
        int ix = x + 56;
        for (EquipmentSlot slot : slots) {
            ItemStack stack = target.getEquippedStack(slot);
            if (!stack.isEmpty()) {
                c.drawItem(stack, ix, y + 20);
                if (stack.isDamageable()) {
                    int maxDamage = Math.max(1, stack.getMaxDamage());
                    int remaining = Math.max(0, maxDamage - stack.getDamage());
                    int bar = Math.round(13f * remaining / maxDamage);
                    c.fill(ix + 2, y + 38, ix + 15, y + 40, 0xFF303744);
                    if (bar > 0) c.fill(ix + 2, y + 38, ix + 2 + bar, y + 40, remaining * 3 < maxDamage ? 0xFFE05D6F : accent);
                }
            } else c.fill(ix + 4, y + 27, ix + 12, y + 35, 0x553D4657);
            ix += 19;
        }

        float max = Math.max(1f, target.getMaxHealth());
        float hp = Math.max(0f, Math.min(max, target.getHealth()));
        int barX = x + 56, barY = y + 44, barW = w - 91;
        c.fill(barX, barY, barX + barW, barY + 6, 0xFF303744);
        int fill = Math.round(barW * hp / max);
        if (fill > 0) c.fill(barX, barY, barX + fill, barY + 6, accent);
        String hpText = String.format(java.util.Locale.ROOT, "%.0f/%.0f", hp, max);
        int hpw = MC.textRenderer.getWidth(hpText);
        c.drawText(MC.textRenderer, hpText, x + w - 8 - hpw, y + 42, 0xFFF2F4F8, true);
    }

    private static void drawEffects(DrawContext c, int accent) {
        if (MC.player == null || MC.player.getStatusEffects().isEmpty()) return;
        int x = X[2], y = Y[2], line = 11;
        int count = Math.min(5, MC.player.getStatusEffects().size());
        panel(c, x, y, W[2], 10 + count * line, accent, 0xE90D111A);
        c.drawText(MC.textRenderer, "EFFECTS", x + 8, y + 5, accent, true);
        int row = y + 17;
        for (StatusEffectInstance effect : MC.player.getStatusEffects()) {
            if (row > y + 17 + (count - 1) * line) break;
            String name = effect.getEffectType().value().getName().getString();
            if (effect.getAmplifier() > 0) name += " " + (effect.getAmplifier() + 1);
            int seconds = Math.max(0, effect.getDuration() / 20);
            String value = seconds / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", seconds % 60);
            c.drawText(MC.textRenderer, name, x + 8, row, 0xFFE6EAF2, false);
            int vw = MC.textRenderer.getWidth(value);
            c.drawText(MC.textRenderer, value, x + W[2] - 8 - vw, row, 0xFFADB6C8, false);
            row += line;
        }
    }

    private static void drawBinds(DrawContext c, int accent) {
        java.util.List<Module> active = ReallinClient.modules.list.stream().filter(m -> m.isEnabled() && m.key > 0).toList();
        if (active.isEmpty()) return;
        int count = Math.min(5, active.size());
        int x = X[3], y = Y[3], line = 11;
        panel(c, x, y, W[3], 10 + count * line, accent, 0xE90D111A);
        c.drawText(MC.textRenderer, "BINDS", x + 8, y + 5, accent, true);
        int row = y + 17;
        for (int i = 0; i < count; i++) {
            Module module = active.get(i);
            c.drawText(MC.textRenderer, module.name, x + 8, row, 0xFFE6EAF2, false);
            String key = CommandManager.keyName(module.key);
            int kw = MC.textRenderer.getWidth(key);
            c.drawText(MC.textRenderer, key, x + W[3] - 8 - kw, row, 0xFFADB6C8, false);
            row += line;
        }
    }

    private static void drawCooldowns(DrawContext c, int accent, float tickDelta) {
        if (MC.player == null) return;
        java.util.List<ItemStack> cooling = new java.util.ArrayList<>();
        for (ItemStack stack : MC.player.getInventory().main) {
            if (!stack.isEmpty() && stack.get(DataComponentTypes.USE_COOLDOWN) != null && MC.player.getItemCooldownManager().isCoolingDown(stack)) cooling.add(stack);
        }
        for (ItemStack stack : MC.player.getInventory().offHand) {
            if (!stack.isEmpty() && stack.get(DataComponentTypes.USE_COOLDOWN) != null && MC.player.getItemCooldownManager().isCoolingDown(stack)) cooling.add(stack);
        }
        if (cooling.isEmpty()) return;
        int count = Math.min(5, cooling.size());
        int x = X[4], y = Y[4], line = 18;
        panel(c, x, y, W[4], 10 + count * line, accent, 0xE90D111A);
        c.drawText(MC.textRenderer, "COOLDOWNS", x + 8, y + 5, accent, true);
        int row = y + 14;
        for (int i = 0; i < count; i++) {
            ItemStack stack = cooling.get(i);
            UseCooldownComponent component = stack.get(DataComponentTypes.USE_COOLDOWN);
            float progress = MC.player.getItemCooldownManager().getCooldownProgress(stack, tickDelta);
            float secondsLeft = component == null ? 0 : component.seconds() * Math.max(0f, 1f - progress);
            c.drawItem(stack, x + 7, row - 3);
            String label = stack.getName().getString();
            if (MC.textRenderer.getWidth(label) > W[4] - 65) label = MC.textRenderer.trimToWidth(label, W[4] - 65) + "…";
            c.drawText(MC.textRenderer, label, x + 27, row, 0xFFE6EAF2, false);
            String time = String.format(java.util.Locale.ROOT, "%.1fs", secondsLeft);
            int tw = MC.textRenderer.getWidth(time);
            c.drawText(MC.textRenderer, time, x + W[4] - 8 - tw, row, 0xFFADB6C8, false);
            row += line;
        }
    }

    private static void drawEditor(DrawContext c, int accent, int sw, int sh) {
        c.fill(0, 0, sw, 13, 0xC9000000);
        c.drawText(MC.textRenderer, "HUD EDITOR  ·  Drag cards to move  ·  Close chat to finish", 6, 3, 0xFFE8EBF2, false);
        for (int i = 0; i < IDS.length; i++) {
            if (i == 0 && !ReallinClient.modules.watermark.isEnabled()) continue;
            if (i == 1 && !ReallinClient.modules.targetHud.isEnabled()) continue;
            if (i == 2 && !ReallinClient.modules.effectsHud.isEnabled()) continue;
            if (i == 3 && !ReallinClient.modules.bindsHud.isEnabled()) continue;
            if (i == 4 && !ReallinClient.modules.cooldownsHud.isEnabled()) continue;
            int width = W[i];
            rounded(c, X[i], Y[i], width, H[i], 5, 0xAA0D111A);
            outline(c, X[i], Y[i], width, H[i], accent);
            c.fill(X[i] + width - 7, Y[i] + H[i] - 2, X[i] + width - 2, Y[i] + H[i] - 1, accent);
            c.drawText(MC.textRenderer, switch (i) { case 0 -> "WATERMARK"; case 1 -> "TARGET HUD"; case 2 -> "EFFECTS"; case 3 -> "BINDS"; default -> "COOLDOWNS"; }, X[i] + 3, Y[i] - 10, accent, true);
        }
    }

    private static void updateDrag(int sw, int sh) {
        long window = MC.getWindow().getHandle();
        double[] mx = new double[1], my = new double[1];
        GLFW.glfwGetCursorPos(window, mx, my);
        double scale = MC.getWindow().getScaleFactor();
        int x = (int) (mx[0] / scale), y = (int) (my[0] / scale);
        boolean down = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        if (down && !wasDown && drag < 0) {
            for (int i = 0; i < IDS.length; i++) {
                boolean enabled = switch (i) { case 0 -> ReallinClient.modules.watermark.isEnabled(); case 1 -> ReallinClient.modules.targetHud.isEnabled(); case 2 -> ReallinClient.modules.effectsHud.isEnabled(); default -> ReallinClient.modules.bindsHud.isEnabled(); };
                if (!enabled || !insideHeader(x, y, i, W[i])) continue;
                drag = i; dragDx = x - X[i]; dragDy = y - Y[i];
                resizing = x >= X[i] + W[i] - 9 && y >= Y[i] + H[i] - 9;
                startMouseX = x; startMouseY = y; startWidth = W[i]; startHeight = H[i];
                break;
            }
        }
        if (down && drag >= 0) {
            if (resizing) { W[drag] = Math.max(110, Math.min(420, startWidth + x - startMouseX)); H[drag] = Math.max(24, Math.min(220, startHeight + y - startMouseY)); }
            else { X[drag] = Math.max(0, Math.min(sw - W[drag], x - dragDx)); Y[drag] = Math.max(14, Math.min(sh - H[drag], y - dragDy)); }
        }
        if (!down && wasDown && drag >= 0) { drag = -1; resizing = false; save(); }
        wasDown = down;
    }

    private static boolean insideHeader(int x, int y, int index, int width) {
        return x >= X[index] && x <= X[index] + width && y >= Y[index] && y <= Y[index] + H[index];
    }

    private static int hudAccent() {
        HudStyle style = ReallinClient.modules.hudStyle;
        if (!style.rgb.value) return ReallinClient.modules.interfaceModule.accent.value | 0xFF000000;
        float hue = (float) ((System.currentTimeMillis() * style.rgbSpeed.value / 10000.0) % 1.0);
        return 0xFF000000 | (java.awt.Color.HSBtoRGB(hue, 0.78f, 1.0f) & 0x00FFFFFF);
    }

    private static void panel(DrawContext c, int x, int y, int w, int h, int accent, int bg) {
        HudStyle style = ReallinClient.modules.hudStyle;
        int opacity = (int) (style.opacity.value * 255 / 100.0);
        if (style.rgb.value) rounded(c, x - 2, y - 2, w + 4, h + 4, 8, (45 << 24) | (accent & 0xFFFFFF));
        rounded(c, x + 2, y + 2, w, h, 7, 0x55000000);
        rounded(c, x, y, w, h, 7, (opacity << 24) | (bg & 0xFFFFFF));
        rounded(c, x, y, w, 2, 1, accent);
        outline(c, x, y, w, h, 0x663C4658);
    }

    private static void rounded(DrawContext c, int x, int y, int w, int h, int r, int color) {
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        if (r == 0) { c.fill(x, y, x + w, y + h, color); return; }
        c.fill(x, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(r * r - dy * dy));
            c.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            c.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, color);
        }
    }

    private static void outline(DrawContext c, int x, int y, int w, int h, int color) {
        c.fill(x + 5, y, x + w - 5, y + 1, color); c.fill(x + 5, y + h - 1, x + w - 5, y + h, color);
        c.fill(x, y + 5, x + 1, y + h - 5, color); c.fill(x + w - 1, y + 5, x + w, y + h - 5, color);
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        if (!Files.exists(FILE)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(FILE)) {
            p.load(in);
            for (int i = 0; i < IDS.length; i++) { X[i] = Integer.parseInt(p.getProperty(IDS[i] + ".x", String.valueOf(X[i]))); Y[i] = Integer.parseInt(p.getProperty(IDS[i] + ".y", String.valueOf(Y[i]))); W[i] = Integer.parseInt(p.getProperty(IDS[i] + ".w", String.valueOf(W[i]))); H[i] = Integer.parseInt(p.getProperty(IDS[i] + ".h", String.valueOf(H[i]))); }
        } catch (Exception ignored) {}
    }

    private static void save() {
        Properties p = new Properties();
        for (int i = 0; i < IDS.length; i++) { p.setProperty(IDS[i] + ".x", String.valueOf(X[i])); p.setProperty(IDS[i] + ".y", String.valueOf(Y[i])); p.setProperty(IDS[i] + ".w", String.valueOf(W[i])); p.setProperty(IDS[i] + ".h", String.valueOf(H[i])); }
        try { Files.createDirectories(FILE.getParent()); try (OutputStream out = Files.newOutputStream(FILE)) { p.store(out, "Reallin HUD layout"); } } catch (Exception ignored) {}
    }
}
