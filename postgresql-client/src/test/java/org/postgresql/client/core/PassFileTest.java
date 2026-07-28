package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.client.core.internal.jdbc.ConnectionStringParser;

/**
 * The pgpass file is read only when the connection string asks for it. A driver that reaches into
 * the user's home directory uninvited is doing something the caller did not ask for, so the default
 * is to read nothing; naming a file (or opting into the standard location) turns it on.
 */
class PassFileTest {

    private static Path passFile(Path dir, String content) throws IOException {
        Path file = dir.resolve("pgpass");
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        makePrivate(file);
        return file;
    }

    private static void makePrivate(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(
                    file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // not a POSIX filesystem; the permission rule does not apply there either
        }
    }

    private static String password(PgConnectionConfig config) {
        return config.password() == null ? null : new String(config.password().chars());
    }

    @Test
    void nothingIsReadUnlessAsked(@TempDir Path dir) throws IOException {
        // The file exists and matches, and is still not consulted: no property named it.
        Path file = passFile(dir, "db.example.com:5432:appdb:app:fromfile\n");
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app", Map.of("PGPASSFILE", file.toString()));
        assertNull(config.password(), "PGPASSFILE alone must not enable reading");
    }

    @Test
    void anExplicitPassFileIsRead(@TempDir Path dir) throws IOException {
        Path file = passFile(dir, "db.example.com:5432:appdb:app:fromfile\n");
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app&passfile=" + file, Map.of());
        assertEquals("fromfile", password(config));
    }

    @Test
    void theStandardLocationIsOptedIntoByFlag(@TempDir Path dir) throws IOException {
        // usepassfile=true takes the location from PGPASSFILE (else ~/.pgpass): the environment
        // locates the file, but only the property decides whether it is read at all.
        Path file = passFile(dir, "*:*:*:app:wildcard\n");
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app&usepassfile=true",
                Map.of("PGPASSFILE", file.toString()));
        assertEquals("wildcard", password(config));
    }

    @Test
    void anExplicitPasswordWins(@TempDir Path dir) throws IOException {
        Path file = passFile(dir, "*:*:*:app:fromfile\n");
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app&password=explicit&passfile=" + file, Map.of());
        assertEquals("explicit", password(config));
    }

    @Test
    void aWorldReadablePassFileIsRefused(@TempDir Path dir) throws IOException {
        Path file = passFile(dir, "*:*:*:app:fromfile\n");
        try {
            Files.setPosixFilePermissions(
                    file,
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OTHERS_READ));
        } catch (UnsupportedOperationException ignored) {
            return; // no POSIX permissions to violate
        }

        PgConfigurationException e = assertThrows(
                PgConfigurationException.class,
                () -> ConnectionStringParser.parse(
                        "postgresql://db.example.com:5432/appdb?user=app&passfile=" + file, Map.of()));
        assertTrue(e.getMessage().contains("group or others"), e.getMessage());
    }

    @Test
    void amissingPassFileIsNotAnError(@TempDir Path dir) {
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app&passfile=" + dir.resolve("absent"), Map.of());
        assertNull(config.password());
    }

    @Test
    void aNonMatchingEntryLeavesThePasswordUnset(@TempDir Path dir) throws IOException {
        Path file = passFile(dir, "other.example.com:5432:appdb:app:fromfile\n");
        PgConnectionConfig config = ConnectionStringParser.parse(
                "postgresql://db.example.com:5432/appdb?user=app&passfile=" + file, Map.of());
        assertNull(config.password());
    }
}
