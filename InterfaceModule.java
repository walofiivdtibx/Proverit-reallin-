package com.reallin;

/**
 * Настройки самого GUI: масштаб, прозрачность, анимации, цвет акцента и "блюр" фона.
 * Включён по умолчанию, чтобы его настройки сразу применялись к интерфейсу.
 * Blur пока не настоящий гауссов блюр (это потребовало бы пост-процесс шейдер), а более
 * тёмная заливка позади окна - честная замена-заглушка до появления шейдерного пайплайна.
 */
public class InterfaceModule extends Module {
    public final Setting.Num scale = num("GUI Scale", 0.6, 1.6, 0.05, 1.0, 2, "x");
    public final Setting.Num opacity = num("Opacity", 20, 100, 5, 90, 0, "%");
    public final Setting.Bool animations = bool("Animations", true);
    public final Setting.Bool blur = bool("Blur", false);
    public final Setting.Color accent = color("Accent Color", 0xFF3C8CFF);

    public InterfaceModule() { super("Interface", Category.VISUALS); }
}
