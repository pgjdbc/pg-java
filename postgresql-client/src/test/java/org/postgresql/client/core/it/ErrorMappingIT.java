package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgDataException;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgIntegrityConstraintException;
import org.postgresql.client.core.PgSyntaxException;

/**
 * Verifies that a server error is surfaced as the typed {@link PgException} subtype selected
 * from its SQLSTATE class, and that the SQLSTATE and structured server message stay exposed on
 * the thrown instance (ADR-0007 exception/warning model, ADR-0003).
 *
 * <p>Per {@code PgExceptions.fromServerMessage}, SQLSTATE class "42" maps to
 * {@link PgSyntaxException}, class "23" to {@link PgIntegrityConstraintException}, and class
 * "22" to {@link PgDataException}. Each error statement is self-contained, so a single shared
 * autocommit connection is reused across tests: after a server error each statement is
 * independent.
 */
@Timeout(60)
class ErrorMappingIT extends AbstractPostgresIT {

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

    @Test
    void syntaxError() {
        PgException ex = assertThrows(
                PgSyntaxException.class, () -> connection.execute("SELCT 1").close());
        assertEquals("42601", ex.sqlState());
    }

    @Test
    void undefinedTable() {
        PgException ex = assertThrows(
                PgSyntaxException.class,
                () -> connection.execute("SELECT * FROM no_such_table_xyz").close());
        assertEquals("42P01", ex.sqlState());
    }

    @Test
    void uniqueViolation() {
        connection.execute("CREATE TEMP TABLE em_unique_t (id int PRIMARY KEY)").close();
        connection.execute("INSERT INTO em_unique_t (id) VALUES (1)").close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("INSERT INTO em_unique_t (id) VALUES (1)")
                .close());
        assertEquals("23505", ex.sqlState());
    }

    @Test
    void notNullViolation() {
        connection.execute("CREATE TEMP TABLE em_notnull_t (id int NOT NULL)").close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("INSERT INTO em_notnull_t (id) VALUES (NULL)")
                .close());
        assertEquals("23502", ex.sqlState());
    }

    @Test
    void divisionByZero() {
        PgException ex = assertThrows(
                PgDataException.class, () -> connection.execute("SELECT 1/0").close());
        assertEquals("22012", ex.sqlState());
    }

    @Test
    void invalidTextRepresentation() {
        PgException ex = assertThrows(
                PgDataException.class,
                () -> connection.execute("SELECT 'abc'::int4").close());
        assertEquals("22P02", ex.sqlState());
    }

    @Test
    void sqlStateIsExposed() {
        PgException ex = assertThrows(
                PgSyntaxException.class, () -> connection.execute("SELCT 1").close());
        assertNotNull(ex.serverMessage());
        assertEquals(5, ex.sqlState().length());
    }
}
