package com.reallin;

import java.util.Locale;

public abstract class Setting {
    public final String name;

    protected Setting(String name) { this.name = name; }

    public String id() { return name.toLowerCase(Locale.ROOT).replace(' ', '_'); }
    public abstract void reset();
    public abstract String save();
    public abstract void load(String s);

    public static final class Bool extends Setting {
        public boolean value;
        private final boolean def;

        public Bool(String name, boolean def) { super(name); this.def = def; this.value = def; }
        @Override public void reset() { value = def; }
        @Override public String save() { return String.valueOf(value); }
        @Override public void load(String s) { value = Boolean.parseBoolean(s); }
    }

    public static final class Num extends Setting {
        public double value;
        public final double min, max, step, def;
        public final int dec;
        public final String unit;
        private final String fmt;

        public Num(String name, double min, double max, double step, double def, int dec, String unit) {
            super(name);
            this.min = min; this.max = max; this.step = step; this.def = def; this.dec = dec; this.unit = unit;
            this.fmt = "%." + dec + "f";
            set(def);
        }

        public double get() { return value; }

        public void set(double v) {
            v = Math.max(min, Math.min(max, v));
            v = min + Math.round((v - min) / step) * step;
            double p = Math.pow(10, dec);
            v = Math.round(v * p) / p;
            value = Math.max(min, Math.min(max, v));
        }

        public String display() {
            return (dec == 0 ? String.valueOf(Math.round(value)) : String.format(Locale.ROOT, fmt, value)) + unit;
        }

        @Override public void reset() { set(def); }
        @Override public String save() { return String.valueOf(value); }
        @Override public void load(String s) { try { set(Double.parseDouble(s)); } catch (NumberFormatException ignored) {} }
    }

    public static final class Mode extends Setting {
        public int index;
        public final String[] options;
        private final int def;

        public Mode(String name, int def, String... options) {
            super(name);
            this.options = options;
            this.def = def;
            this.index = def;
        }

        public String get() { return options[index]; }
        public boolean is(String o) { return options[index].equalsIgnoreCase(o); }
        public void cycle() { index = (index + 1) % options.length; }

        public boolean set(String name) {
            for (int i = 0; i < options.length; i++) if (options[i].equalsIgnoreCase(name)) { index = i; return true; }
            return false;
        }

        @Override public void reset() { index = def; }
        @Override public String save() { return options[index]; }
        @Override public void load(String s) { set(s); }
    }

    /** ARGB-цвет. В GUI пока крутится по готовой палитре (см. ClickGuiScreen), а не полным пикером. */
    public static final class Color extends Setting {
        public int value;
        private final int def;

        public Color(String name, int def) { super(name); this.def = def; this.value = def | 0xFF000000; }

        @Override public void reset() { value = def | 0xFF000000; }
        @Override public String save() { return String.format("%08X", value); }
        @Override public void load(String s) {
            try {
                s = s.replace("#", "").replace("0x", "").replace("0X", "");
                long v = Long.parseLong(s, 16);
                value = (int) (s.length() <= 6 ? (v | 0xFF000000) : v);
            } catch (NumberFormatException ignored) {}
        }
    }
}
