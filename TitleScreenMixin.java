package com.reallin.mixin;

import com.reallin.AltManagerScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Добавляет кнопку «Alt Manager» в главное меню.
 * Расположение: под основными кнопками, гармонично с ванильным layout.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {

    protected TitleScreenMixin(Text title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void reallin$addAltManagerButton(CallbackInfo ci) {
        int w = 200;
        int h = 20;
        // Ваниль: кнопки по центру, Singleplayer ~ height/4 + 48, Multiplayer +24, Realms +24, Options/Quit ниже.
        // Ставим Alt Manager чуть ниже блока Options/Quit, чтобы не перекрывать.
        int x = this.width / 2 - w / 2;
        int y = this.height / 4 + 48 + 72 + 12; // после Realms + Options row + отступ

        // На очень маленьких экранах поднимаем
        if (y + h + 8 > this.height) {
            y = this.height - h - 28;
        }

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Alt Manager"), btn -> {
            this.client.setScreen(new AltManagerScreen(this));
        }).dimensions(x, y, w, h).build());
    }
}
