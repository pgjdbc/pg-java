package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises PostgreSQL sequence semantics against a real server: nextval/currval/lastval/setval,
 * the START/INCREMENT BY and CYCLE options, and the implicit sequence behind a serial column
 * (ADR-0003).
 *
 * <p>Sequence functions like {@code currval} and {@code lastval} are session-scoped, so each test
 * takes a FRESH connection (try-with-resources) and creates TEMP sequences with distinct names
 * that vanish when that session ends.
 */
@Timeout(60)
class SequenceIT extends AbstractPostgresIT {

    /** Runs {@code sql}, advances to the first row, and returns its single bigint column. */
    private static long lng(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void nextvalIncrements() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s1").close();
            assertEquals(1L, lng(c, "SELECT nextval('s1')"));
            assertEquals(2L, lng(c, "SELECT nextval('s1')"));
            assertEquals(3L, lng(c, "SELECT nextval('s1')"));
        }
    }

    @Test
    void currvalAfterNextval() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s2").close();
            assertEquals(1L, lng(c, "SELECT nextval('s2')"));
            assertEquals(1L, lng(c, "SELECT currval('s2')"));
            assertEquals(2L, lng(c, "SELECT nextval('s2')"));
            assertEquals(2L, lng(c, "SELECT currval('s2')"));
        }
    }

    @Test
    void setval() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s3").close();
            assertEquals(100L, lng(c, "SELECT setval('s3', 100)"));
            assertEquals(101L, lng(c, "SELECT nextval('s3')"));
            // is_called=false leaves the sequence "not yet called", so the next nextval yields the set value.
            assertEquals(200L, lng(c, "SELECT setval('s3', 200, false)"));
            assertEquals(200L, lng(c, "SELECT nextval('s3')"));
        }
    }

    @Test
    void incrementByAndStart() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s4 START WITH 10 INCREMENT BY 5").close();
            assertEquals(10L, lng(c, "SELECT nextval('s4')"));
            assertEquals(15L, lng(c, "SELECT nextval('s4')"));
            assertEquals(20L, lng(c, "SELECT nextval('s4')"));
        }
    }

    @Test
    void lastval() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s5").close();
            assertEquals(1L, lng(c, "SELECT nextval('s5')"));
            // lastval returns the value most recently produced by nextval in this session.
            assertEquals(1L, lng(c, "SELECT lastval()"));
        }
    }

    @Test
    void serialColumnUsesSequence() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP TABLE seqt (id serial, v text)").close();
            c.execute("INSERT INTO seqt (v) VALUES ('a')").close();
            c.execute("INSERT INTO seqt (v) VALUES ('b')").close();
            try (PgResultStream rs = c.execute("SELECT id FROM seqt ORDER BY id")) {
                assertTrue(rs.next(), "expected first row");
                assertEquals(1L, rs.currentRow().getLong(1));
                assertTrue(rs.next(), "expected second row");
                assertEquals(2L, rs.currentRow().getLong(1));
            }
            // serial is backed by an owned sequence; its current value reflects the last insert.
            assertEquals(2L, lng(c, "SELECT currval(pg_get_serial_sequence('seqt', 'id'))"));
        }
    }

    @Test
    void cycleSequence() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("CREATE TEMP SEQUENCE s7 MINVALUE 1 MAXVALUE 3 CYCLE").close();
            assertEquals(1L, lng(c, "SELECT nextval('s7')"));
            assertEquals(2L, lng(c, "SELECT nextval('s7')"));
            assertEquals(3L, lng(c, "SELECT nextval('s7')"));
            // CYCLE wraps back to MINVALUE after the max is reached.
            assertEquals(1L, lng(c, "SELECT nextval('s7')"));
        }
    }
}
