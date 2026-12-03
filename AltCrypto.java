package com.reallin;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Шифрование refresh-токенов (AES-256-GCM). Ключ - случайные 32 байта в отдельном файле рядом с конфигом
 * (на POSIX с правами 600). Это защита от случайной утечки: токен не лежит в json открытым текстом, и
 * если кто-то выложит reallin_alts.json (например, в GitHub), без файла ключа он бесполезен.
 * От вредоносной программы с доступом к вашему профилю ОС это не защищает - ключ лежит на том же диске.
 */
final class AltCrypto {
    private static final SecureRandom RND = new SecureRandom();
    private final byte[] key;

    private AltCrypto(byte[] key) { this.key = key; }

    static AltCrypto fromKey(byte[] key) { return new AltCrypto(key); }

    /** Загружает ключ из файла или создаёт новый. Бросает IOException, если файл не прочитать/не записать. */
    static AltCrypto loadOrCreate(Path keyFile) throws IOException {
        if (Files.isRegularFile(keyFile)) {
            byte[] k = Files.readAllBytes(keyFile);
            if (k.length == 32) return new AltCrypto(k);
        }
        byte[] k = new byte[32];
        RND.nextBytes(k);
        Path tmp = keyFile.resolveSibling(keyFile.getFileName() + ".tmp");
        Files.write(tmp, k);
        try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); }
        catch (UnsupportedOperationException | IOException ignored) {} // Windows: права наследуются от папки профиля
        Files.move(tmp, keyFile, StandardCopyOption.REPLACE_EXISTING);
        return new AltCrypto(k);
    }

    String encrypt(String plain) throws java.security.GeneralSecurityException {
        byte[] iv = new byte[12];
        RND.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ByteBuffer bb = ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct);
        return "v1:" + Base64.getEncoder().encodeToString(bb.array());
    }

    /** @return расшифрованный текст или null, если данные повреждены / ключ другой. */
    String decrypt(String enc) {
        try {
            if (enc == null || !enc.startsWith("v1:")) return null;
            byte[] all = Base64.getDecoder().decode(enc.substring(3));
            if (all.length < 13 + 16) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
