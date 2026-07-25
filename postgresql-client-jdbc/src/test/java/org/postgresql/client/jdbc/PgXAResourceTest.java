package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PgXAResource}. These exercise the mapping of the XA lifecycle onto
 * PostgreSQL prepared-transaction SQL and the {@link Xid} <-> gid encoding, using a recording
 * {@link Connection} proxy so no real database is required.
 */
class PgXAResourceTest {

    private static final Xid XID = new TestXid(0x1234, new byte[] {1, 2, 3, 4}, new byte[] {9, 8, 7});
    private static final Xid OTHER_XID = new TestXid(0x9999, new byte[] {5, 6}, new byte[] {7});

    @Test
    void startTurnsOffAutoCommit() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);

        assertFalse(fake.autoCommit);
    }

    @Test
    void prepareIssuesPrepareTransactionAndRestoresAutoCommit() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        int vote = xa.prepare(XID);

        assertEquals(XAResource.XA_OK, vote);
        assertEquals(1, fake.executed.size());
        assertTrue(fake.executed.get(0).startsWith("PREPARE TRANSACTION '"));
        assertTrue(fake.autoCommit, "autocommit should be restored after prepare");
    }

    @Test
    void commitOnePhaseCommitsDirectlyWithoutPreparedSql() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        xa.commit(XID, true);

        assertEquals(1, fake.commits);
        assertTrue(fake.executed.isEmpty(), "one-phase commit must not issue COMMIT PREPARED");
        assertTrue(fake.autoCommit);
    }

    @Test
    void commitTwoPhaseIssuesCommitPrepared() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        xa.prepare(XID);
        xa.commit(XID, false);

        assertEquals(0, fake.commits, "two-phase commit must use COMMIT PREPARED, not Connection.commit");
        assertTrue(fake.executed.get(fake.executed.size() - 1).startsWith("COMMIT PREPARED '"));
    }

    @Test
    void rollbackPreparedIssuesRollbackPrepared() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        xa.prepare(XID);
        xa.rollback(XID);

        assertTrue(fake.executed.get(fake.executed.size() - 1).startsWith("ROLLBACK PREPARED '"));
        assertEquals(0, fake.rollbacks, "a successful ROLLBACK PREPARED must not also roll back locally");
    }

    @Test
    void rollbackFallsBackToLocalRollbackWhenNotPrepared() throws Exception {
        FakeConnection fake = new FakeConnection();
        fake.rollbackPreparedFails = true; // simulate "transaction not prepared"
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        xa.rollback(XID);

        assertEquals(1, fake.rollbacks, "should fall back to Connection.rollback");
        assertTrue(fake.autoCommit, "autocommit should be restored after a local rollback");
    }

    @Test
    void recoverRoundTripsWrittenXidAndIgnoresForeignGids() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        // Capture the gid this resource writes for XID, then feed it back through recover.
        xa.start(XID, XAResource.TMNOFLAGS);
        xa.prepare(XID);
        String gid = gidOf(fake.executed.get(0));

        fake.recoverRows = List.of(
                gid,
                "some-other-app-gid", // not our encoding (wrong shape) -> ignored
                "7_not-base64!_x"); // our shape but undecodable -> ignored

        Xid[] recovered = xa.recover(XAResource.TMSTARTRSCAN);

        assertEquals(1, recovered.length);
        assertEquals(XID.getFormatId(), recovered[0].getFormatId());
        assertArrayEquals(XID.getGlobalTransactionId(), recovered[0].getGlobalTransactionId());
        assertArrayEquals(XID.getBranchQualifier(), recovered[0].getBranchQualifier());
    }

    @Test
    void recoverQueriesPreparedXacts() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.recover(XAResource.TMSTARTRSCAN);

        assertEquals(1, fake.executed.size());
        assertTrue(fake.executed.get(0).contains("pg_prepared_xacts"));
    }

    @Test
    void recoverReturnsEmptyForContinuationScanFlags() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        Xid[] recovered = xa.recover(XAResource.TMENDRSCAN);

        assertEquals(0, recovered.length);
        assertTrue(fake.executed.isEmpty(), "a non-start scan must not query the server");
    }

    @Test
    void isSameRmComparesUnderlyingConnection() {
        FakeConnection fake = new FakeConnection();
        Connection conn = fake.proxy();
        PgXAResource a = new PgXAResource(conn);
        PgXAResource b = new PgXAResource(conn);
        PgXAResource other = new PgXAResource(new FakeConnection().proxy());

        assertTrue(a.isSameRM(b));
        assertFalse(a.isSameRM(other));
    }

    @Test
    void transactionTimeoutClampsNegativeToZero() {
        PgXAResource xa = new PgXAResource(new FakeConnection().proxy());

        assertTrue(xa.setTransactionTimeout(30));
        assertEquals(30, xa.getTransactionTimeout());

        assertTrue(xa.setTransactionTimeout(-5));
        assertEquals(0, xa.getTransactionTimeout());
    }

    @Test
    void startRejectsSecondBranchWhileActive() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        XAException ex = assertThrows(XAException.class, () -> xa.start(OTHER_XID, XAResource.TMNOFLAGS));
        assertEquals(XAException.XAER_PROTO, ex.errorCode);
    }

    @Test
    void prepareRejectsMismatchedXid() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        XAException ex = assertThrows(XAException.class, () -> xa.prepare(OTHER_XID));
        assertEquals(XAException.XAER_NOTA, ex.errorCode);
        assertTrue(fake.executed.isEmpty(), "a mismatched prepare must not touch the server");
    }

    @Test
    void commitOnePhaseRejectsMismatchedXid() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        XAException ex = assertThrows(XAException.class, () -> xa.commit(OTHER_XID, true));
        assertEquals(XAException.XAER_NOTA, ex.errorCode);
        assertEquals(0, fake.commits, "a mismatched one-phase commit must not commit");
    }

    @Test
    void endRejectsMismatchedXid() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.start(XID, XAResource.TMNOFLAGS);
        XAException ex = assertThrows(XAException.class, () -> xa.end(OTHER_XID, XAResource.TMSUCCESS));
        assertEquals(XAException.XAER_NOTA, ex.errorCode);
    }

    @Test
    void commitTwoPhaseUnknownGidMapsToNota() {
        FakeConnection fake = new FakeConnection();
        fake.commitPreparedFails = true; // server: prepared transaction does not exist (42704)
        PgXAResource xa = new PgXAResource(fake.proxy());

        XAException ex = assertThrows(XAException.class, () -> xa.commit(XID, false));
        assertEquals(XAException.XAER_NOTA, ex.errorCode);
    }

    @Test
    void recoverFiltersByCurrentDatabase() throws Exception {
        FakeConnection fake = new FakeConnection();
        PgXAResource xa = new PgXAResource(fake.proxy());

        xa.recover(XAResource.TMSTARTRSCAN);

        assertTrue(fake.executed.get(0).contains("current_database()"), "recover must scope to the current database");
    }

    private static String gidOf(String sql) {
        return sql.substring(sql.indexOf('\'') + 1, sql.lastIndexOf('\''));
    }

    /** A test {@link Xid}; the records expose their bytes directly (tests do not mutate them). */
    private record TestXid(int formatId, byte[] gtrid, byte[] bqual) implements Xid {
        @Override
        public int getFormatId() {
            return formatId;
        }

        @Override
        public byte[] getGlobalTransactionId() {
            return gtrid;
        }

        @Override
        public byte[] getBranchQualifier() {
            return bqual;
        }
    }

    /**
     * A recording {@link Connection} that captures executed SQL, autocommit state, and commit/rollback
     * calls, and can replay rows for {@code recover}. Implemented with dynamic proxies so only the few
     * methods the resource actually uses need handling.
     */
    private static final class FakeConnection implements InvocationHandler {
        final List<String> executed = new ArrayList<>();
        boolean autoCommit = true;
        int commits;
        int rollbacks;
        boolean rollbackPreparedFails;
        boolean commitPreparedFails;
        List<String> recoverRows = List.of();

        Connection proxy() {
            return (Connection)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "setAutoCommit" -> {
                    autoCommit = (boolean) args[0];
                    return null;
                }
                case "getAutoCommit" -> {
                    return autoCommit;
                }
                case "commit" -> {
                    commits++;
                    return null;
                }
                case "rollback" -> {
                    rollbacks++;
                    return null;
                }
                case "createStatement" -> {
                    return statementProxy();
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "toString" -> {
                    return "FakeConnection";
                }
                default -> {
                    return defaultValue(method.getReturnType());
                }
            }
        }

        private Statement statementProxy() {
            InvocationHandler handler = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "execute" -> {
                        String sql = (String) args[0];
                        if (rollbackPreparedFails && sql.startsWith("ROLLBACK PREPARED")) {
                            throw new SQLException("transaction is not prepared", "42704");
                        }
                        if (commitPreparedFails && sql.startsWith("COMMIT PREPARED")) {
                            throw new SQLException("prepared transaction with identifier ... does not exist", "42704");
                        }
                        executed.add(sql);
                        return true;
                    }
                    case "executeQuery" -> {
                        executed.add((String) args[0]);
                        return resultSetProxy();
                    }
                    case "hashCode" -> {
                        return System.identityHashCode(proxy);
                    }
                    case "equals" -> {
                        return proxy == args[0];
                    }
                    default -> {
                        return defaultValue(method.getReturnType());
                    }
                }
            };
            return (Statement)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Statement.class}, handler);
        }

        private ResultSet resultSetProxy() {
            int[] cursor = {-1};
            InvocationHandler handler = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next" -> {
                        cursor[0]++;
                        return cursor[0] < recoverRows.size();
                    }
                    case "getString" -> {
                        return recoverRows.get(cursor[0]);
                    }
                    case "hashCode" -> {
                        return System.identityHashCode(proxy);
                    }
                    case "equals" -> {
                        return proxy == args[0];
                    }
                    default -> {
                        return defaultValue(method.getReturnType());
                    }
                }
            };
            return (ResultSet)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == void.class) {
                return null;
            }
            return 0;
        }
    }
}
