package com.reallin.mixin;

import com.reallin.AltManagerScreen;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Отдельная кнопка «Alt Manager» в главном меню.
 * Ставится НИЖЕ всех уже созданных кнопок, без наложений.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {

    protected TitleScreenMixin(Text title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void reallin$addAltManagerButton(CallbackInfo ci) {
        final int bw = 200;
        final int bh = 20;

        // Ищем самый нижний виджет, чтобы не перекрыть Options/Quit/язык
        int maxBottom = 0;
        for (Element e : this.children()) {
            if (e instanceof ClickableWidget w) {
                int bottom = w.getY() + w.getHeight();
                if (bottom > maxBottom) maxBottom = bottom;
            }
        }

        int x = this.width / 2 - bw / 2;
        int y = maxBottom + 8;

        // Если экран слишком низкий — чуть поджимаем, но не залезаем на Realms
        if (y + bh + 6 > this.height) {
            y = Math.max(this.height / 4 + 48 + 72 + 4, this.height - bh - 24);
        }

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Alt Manager"), btn -> {
            if (this.client != null) {
                this.client.setScreen(new AltManagerScreen((TitleScreen) (Object) this));
            }
        }).dimensions(x, y, bw, bh).build());
    }
}
