package com.reallin;

/** Global visual controls shared by all HUD cards. */
public class HudStyle extends Module {
    public final Setting.Num scale = num("HUD Scale", 0.7, 1.6, 0.05, 1.0, 2, "x");
    public final Setting.Num opacity = num("HUD Opacity", 20, 100, 5, 92, 0, "%");
    public final Setting.Bool rgb = bool("RGB Glow", false);
    public final Setting.Num rgbSpeed = num("RGB Speed", 0.1, 3.0, 0.1, 0.8, 1, "x");

    public HudStyle() { super("HUD Style", Category.HUD); }
}
