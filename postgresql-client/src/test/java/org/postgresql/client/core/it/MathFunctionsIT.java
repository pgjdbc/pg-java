package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises PostgreSQL's built-in math functions and operators (abs/sign/ceil/floor/round/trunc,
 * power/sqrt, mod/div, gcd/lcm, the arithmetic operators, pi/trig, and logarithms) against a real
 * server, decoding each result through the core row accessors (ADR-0003).
 */
@Timeout(60)
class MathFunctionsIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and reads column 1 of the single row as an int. */
    private static int intval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Runs {@code sql} and reads column 1 of the single row as a long. */
    private static long longval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    /** Runs {@code sql} and reads column 1 of the single row as a double. */
    private static double dval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getDouble(1);
        }
    }

    /** Runs {@code sql} and reads column 1 of the single row as a BigDecimal. */
    private static BigDecimal numval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, BigDecimal.class);
        }
    }

    @Test
    void absSignNegation() {
        assertEquals(7, intval("SELECT abs(-7)"));
        assertEquals(-1.0, dval("SELECT sign(-3.0)"), 1e-9);
        assertEquals(5, intval("SELECT -(-5)"));
    }

    @Test
    void ceilFloorRoundTrunc() {
        assertEquals(2.0, dval("SELECT ceil(1.1)"), 1e-9);
        assertEquals(1.0, dval("SELECT floor(1.9)"), 1e-9);
        assertEquals(3.0, dval("SELECT round(2.5)"), 1e-9);
        assertEquals(2.0, dval("SELECT trunc(2.9)"), 1e-9);
    }

    @Test
    void roundWithScale() {
        assertEquals(0, numval("SELECT round(3.14159::numeric, 2)").compareTo(new BigDecimal("3.14")));
    }

    @Test
    void powerSqrtExp() {
        assertEquals(1024.0, dval("SELECT power(2, 10)"), 1e-9);
        assertEquals(12.0, dval("SELECT sqrt(144.0)"), 1e-9);
    }

    @Test
    void modAndDiv() {
        assertEquals(1, intval("SELECT mod(10, 3)"));
        assertEquals(1, intval("SELECT 10 % 3"));
        assertEquals(3, intval("SELECT div(10, 3)"));
    }

    @Test
    void gcdLcm() {
        assumeServerAtLeast("gcd/lcm", 13);
        assertEquals(6, intval("SELECT gcd(12, 18)"));
        assertEquals(12, intval("SELECT lcm(4, 6)"));
    }

    @Test
    void integerDivisionAndModuloOperators() {
        assertEquals(3, intval("SELECT 7 / 2"));
        assertEquals(3.5, dval("SELECT 7.0 / 2"), 1e-9);
    }

    @Test
    void piAndTrig() {
        assertEquals(Math.PI, dval("SELECT pi()"), 1e-9);
        assertEquals(0.0, dval("SELECT sin(0)"), 1e-9);
        assertEquals(1.0, dval("SELECT cos(0)"), 1e-9);
    }

    @Test
    void logarithms() {
        assertEquals(0.0, dval("SELECT ln(1)"), 1e-9);
        assertEquals(2.0, dval("SELECT log(100)"), 1e-9);
        assertEquals(3.0, dval("SELECT log(2, 8)"), 1e-9);
    }
}
