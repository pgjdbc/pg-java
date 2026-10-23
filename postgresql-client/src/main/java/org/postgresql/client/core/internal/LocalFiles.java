package org.postgresql.client.core.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads the small local files a connection is configured with (TLS material, pgpass) without
 * assuming the configured path names one. {@code /dev/zero} or {@code /dev/urandom} would otherwise
 * be read until the heap ran out, and a FIFO or {@code /dev/stdin} would block the connect forever:
 * {@code loginTimeout} does not interrupt a file read.
 */
public final class LocalFiles {

    /** Far beyond any certificate bundle, private key or pgpass file. */
    static final int MAX_BYTES = 16 << 20;

    private LocalFiles() {}

    /**
     * Reads {@code file} whole, refusing anything but a regular file of at most {@link #MAX_BYTES}.
     * A missing file fails the same way it did before, from the open.
     */
    public static byte[] readRegularFile(Path file) throws IOException {
        if (Files.exists(file) && !Files.isRegularFile(file)) {
            throw new FileSystemException(file.toString(), null, "not a regular file");
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new FileSystemException(file.toString(), null, "larger than " + MAX_BYTES + " bytes");
            }
            return bytes;
        }
    }
}
