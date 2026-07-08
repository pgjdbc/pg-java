package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage for the pgjdbc {@link PGConnection} vendor ring (N4.3): proxy wiring, {@code unwrap},
 * {@code createArrayOf} widening, and the graceful/stub behaviour of methods that need a live server
 * or an unwired core knob. Functional round-trips (backend PID, {@code LISTEN}/{@code NOTIFY}, COPY,
 * large objects) ride the deferred JDBC integration suite (docs/follow-up.md, N4.3).
 */
class PgConnectionCompatTest {

    @Test
    void wrappedConnectionIsAlsoPgConnection() {
        Connection wrapped = PgConnections.wrap(fakeConnection(new FakeConnection()));
        assertInstanceOf(PGConnection.class, wrapped);
    }

    @Test
    void unwrapAndIsWrapperForRecognizePgConnection() throws SQLException {
        Connection wrapped = PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertSame(wrapped, wrapped.unwrap(PGConnection.class));
        assertSame(wrapped, wrapped.unwrap(Connection.class));
        assertTrue(wrapped.isWrapperFor(PGConnection.class));
        assertTrue(wrapped.isWrapperFor(Connection.class));
    }

    @Test
    void unwrapOfForeignInterfaceDelegatesToNativeConnection() {
        Connection wrapped = PgConnections.wrap(fakeConnection(new FakeConnection()));
        // The fake reports itself as a wrapper for nothing, so the delegated unwrap throws.
        assertThrows(SQLException.class, () -> wrapped.unwrap(CoreConnection.class));
        assertFalse(assertDoesNotThrowBoolean(() -> wrapped.isWrapperFor(CoreConnection.class)));
    }

    @Test
    void ordinaryJdbcCallsForwardToNativeConnection() throws SQLException {
        FakeConnection fake = new FakeConnection();
        Connection wrapped = PgConnections.wrap(fakeConnection(fake));

        wrapped.setAutoCommit(false);

        assertEquals("setAutoCommit", fake.lastMethod);
        assertEquals(false, fake.lastArgs[0]);
    }

    @Test
    void createArrayOfPassesThroughObjectArray() throws SQLException {
        FakeConnection fake = new FakeConnection();
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(fake));

        Object[] elements = {1, 2, 3};
        pg.createArrayOf("int4", elements);

        assertEquals("int4", fake.lastArrayType);
        assertArrayEquals(elements, fake.lastArrayElements);
    }

    @Test
    void createArrayOfBoxesPrimitiveArray() throws SQLException {
        FakeConnection fake = new FakeConnection();
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(fake));

        pg.createArrayOf("int4", new int[] {7, 8});

        assertEquals("int4", fake.lastArrayType);
        assertArrayEquals(new Object[] {7, 8}, fake.lastArrayElements);
    }

    @Test
    void escapeIdentifierQuotesAndDoublesInternalQuotes() throws SQLException {
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertEquals("\"plain\"", pg.escapeIdentifier("plain"));
        assertEquals("\"we\"\"ird\"", pg.escapeIdentifier("we\"ird"));
        assertEquals("\"\"", pg.escapeIdentifier(""));
        assertThrows(SQLException.class, () -> pg.escapeIdentifier("bad\0name"));
    }

    @Test
    void escapeLiteralDoublesQuotesWithoutSurroundingQuotes() throws SQLException {
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        // pgjdbc's escapeLiteral escapes the interior only; the caller adds the surrounding quotes.
        assertEquals("O''Brien", pg.escapeLiteral("O'Brien"));
        assertEquals("plain", pg.escapeLiteral("plain"));
        // standard_conforming_strings is on, so a backslash is an ordinary character (not doubled).
        assertEquals("a\\b", pg.escapeLiteral("a\\b"));
        assertThrows(SQLException.class, () -> pg.escapeLiteral("bad\0value"));
    }

    @Test
    void checkedStubsThrowFeatureNotSupported() {
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertThrows(SQLFeatureNotSupportedException.class, () -> pg.setDefaultFetchSize(10));
    }

    @Test
    void cancelQueryDelegatesToCore() {
        // cancelQuery() delegates to CoreConnection.cancel(); the fake cannot yield a core, so the
        // unwrap failure surfaces as a SQLException rather than the old feature-not-supported stub.
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertThrows(SQLException.class, pg::cancelQuery);
    }

    @Test
    void uncheckedStubsThrowUnsupportedOperation() {
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertThrows(UnsupportedOperationException.class, () -> pg.setPrepareThreshold(5));
        assertThrows(UnsupportedOperationException.class, pg::getPrepareThreshold);
        assertThrows(UnsupportedOperationException.class, pg::getDefaultFetchSize);
        assertThrows(UnsupportedOperationException.class, () -> pg.addDataType("t", "C"));
    }

    @Test
    void coreBackedAccessorsDegradeGracefullyWithoutCore() {
        // The fake cannot yield a CoreConnection, so these fall back rather than throw.
        PGConnection pg = (PGConnection) PgConnections.wrap(fakeConnection(new FakeConnection()));

        assertEquals(0, pg.getBackendPID());
        assertNull(pg.getParameterStatus("server_version"));
        assertTrue(pg.getParameterStatuses().isEmpty());
    }

    // -- Fake native connection -----------------------------------------------------------------

    private static Connection fakeConnection(FakeConnection handler) {
        return (Connection) Proxy.newProxyInstance(
                PgConnectionCompatTest.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    /** A minimal {@link Connection} stand-in that records calls and refuses every {@code unwrap}. */
    private static final class FakeConnection implements InvocationHandler {

        String lastMethod;
        Object[] lastArgs;
        String lastArrayType;
        Object[] lastArrayElements;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            lastMethod = method.getName();
            lastArgs = args;
            switch (method.getName()) {
                case "createArrayOf" -> {
                    lastArrayType = (String) args[0];
                    lastArrayElements = (Object[]) args[1];
                    return (Array) null;
                }
                case "unwrap" -> throw new SQLException("not a wrapper for " + args[0]);
                case "isWrapperFor" -> {
                    return false;
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "toString" -> {
                    return "FakeConnection";
                }
                default -> {
                    return defaultValue(method.getReturnType());
                }
            }
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class || type == long.class || type == short.class || type == byte.class) {
                return 0;
            }
            return null;
        }
    }

    private interface BooleanCall {
        boolean call() throws SQLException;
    }

    private static boolean assertDoesNotThrowBoolean(BooleanCall call) {
        try {
            return call.call();
        } catch (SQLException e) {
            throw new AssertionError("unexpected exception", e);
        }
    }
}
