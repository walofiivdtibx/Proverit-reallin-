package com.reallin;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;

import java.util.List;

/**
 * Кнопка "Alt Manager" в главном меню через Fabric Screen API (миксины не нужны).
 * Кнопка встаёт четвёртой в основную колонку (под Singleplayer / Multiplayer / Realms), нижний ряд сдвигается
 * на 24 px вниз - раскладка остаётся ванильной. Если места не хватает (очень низкое окно), кнопка ставится в левый верхний угол.
 */
final class AltMenuHook {
    private AltMenuHook() {}

    static void register() {
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (!(screen instanceof TitleScreen)) return;
            AltManager.INSTANCE.refreshSessionName();
            List<ClickableWidget> buttons = Screens.getButtons(screen);

            int stackX = 0, stackBottom = -1;
            for (ClickableWidget b : buttons) {
                if (b.getWidth() == 200 && b.getHeight() == 20) {
                    stackX = b.getX();
                    stackBottom = Math.max(stackBottom, b.getY() + b.getHeight());
                }
            }

            int x, y, bw = 200;
            boolean fits = false;
            if (stackBottom > 0) {
                int lowest = stackBottom;
                for (ClickableWidget b : buttons) {
                    if (b.getY() >= stackBottom && b.getY() - stackBottom <= 24) lowest = Math.max(lowest, b.getY() + b.getHeight());
                }
                fits = lowest + 24 <= h - 14;
                if (fits) {
                    for (ClickableWidget b : buttons) {
                        if (b.getY() >= stackBottom && b.getY() - stackBottom <= 24) b.setY(b.getY() + 24);
                    }
                }
            }
            if (fits) { x = stackX; y = stackBottom + 4; }
            else { x = 6; y = 6; bw = 100; }

            buttons.add(ButtonWidget.builder(Text.literal("Alt Manager"), btn -> client.setScreen(new AltManagerScreen(screen)))
                    .dimensions(x, y, bw, 20).build());

            // текущий аккаунт под кнопкой в углу (строка собирается один раз при инициализации экрана)
            final String label = "Аккаунт: " + (AltManager.INSTANCE.sessionName().isEmpty() ? "-" : AltManager.INSTANCE.sessionName());
            final int lw = Fonts.width(label, false, Fonts.SM) + 16;
            final boolean corner = !fits;
            ScreenEvents.afterRender(screen).register((s, ctx, mx, my, td) -> {
                int ly = corner ? 30 : 6, lx = 6;
                Draw.rrect(ctx, lx, ly, lw, 16, 5, 0x99070B14);
                Draw.border(ctx, lx, ly, lw, 16, 5, 0x24FFFFFF);
                Fonts.draw(ctx, label, lx + 8, ly + 8, 0xFFB4BED3, false, Fonts.SM, false);
            });
        });
    }
}
