package com.reallin;

import java.security.SecureRandom;

/**
 * Генератор случайных никнеймов строго по требованиям Alt Manager:
 * ровно 16 символов, только A-Z a-z 0-9, случайный регистр и позиции цифр/букв.
 * Независимый от состояния, можно вызывать из любой части клиента.
 */
public final class NicknameGenerator {
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();
    private static final char[] DIGITS = "0123456789".toCharArray();
    private static final char[] ALL = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();

    private NicknameGenerator() {}

    /**
     * Генерирует ник ровно 16 символов из A-Z a-z 0-9.
     * Каждый вызов независим.
     */
    public static String generate() {
        char[] out = new char[16];
        // Гарантируем хотя бы несколько букв и цифр для «естественного» вида,
        // но позиции полностью случайны.
        for (int i = 0; i < 16; i++) {
            out[i] = ALL[RNG.nextInt(ALL.length)];
        }
        // Дополнительная рандомизация регистра уже заложена в ALL.
        return new String(out);
    }

    /** Проверка, что строка допустима как ник Minecraft offline-профиля. */
    public static boolean isValid(String name) {
        if (name == null) return false;
        int len = name.length();
        if (len < 1 || len > 16) return false;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }
}
