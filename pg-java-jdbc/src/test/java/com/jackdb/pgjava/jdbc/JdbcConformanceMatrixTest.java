package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.protocol.Oids;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pins the "deliberately unsupported" cells of {@code docs/jdbc-conformance-matrix.md} that are
 * reachable without a live connection: they must throw {@link SQLFeatureNotSupportedException}, never
 * silently no-op (N3.5). The SQL-executing conformance assertions ride with the JDBC integration
 * suite (N3.6).
 */
class JdbcConformanceMatrixTest {

    @Test
    void arrayGetResultSetIsUnsupported() {
        PgArray array = new PgArray(List.of("a", "b"), Oids.TEXT);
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
}
