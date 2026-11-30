package com.reallin;

/** Настройки компактного информационного HUD. */
public class Watermark extends Module {
    private final Setting.Bool name = bool("Show Client Name", true);
    private final Setting.Bool nick = bool("Show Player Nick", true);
    private final Setting.Bool time = bool("Show System Time", true);
    private final Setting.Bool ping = bool("Show Server Ping", true);
    private final Setting.Bool fps = bool("Show FPS", true);
    private final Setting.Color col = color("Text Color", 0xFF3C8CFF);

    public Watermark() { super("Watermark", Category.HUD); }
    public boolean showName() { return name.value; }
    public boolean showNick() { return nick.value; }
    public boolean showTime() { return time.value; }
    public boolean showPing() { return ping.value; }
    public boolean showFps() { return fps.value; }
    public int textColor() { return col.value; }
}
