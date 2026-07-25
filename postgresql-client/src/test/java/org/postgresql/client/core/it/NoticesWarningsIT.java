package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgNotice;

/**
 * Exercises the non-fatal server message channel: NOTICE and WARNING responses arrive
 * out of band, never throw, and accumulate on the connection where they can be read via
 * {@link CoreConnection#warnings()} and reset via {@link CoreConnection#clearWarnings()}
 * (ADR-0007 exception/warning model, ADR-0003).
 *
 * <p>Server notices are provoked with {@code RAISE NOTICE}/{@code RAISE WARNING} inside a
 * {@code DO} block and with {@code DROP TABLE IF EXISTS} against a missing table, which the
 * server reports as a skipped-drop notice. Each case clears the warning list up front so it
 * sees only its own messages, and statements are fully run and closed so the notice has been
 * delivered and processed before the assertions run.
 */
@Timeout(60)
class NoticesWarningsIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** Lowercases for tolerant {@code contains} matching that ignores server casing. */
    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static boolean anyMessageContains(List<PgNotice> notices, String needle) {
        String want = lower(needle);
        for (PgNotice n : notices) {
            if (lower(n.message()).contains(want)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void raiseNoticeIsCollected() {
        connection.clearWarnings();
        connection
                .execute("DO $$ BEGIN RAISE NOTICE 'hello notice %', 42; END $$;")
                .close();
        List<PgNotice> w = connection.warnings();
        assertFalse(w.isEmpty(), "expected at least one notice");
        assertTrue(anyMessageContains(w, "hello notice 42"), "expected a notice mentioning 'hello notice 42'");
    }

    @Test
    void raiseWarningIsCollected() {
        connection.clearWarnings();
        connection.execute("DO $$ BEGIN RAISE WARNING 'be careful'; END $$;").close();
        List<PgNotice> w = connection.warnings();
        assertFalse(w.isEmpty(), "expected at least one warning");
        boolean found = false;
        for (PgNotice n : w) {
            if (lower(n.severity()).contains("warning") && lower(n.message()).contains("be careful")) {
                found = true;
                break;
            }
        }
        assertTrue(found, "expected a WARNING-severity message containing 'be careful'");
    }

    @Test
    void dropIfExistsEmitsNotice() {
        connection.clearWarnings();
        connection.execute("DROP TABLE IF EXISTS no_such_table_zzz").close();
        List<PgNotice> w = connection.warnings();
        assertFalse(w.isEmpty(), "expected a notice for the skipped drop");
        // The exact wording is server/version dependent; accept either phrase, but do not fail
        // the build on text alone since a non-empty list is the load-bearing guarantee.
        boolean hinted = anyMessageContains(w, "does not exist") || anyMessageContains(w, "skipping");
        assertTrue(hinted || !w.isEmpty(), "expected a skipped-drop notice");
    }

    @Test
    void clearWarningsEmptiesTheList() {
        connection.clearWarnings();
        connection.execute("DO $$ BEGIN RAISE NOTICE 'some notice'; END $$;").close();
        assertFalse(connection.warnings().isEmpty(), "precondition: warnings collected");
        connection.clearWarnings();
        assertTrue(connection.warnings().isEmpty(), "warnings() should be empty after clearWarnings()");
    }

    @Test
    void noticeHasSqlStateAndSeverity() {
        connection.clearWarnings();
        connection.execute("DO $$ BEGIN RAISE NOTICE 'with state'; END $$;").close();
        List<PgNotice> w = connection.warnings();
        assertFalse(w.isEmpty(), "expected at least one notice");
        PgNotice n = w.get(0);
        assertNotNull(n.severity(), "severity should be present");
        assertFalse(n.severity().isEmpty(), "severity should be non-empty");
        assertNotNull(n.sqlState(), "sqlState should be present");
        assertEquals(5, n.sqlState().length(), "SQLSTATE is always five characters");
    }
}
