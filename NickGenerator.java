package com.reallin;

import java.security.SecureRandom;

/**
 * Генератор случайных ников. Самостоятельный класс - можно вызывать из любой части клиента.
 * Формат: ровно 16 символов [A-Za-z0-9]. Регистр и позиции букв/цифр случайны; в каждом нике есть
 * хотя бы одна заглавная, одна строчная и одна цифра (как в примере aB7kP2mQ9xL4nR8z).
 * Каждый вызов независим от предыдущих (SecureRandom, состояния между вызовами нет).
 */
public final class NickGenerator {
    private NickGenerator() {}

    public static final int LENGTH = 16;
    private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
    private static final String DIGITS = "0123456789";
    private static final String ALL = UPPER + LOWER + DIGITS;
    private static final SecureRandom RND = new SecureRandom();

    public static String generate() {
        char[] c = new char[LENGTH];
        c[0] = UPPER.charAt(RND.nextInt(UPPER.length()));
        c[1] = LOWER.charAt(RND.nextInt(LOWER.length()));
        c[2] = DIGITS.charAt(RND.nextInt(DIGITS.length()));
        for (int i = 3; i < LENGTH; i++) c[i] = ALL.charAt(RND.nextInt(ALL.length()));
        for (int i = LENGTH - 1; i > 0; i--) { // Фишер-Йетс: позиции случайны
            int j = RND.nextInt(i + 1);
            char t = c[i]; c[i] = c[j]; c[j] = t;
        }
        return new String(c);
    }

    /** true, если строка соответствует формату генератора (16 символов A-Za-z0-9). */
    public static boolean isGeneratedFormat(String s) {
        if (s == null || s.length() != LENGTH) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
            if (!ok) return false;
        }
        return true;
    }
}
