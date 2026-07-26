package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.jdbc.internal.JdbcArray;
import org.postgresql.client.jdbc.internal.JdbcTypes;
import org.postgresql.client.protocol.Oids;

/**
 * Pins the cells of {@code docs/jdbc-conformance-matrix.md} that are reachable without a live
 * connection: the "deliberately unsupported" ones must throw {@link SQLFeatureNotSupportedException}
 * rather than silently no-op (N3.5), and the connection-free FULL/LIMITED classifications are pinned
 * so a reclassified row cannot silently drift back (A7-F10). The SQL-executing conformance
 * assertions ride with the JDBC integration suite (N3.6).
 */
class JdbcConformanceMatrixTest {

    /**
     * An array built without a result-set builder cannot produce one. Arrays the driver hands out
     * always have one (see {@code ArrayResultSetIT}); this is the compat layer's shape, which builds
     * arrays straight from a literal, and it says so rather than pretending.
     */
    @Test
    void arrayGetResultSetIsUnsupportedWithoutABuilder() {
        JdbcArray array = new JdbcArray(List.of("a", "b"), Oids.TEXT);
        assertThrows(SQLFeatureNotSupportedException.class, array::getResultSet);
        assertThrows(SQLFeatureNotSupportedException.class, () -> array.getResultSet(1, 1));
    }

    @Test
    void driverParentLoggerIsUnsupported() {
        assertThrows(SQLFeatureNotSupportedException.class, () -> new PgDriver().getParentLogger());
    }

    @Test
    void dataSourceParentLoggerIsUnsupported() {
        assertThrows(SQLFeatureNotSupportedException.class, () -> new PgSimpleDataSource().getParentLogger());
    }

    /**
     * The PooledConnection statement-event listener registrations are the matrix's one documented
     * NO-OP exception to the unsupported-methods-throw rule (N1.20): statement pooling is
     * unimplemented so events never fire, but pooling frameworks register listeners
     * unconditionally, so registering must not throw.
     */
    @Test
    void statementEventListenerRegistrationIsANoOp() {
        PgPooledConnection pooled = new PgPooledConnection(null);
        pooled.addStatementEventListener(null);
        pooled.removeStatementEventListener(null);
    }

    /** getDriverName is FULL: pgjdbc-identical so driver-name-based dialect autodetection matches. */
    @Test
    void driverNameIsPgjdbcIdentical() {
        // getDriverName returns a constant and never touches the connection.
        assertEquals("PostgreSQL JDBC Driver", new PgDatabaseMetaData(null).getDriverName());
    }

    /**
     * createArrayOf is LIMITED: a built-in element type name resolves to a concrete OID (so the
     * array binds with a declared element type), while an unrecognized name falls back to
     * {@link Oids#UNSPECIFIED} for server inference. Pinning both halves keeps the row honest.
     */
    @Test
    void createArrayOfElementNameResolution() {
        assertEquals(Oids.INT4, JdbcTypes.oidForName("integer"));
        assertEquals(Oids.INT4, JdbcTypes.oidForName("int4"));
        assertEquals(Oids.TEXT, JdbcTypes.oidForName("text"));
        // The PostgreSQL array-type spelling (leading underscore) is accepted for the element name.
        assertEquals(Oids.INT4, JdbcTypes.oidForName("_int4"));
        // An unknown / user-defined type name is left to server inference, not silently mistyped.
        assertEquals(Oids.UNSPECIFIED, JdbcTypes.oidForName("mood"));
        assertNotEquals(Oids.UNSPECIFIED, JdbcTypes.oidForName("uuid"));
    }
}
