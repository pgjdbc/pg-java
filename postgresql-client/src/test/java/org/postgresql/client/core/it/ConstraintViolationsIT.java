package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgIntegrityConstraintException;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies that SQLSTATE class 23 (integrity constraint) violations surface as the typed
 * {@link PgIntegrityConstraintException}, with the SQLSTATE preserved on the thrown instance
 * (ADR-0007 exception/warning model, ADR-0003).
 *
 * <p>Unique (23505) and not-null (23502) violations are already covered by {@code ErrorMappingIT};
 * this class adds foreign-key (23503), check (23514), and domain constraint cases (a domain CHECK
 * is 23514 and a domain NOT NULL is 23502 -- both class 23). Per
 * {@code PgExceptions.fromServerMessage}, SQLSTATE class "23" maps to
 * {@link PgIntegrityConstraintException}. Each failing statement is self-contained, so a single
 * shared autocommit connection is reused: after a server error each statement is independent, and
 * the supporting tables/domains are created in their own
 * statements before the statement that is expected to fail.
 */
@Timeout(60)
class ConstraintViolationsIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            // Domains cannot be TEMP like the tables, so drop them explicitly to leave a
            // persistent server (pg.it.host) clean for the next run.
            connection.execute("DROP DOMAIN IF EXISTS cv_posint_dom").close();
            connection.execute("DROP DOMAIN IF EXISTS cv_notnull_dom").close();
            connection.close();
        }
    }

    /**
     * Runs {@code sql} and fully consumes the result. A failing INSERT/DELETE reports its error
     * before any row, so closing the stream is enough; a failing {@code SELECT value::domain}
     * sends RowDescription first and only raises the domain error while producing the row, which
     * surfaces from {@code next()} ({@code close()} would also surface it now that draining
     * captures trailing errors, but consuming keeps the throw site explicit).
     */
    private static void consume(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            while (rs.next()) {
                // drain; execution-time errors are thrown from next()
            }
        }
    }

    @Test
    void foreignKeyViolationOnInsert() {
        connection
                .execute("CREATE TEMP TABLE cv_fk_ins_parent (id int PRIMARY KEY)")
                .close();
        connection
                .execute("CREATE TEMP TABLE cv_fk_ins_child (id int REFERENCES cv_fk_ins_parent(id))")
                .close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("INSERT INTO cv_fk_ins_child (id) VALUES (999)")
                .close());
        assertEquals("23503", ex.sqlState());
    }

    @Test
    void foreignKeyViolationOnDelete() {
        connection
                .execute("CREATE TEMP TABLE cv_fk_del_parent (id int PRIMARY KEY)")
                .close();
        connection
                .execute("CREATE TEMP TABLE cv_fk_del_child (id int REFERENCES cv_fk_del_parent(id))")
                .close();
        connection.execute("INSERT INTO cv_fk_del_parent (id) VALUES (1)").close();
        connection.execute("INSERT INTO cv_fk_del_child (id) VALUES (1)").close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("DELETE FROM cv_fk_del_parent WHERE id = 1")
                .close());
        assertEquals("23503", ex.sqlState());
    }

    @Test
    void checkConstraintViolation() {
        connection.execute("CREATE TEMP TABLE cv_check_t (n int CHECK (n > 0))").close();
        PgException ex = assertThrows(PgIntegrityConstraintException.class, () -> connection
                .execute("INSERT INTO cv_check_t (n) VALUES (-5)")
                .close());
        assertEquals("23514", ex.sqlState());
    }

    @Test
    void domainCheckViolation() {
        connection.execute("DROP DOMAIN IF EXISTS cv_posint_dom").close();
        connection
                .execute("CREATE DOMAIN cv_posint_dom AS int CHECK (VALUE > 0)")
                .close();
        PgException ex =
                assertThrows(PgIntegrityConstraintException.class, () -> consume("SELECT (-1)::cv_posint_dom"));
        assertEquals("23514", ex.sqlState());
    }

    @Test
    void notNullViaDomain() {
        connection.execute("DROP DOMAIN IF EXISTS cv_notnull_dom").close();
        connection.execute("CREATE DOMAIN cv_notnull_dom AS int NOT NULL").close();
        // A domain NOT NULL violation is reported as not_null_violation (SQLSTATE 23502, class 23),
        // so it maps to PgIntegrityConstraintException -- not the class-22 PgDataException.
        PgException ex =
                assertThrows(PgIntegrityConstraintException.class, () -> consume("SELECT NULL::cv_notnull_dom"));
        assertEquals("23502", ex.sqlState());
    }

    @Test
    void constraintViolationExposesServerMessage() {
        connection.execute("CREATE TEMP TABLE cv_msg_t (n int CHECK (n > 0))").close();
        PgException ex = assertThrows(
                PgIntegrityConstraintException.class,
                () -> connection.execute("INSERT INTO cv_msg_t (n) VALUES (-5)").close());
        assertNotNull(ex.serverMessage());
        assertFalse(ex.getMessage().isEmpty());
    }
}
