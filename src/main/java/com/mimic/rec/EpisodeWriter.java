package com.mimic.rec;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.zip.GZIPOutputStream;

/**
 * Writes one episode as gzipped JSON Lines on a background thread, so disk I/O never stalls the
 * render thread (mouse-move events can arrive at 1000 Hz). Lines are built on the game thread and
 * handed over as plain Strings.
 */
final class EpisodeWriter {

    private static final String EOF = "\u0000EOF";

    private final Path file;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private final Thread thread;
    private volatile long linesWritten;

    EpisodeWriter(Path file) throws IOException {
        this.file = file;
        Files.createDirectories(file.getParent());
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(file), 1 << 16), StandardCharsets.UTF_8), 1 << 16);
        thread = new Thread(() -> run(out), "mimic-episode-writer");
        thread.setDaemon(true);
        thread.start();
    }

    Path file() {
        return file;
    }

    long linesWritten() {
        return linesWritten;
    }

    void write(String line) {
        queue.add(line);
    }

    /** Flushes everything queued so far and closes the file; blocks briefly (bounded) so the gzip trailer is written. */
    void close() {
        queue.add(EOF);
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run(BufferedWriter out) {
        try (out) {
            while (true) {
                String line = queue.take();
                if (line == EOF) break;
                out.write(line);
                out.write('\n');
                linesWritten++;
            }
        } catch (IOException e) {
            System.err.println("[mimic] episode write failed for " + file + ": " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
