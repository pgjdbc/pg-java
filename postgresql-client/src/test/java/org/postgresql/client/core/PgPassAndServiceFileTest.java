package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.PgPassFile;
import org.postgresql.client.core.internal.PgServiceFile;

class PgPassAndServiceFileTest {

    private static String chars(Optional<Secret> secret) {
        return new String(secret.orElseThrow().chars());
    }

    @Test
    void pgpassExactMatch() {
        String content = "db.example.com:5432:appdb:app:s3cret\n";
        Optional<Secret> pw = PgPassFile.lookup(content, "db.example.com", 5432, "appdb", "app");
        assertEquals("s3cret", chars(pw));
    }

    @Test
    void pgpassWildcards() {
        String content = "*:*:*:app:wildpw\n";
        assertEquals("wildpw", chars(PgPassFile.lookup(content, "anyhost", 9999, "anydb", "app")));
        assertTrue(PgPassFile.lookup(content, "anyhost", 9999, "anydb", "other").isEmpty());
    }

    @Test
    void pgpassFirstMatchWinsAndSkipsComments() {
        String content = "# a comment\n" + "host:5432:db:user:first\n" + "host:5432:db:user:second\n";
        assertEquals("first", chars(PgPassFile.lookup(content, "host", 5432, "db", "user")));
    }

    @Test
    void pgpassEscapedColonInPassword() {
        String content = "host:5432:db:user:pa\\:ss\n";
        assertEquals("pa:ss", chars(PgPassFile.lookup(content, "host", 5432, "db", "user")));
    }

    @Test
    void pgpassNoMatch() {
        assertTrue(PgPassFile.lookup("host:5432:db:user:pw", "other", 5432, "db", "user")
                .isEmpty());
    }

    @Test
    void pgpassDefaultPathHonorsEnv() {
        assertEquals(Path.of("/custom/pgpass"), PgPassFile.defaultPath(Map.of("PGPASSFILE", "/custom/pgpass")));
    }

    @Test
    void serviceFileLookup() {
        String content = "# services\n"
                + "[primary]\n"
                + "host=primary.example.com\n"
                + "port=5432\n"
                + "dbname=appdb\n"
                + "\n"
                + "[replica]\n"
                + "host=replica.example.com\n";
        Map<String, String> primary = PgServiceFile.lookup(content, "primary").orElseThrow();
        assertEquals("primary.example.com", primary.get("host"));
        assertEquals("5432", primary.get("port"));
        assertEquals("appdb", primary.get("dbname"));

        Map<String, String> replica = PgServiceFile.lookup(content, "replica").orElseThrow();
        assertEquals("replica.example.com", replica.get("host"));
        assertFalse(replica.containsKey("dbname"));
    }

    @Test
    void serviceFileMissingService() {
        assertTrue(PgServiceFile.lookup("[a]\nhost=h\n", "nonexistent").isEmpty());
    }

    @Test
    void serviceFileDefaultPathHonorsEnv() {
        assertEquals(
                Path.of("/etc/pg_service.conf"),
                PgServiceFile.defaultPath(Map.of("PGSERVICEFILE", "/etc/pg_service.conf")));
    }
}
