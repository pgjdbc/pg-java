package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.SessionState;

/**
 * Unit coverage for the pgjdbc {@link PGConnection} vendor ring (N4.3): proxy wiring, {@code unwrap},
 * {@code createArrayOf} widening, and the graceful/stub behaviour of methods that need a live server
 * or an unwired core knob. Functional round-trips (backend PID, {@code LISTEN}/{@code NOTIFY}, COPY,
 * large objects) ride the deferred JDBC integration suite (docs/follow-up.md, N4.3).
 */
class PgConnectionCompatTest {

    @Test
    void wrappedConnectionIsAlsoPgConnection() {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));
        assertInstanceOf(PGConnection.class, wrapped);
    }

    @Test
    void unwrapAndIsWrapperForRecognizePgConnection() throws SQLException {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));

        assertSame(wrapped, wrapped.unwrap(PGConnection.class));
        assertSame(wrapped, wrapped.unwrap(Connection.class));
        assertTrue(wrapped.isWrapperFor(PGConnection.class));
        assertTrue(wrapped.isWrapperFor(Connection.class));
    }

    @Test
    void unwrapOfForeignInterfaceDelegatesToNativeConnection() {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));
        // The fake reports itself as a wrapper for nothing, so the delegated unwrap throws.
        assertThrows(SQLException.class, () -> wrapped.unwrap(PgConnection.class));
        assertFalse(assertDoesNotThrowBoolean(() -> wrapped.isWrapperFor(PgConnection.class)));
    }

    @Test
    void ordinaryJdbcCallsForwardToNativeConnection() throws SQLException {
        FakeConnection fake = new FakeConnection();
        Connection wrapped = CompatConnections.wrap(fakeConnection(fake));

        wrapped.setAutoCommit(false);

        assertEquals("setAutoCommit", fake.lastMethod);
        assertEquals(false, fake.lastArgs[0]);
    }

    @Test
    void createArrayOfPassesThroughObjectArray() throws SQLException {
        FakeConnection fake = new FakeConnection();
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(fake));

        Object[] elements = {1, 2, 3};
        pg.createArrayOf("int4", elements);

        assertEquals("int4", fake.lastArrayType);
        assertArrayEquals(elements, fake.lastArrayElements);
    }

    @Test
    void createArrayOfBoxesPrimitiveArray() throws SQLException {
        FakeConnection fake = new FakeConnection();
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(fake));

        pg.createArrayOf("int4", new int[] {7, 8});

        assertEquals("int4", fake.lastArrayType);
        assertArrayEquals(new Object[] {7, 8}, fake.lastArrayElements);
    }

    @Test
    void escapeIdentifierQuotesAndDoublesInternalQuotes() throws SQLException {
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        assertEquals("\"plain\"", pg.escapeIdentifier("plain"));
        assertEquals("\"we\"\"ird\"", pg.escapeIdentifier("we\"ird"));
        assertEquals("\"\"", pg.escapeIdentifier(""));
        assertThrows(SQLException.class, () -> pg.escapeIdentifier("bad\0name"));
    }

    @Test
    void escapeLiteralDoublesQuotesWithoutSurroundingQuotes() throws SQLException {
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        // pgjdbc's escapeLiteral escapes the interior only; the caller adds the surrounding quotes.
        assertEquals("O''Brien", pg.escapeLiteral("O'Brien"));
        assertEquals("plain", pg.escapeLiteral("plain"));
        // standard_conforming_strings is on, so a backslash is an ordinary character (not doubled).
        assertEquals("a\\b", pg.escapeLiteral("a\\b"));
        assertThrows(SQLException.class, () -> pg.escapeLiteral("bad\0value"));
    }

    @Test
    void escapeLiteralDoublesBackslashesWhenStandardConformingStringsIsOff() throws SQLException {
        // SessionBootstrap refuses "off" only at connect time; a later SET can still turn it off,
        // and an undoubled backslash would then escape the caller's closing quote.
        FakeConnection fake = new FakeConnection();
        fake.core = coreWithStandardConformingStrings(false);
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(fake));

        assertEquals("\\\\'' || 1; --", pg.escapeLiteral("\\' || 1; --"));
        assertEquals("O''Brien", pg.escapeLiteral("O'Brien"));

        fake.core = coreWithStandardConformingStrings(true);
        PGConnection on = (PGConnection) CompatConnections.wrap(fakeConnection(fake));
        assertEquals("\\'' || 1; --", on.escapeLiteral("\\' || 1; --"));
    }

    private static PgConnection coreWithStandardConformingStrings(boolean on) {
        SessionState state = new SessionState(null, StandardCharsets.UTF_8, true, "UTC", "ISO, MDY", on);
        return (PgConnection) Proxy.newProxyInstance(
                PgConnectionCompatTest.class.getClassLoader(), new Class<?>[] {PgConnection.class}, (p, m, a) -> {
                    if (m.getName().equals("sessionState")) {
                        return state;
                    }
                    throw new UnsupportedOperationException(m.getName());
                });
    }

    @Test
    void vendorSettingsRoundTripAndSeedFromDefaults() throws SQLException {
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        // pgjdbc defaults: extended mode, prepare threshold 5, fetch size 0.
        assertEquals(org.postgresql.jdbc.PreferQueryMode.EXTENDED, pg.getPreferQueryMode());
        assertEquals(5, pg.getPrepareThreshold());
        assertEquals(0, pg.getDefaultFetchSize());

        pg.setPrepareThreshold(3);
        assertEquals(3, pg.getPrepareThreshold());
        // pgjdbc semantics: a negative threshold reads back as 1 (prepare from first execution).
        pg.setPrepareThreshold(-1);
        assertEquals(1, pg.getPrepareThreshold());
        pg.setDefaultFetchSize(10);
        assertEquals(10, pg.getDefaultFetchSize());
        assertThrows(SQLException.class, () -> pg.setDefaultFetchSize(-1));
    }

    @Test
    void statementsCarryThePgStatementRing() throws SQLException {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));

        java.sql.Statement statement = wrapped.createStatement();
        assertInstanceOf(PGStatement.class, statement);
        assertSame(statement, statement.unwrap(PGStatement.class));
        assertTrue(statement.isWrapperFor(PGStatement.class));
        assertSame(wrapped, statement.getConnection());

        PGStatement pgStatement = (PGStatement) statement;
        assertEquals(5, pgStatement.getPrepareThreshold());
        assertTrue(pgStatement.isUseServerPrepare());
        pgStatement.setUseServerPrepare(false);
        assertEquals(0, pgStatement.getPrepareThreshold());
        assertFalse(pgStatement.isUseServerPrepare());
        assertEquals(0L, pgStatement.getLastOID());
        assertFalse(pgStatement.getAdaptiveFetch());
    }

    @Test
    void cancelQueryDelegatesToCore() {
        // cancelQuery() delegates to PgConnection.cancel(); the fake cannot yield a core, so the
        // unwrap failure surfaces as a SQLException rather than the old feature-not-supported stub.
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        assertThrows(SQLException.class, pg::cancelQuery);
    }

    @Test
    void uncheckedStubsThrowUnsupportedOperation() {
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        assertThrows(UnsupportedOperationException.class, () -> pg.addDataType("t", "C"));
        assertThrows(UnsupportedOperationException.class, () -> pg.setAdaptiveFetch(true));
        assertFalse(pg.getAdaptiveFetch());
    }

    @Test
    void coreBackedAccessorsDegradeGracefullyWithoutCore() {
        // The fake cannot yield a PgConnection, so these fall back rather than throw.
        PGConnection pg = (PGConnection) CompatConnections.wrap(fakeConnection(new FakeConnection()));

        assertEquals(0, pg.getBackendPID());
        assertNull(pg.getParameterStatus("server_version"));
        assertTrue(pg.getParameterStatuses().isEmpty());
    }

    // -- Fake native connection -----------------------------------------------------------------

    private static Connection fakeConnection(FakeConnection handler) {
        return (Connection) Proxy.newProxyInstance(
                PgConnectionCompatTest.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    /**
     * A minimal {@link Connection} stand-in that records calls and refuses every {@code unwrap},
     * except to {@link PgConnection} when a {@link #core} is set.
     */
    private static final class FakeConnection implements InvocationHandler {

        PgConnection core;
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
                case "unwrap" -> {
                    if (core != null && args[0] == PgConnection.class) {
                        return core;
                    }
                    throw new SQLException("not a wrapper for " + args[0]);
                }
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

    /**
     * getAutosave answers the connection's real mode. It is the cheapest single symbol in the
     * pgjdbc-suite exclusion list -- 25 test methods across SchemaTest and LargeObjectManagerTest
     * are excluded solely because it did not exist, and both use it as an assumeTrue guard against
     * AutoSave.NEVER (compat-suites/pgjdbc/EXCLUDED-CLASSES.md).
     */
    @Test
    void getAutosaveReportsTheConnectionMode() throws SQLException {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));
        assertEquals(
                org.postgresql.jdbc.AutoSave.NEVER,
                wrapped.unwrap(PGConnection.class).getAutosave());
    }

    /** Re-setting the mode already in force is a no-op; ported code often restores the current value. */
    @Test
    void setAutosaveToTheCurrentModeIsANoOp() throws SQLException {
        PGConnection pg =
                CompatConnections.wrap(fakeConnection(new FakeConnection())).unwrap(PGConnection.class);
        pg.setAutosave(org.postgresql.jdbc.AutoSave.NEVER);
        assertEquals(org.postgresql.jdbc.AutoSave.NEVER, pg.getAutosave());
    }

    /** A real change is refused rather than silently ignored: the mode is fixed at connect time. */
    @Test
    void setAutosaveToADifferentModeIsRefused() throws SQLException {
        PGConnection pg =
                CompatConnections.wrap(fakeConnection(new FakeConnection())).unwrap(PGConnection.class);
        assertThrows(UnsupportedOperationException.class, () -> pg.setAutosave(org.postgresql.jdbc.AutoSave.ALWAYS));
    }

    /**
     * BaseConnection.isColumnSanitiserDisabled reports what findColumn actually does -- exact match
     * then case-insensitive, i.e. pgjdbc's sanitiser ENABLED -- rather than echoing back the
     * disableColumnSanitiser property, which is classified UNSUPPORTED and ignored. Unblocks the
     * ColumnSanitiser* and CaseOptimiserDataSource classes (19 methods).
     */
    @Test
    void columnSanitiserIsNeverReportedDisabled() throws SQLException {
        Connection wrapped = CompatConnections.wrap(fakeConnection(new FakeConnection()));
        assertFalse(wrapped.unwrap(org.postgresql.core.BaseConnection.class).isColumnSanitiserDisabled());
    }
}
