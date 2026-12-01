package com.proxy.local;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drains child output without letting the child hold a test directory file open. */
final class TestProcess implements AutoCloseable {
    private final Process process;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final Thread reader;

    TestProcess(String... command) throws IOException {
        process = new ProcessBuilder(command).redirectErrorStream(true).start();
        reader = new Thread(() -> {
            try (InputStream stream = process.getInputStream()) {
                stream.transferTo(output);
            } catch (IOException e) {
                output.writeBytes(("\nFailed to read subprocess output: " + e).getBytes(StandardCharsets.UTF_8));
            }
        }, "test-process-output-" + process.pid());
        reader.setDaemon(true);
        reader.start();
    }

    boolean awaitExit(long seconds) throws InterruptedException {
        if (!process.waitFor(seconds, TimeUnit.SECONDS)) return false;
        reader.join(TimeUnit.SECONDS.toMillis(5));
        assertFalse(reader.isAlive(), "Subprocess output did not close after exit");
        return true;
    }

    int exitValue() {
        return process.exitValue();
    }

    String output() {
        return output.toString(StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws InterruptedException {
        try {
            process.destroy();
            if (!awaitExit(5)) {
                process.destroyForcibly();
                assertTrue(awaitExit(5), () -> "Subprocess did not exit: " + output());
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
