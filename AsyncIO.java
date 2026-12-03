package com.reallin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Запись файлов вне игрового потока. Один поток-писатель -> записи идут строго по порядку.
 * Данные (строка) готовит вызывающий поток, поэтому гонок с изменением состояния нет.
 * Запись атомарная (tmp + move): при сбое старый файл остаётся целым.
 */
final class AsyncIO {
    private AsyncIO() {}

    private static final ExecutorService EX = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "reallin-io");
        t.setDaemon(true);
        return t;
    });

    static void write(Path target, String content) { write(target, content.getBytes(StandardCharsets.UTF_8)); }

    static void write(Path target, byte[] content) {
        try { EX.execute(() -> writeNow(target, content)); }
        catch (RuntimeException ignored) { writeNow(target, content); }
    }

    /** Синхронная атомарная запись (используется писателем и тестами). */
    static boolean writeNow(Path target, byte[] content) {
        try {
            Path dir = target.toAbsolutePath().getParent();
            if (dir != null) Files.createDirectories(dir);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, content);
            try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Ждёт, пока все поставленные в очередь записи завершатся (перед чтением того же файла и при выходе). */
    static void flush() {
        try {
            Future<?> f = EX.submit(() -> {});
            f.get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) {}
    }
}
