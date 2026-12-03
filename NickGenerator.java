package com.reallin;

import java.security.SecureRandom;

/**
 * Генератор случайных ников. Не зависит от Minecraft, можно вызывать откуда угодно:
 * {@code NickGenerator.generate()}.
 *
 * Формат: ровно 16 символов из [A-Za-z0-9]. В каждом нике гарантированно есть хотя бы одна заглавная
 * буква, одна строчная и одна цифра (как в примере aB7kP2mQ9xL4nR8z); остальные символы выбираются
 * равномерно из всех 62, затем позиции перемешиваются (Fisher-Yates), так что положение букв/цифр
 * и регистр случайны. Каждый вызов независим от предыдущих (SecureRandom, состояния между вызовами нет).
 */
public final class NickGenerator {
    public static final int LENGTH = 16;
    private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
    private static final String DIGITS = "0123456789";
    private static final String ALL = UPPER + LOWER + DIGITS;
    private static final SecureRandom RND = new SecureRandom();

    private NickGenerator() {}

    public static String generate() {
        char[] c = new char[LENGTH];
        c[0] = UPPER.charAt(RND.nextInt(UPPER.length()));
        c[1] = LOWER.charAt(RND.nextInt(LOWER.length()));
        c[2] = DIGITS.charAt(RND.nextInt(DIGITS.length()));
        for (int i = 3; i < LENGTH; i++) c[i] = ALL.charAt(RND.nextInt(ALL.length()));
        for (int i = LENGTH - 1; i > 0; i--) {
            int j = RND.nextInt(i + 1);
            char t = c[i]; c[i] = c[j]; c[j] = t;
        }
        return new String(c);
    }

    /** true, если строка соответствует формату генератора (16 символов A-Za-z0-9, есть заглавная, строчная и цифра). */
    public static boolean isGeneratedFormat(String s) {
        if (s == null || s.length() != LENGTH) return false;
        boolean u = false, l = false, d = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 'A' && ch <= 'Z') u = true;
            else if (ch >= 'a' && ch <= 'z') l = true;
            else if (ch >= '0' && ch <= '9') d = true;
            else return false;
        }
        return u && l && d;
    }

    /**
     * Проверка ника, введённого вручную (правила ванильного Minecraft: 3-16 символов, A-Z a-z 0-9 _).
     * @return null, если ник допустим, иначе текст ошибки.
     */
    public static String validateCustom(String s) {
        if (s == null || s.isEmpty()) return "Введите ник";
        if (s.length() < 3) return "Минимум 3 символа";
        if (s.length() > 16) return "Максимум 16 символов";
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_';
            if (!ok) return "Допустимы только A-Z, a-z, 0-9 и _";
        }
        return null;
    }
}
