package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.client.core.internal.PgPassFile;

/**
 * TLS material and pgpass paths that do not name a regular file fail fast: {@code /dev/zero} used
 * to run the heap out, and a FIFO blocked the connect forever, out of {@code loginTimeout}'s reach.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class LocalFileSpecialPathTest {

    private static final Path DEV_ZERO = Path.of("/dev/zero");

    @TempDir
    Path dir;

    private Path fifo() throws Exception {
        Path fifo = dir.resolve("fifo");
        Process mkfifo;
        try {
            mkfifo = new ProcessBuilder("mkfifo", fifo.toString()).start();
        } catch (java.io.IOException e) {
            assumeTrue(false, "mkfifo is not available");
            throw e;
        }
        assumeTrue(mkfifo.waitFor() == 0 && Files.exists(fifo), "mkfifo failed");
        return fifo;
    }

    @Test
    void rootCertOnDevZeroFails() {
        assumeTrue(Files.exists(DEV_ZERO));
        SslConfig ssl = SslConfig.builder().rootCertFile(DEV_ZERO).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.verifyingTrustManagers(ssl));
    }

    @Test
    void rootCertOnAFifoFails() throws Exception {
        SslConfig ssl = SslConfig.builder().rootCertFile(fifo()).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.verifyingTrustManagers(ssl));
    }

    @Test
    void crlOnADirectoryFails() {
        SslConfig ssl = SslConfig.builder().crlFile(dir).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.verifyingTrustManagers(ssl));
    }

    @Test
    void clientCertAndKeyOnDevZeroFail() {
        assumeTrue(Files.exists(DEV_ZERO));
        SslConfig ssl = SslConfig.builder().certFile(DEV_ZERO).keyFile(DEV_ZERO).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.keyManagers(ssl));
    }

    @Test
    void oversizedRegularFileFails() throws Exception {
        Path big = dir.resolve("big.pem");
        try (RandomAccessFile file = new RandomAccessFile(big.toFile(), "rw")) {
            file.setLength(17L << 20); // sparse: costs no disk
        }
        SslConfig ssl = SslConfig.builder().rootCertFile(big).build();
        assertThrows(PgTlsException.class, () -> SslMaterials.verifyingTrustManagers(ssl));
    }

    @Test
    void pgpassOnAFifoFails() throws Exception {
        Path fifo = fifo();
        assertThrows(UncheckedIOException.class, () -> PgPassFile.lookupFile(fifo, "h", 5432, "db", "u"));
    }
}
