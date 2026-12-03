package com.reallin;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Шифрование refresh-токенов Microsoft на диске (AES-256-GCM). Ключ = SHA-256(случайный ключ из
 * отдельного файла + имя пользователя ОС). Это защищает от случайной утечки одного reallin_accounts.json
 * (например, при отправке папки config), но НЕ защищает от того, кто получил оба файла на этом же ПК -
 * системного хранилища секретов в чистой Java нет. Пароли клиент не видит и не хранит вообще.
 * Если расшифровать не удалось (файл ключа удалён) - возвращается null, аккаунт просто просит войти заново.
 */
final class TokenVault {
    private static final String PREFIX = "enc1:";
    private final Path keyFile;
    private byte[] key;
    private final SecureRandom rnd = new SecureRandom();

    TokenVault(Path keyFile) { this.keyFile = keyFile; }

    private byte[] key() throws Exception {
        if (key != null) return key;
        byte[] raw = null;
        if (Files.isRegularFile(keyFile)) {
            try { raw = Base64.getDecoder().decode(Files.readString(keyFile, StandardCharsets.UTF_8).trim()); }
            catch (IllegalArgumentException | IOException ignored) {}
            if (raw != null && raw.length < 32) raw = null;
        }
        if (raw == null) {
            raw = new byte[32];
            rnd.nextBytes(raw);
            if (keyFile.getParent() != null) Files.createDirectories(keyFile.getParent());
            Files.writeString(keyFile, Base64.getEncoder().encodeToString(raw), StandardCharsets.UTF_8);
            try { Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------")); }
            catch (Exception ignored) {} // Windows: POSIX-прав нет
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(raw);
        md.update(String.valueOf(System.getProperty("user.name")).getBytes(StandardCharsets.UTF_8));
        key = md.digest();
        return key;
    }

    /** @return строка вида "enc1:..." либо null при ошибке (тогда токен просто не сохраняется). */
    String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        try {
            byte[] iv = new byte[12];
            rnd.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            return null;
        }
    }

    /** @return исходная строка либо null, если формат/ключ не подходят. */
    String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) return null;
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (all.length < 13) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
