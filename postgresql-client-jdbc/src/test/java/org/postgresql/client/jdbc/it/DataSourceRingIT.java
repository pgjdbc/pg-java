package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.ConnectionEvent;
import javax.sql.ConnectionEventListener;
import javax.sql.DataSource;
import javax.sql.PooledConnection;
import javax.sql.XAConnection;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.client.jdbc.PgConnectionPoolDataSource;
import org.postgresql.client.jdbc.PgSimpleDataSource;
import org.postgresql.client.jdbc.PgXADataSource;

/**
 * The DataSource ring end to end against a real server (N1.18): {@link PgSimpleDataSource} as a
 * connection factory, {@link PgConnectionPoolDataSource}/{@code PgPooledConnection} as the SPI an
 * external pool builds on (logical handles, connection events), and {@link PgXADataSource} with a
 * one-phase XA round-trip. Two-phase commit needs {@code max_prepared_transactions > 0}, which the
 * stock container does not set; the SQL mapping for that path is covered by {@code PgXAResourceTest}.
 */
class DataSourceRingIT extends AbstractJdbcPostgresIT {

    private static final String XA_TABLE = "dsring_xa_one_phase";

    @BeforeAll
    static void createTables() throws SQLException {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("drop table if exists " + XA_TABLE);
            st.execute("create table " + XA_TABLE + " (id int primary key, note text)");
        }
    }

    @AfterAll
    static void dropTables() throws SQLException {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("drop table if exists " + XA_TABLE);
        }
    }

    /** A simple data source configured through the discrete bean setters (no URL). */
    private static PgSimpleDataSource simpleDataSourceViaSetters() {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        ds.setServerName(pgHost());
        ds.setPortNumber(pgPort());
        ds.setDatabaseName(pgDatabase());
        ds.setUser(pgUser());
        ds.setPassword(pgPassword());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");
        return ds;
    }

    private static void assertSelectOne(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("select 1")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
            assertFalse(rs.next());
        }
    }

    // -- PgSimpleDataSource. --

    @Test
    void simpleDataSourceConnectsViaDiscreteSetters() throws SQLException {
        PgSimpleDataSource ds = simpleDataSourceViaSetters();
        ds.setLoginTimeout(30); // exercise the loginTimeout/connect_timeout mapping on a real connect

        Connection conn = ds.getConnection();
        try {
            assertTrue(conn.getAutoCommit(), "a fresh DataSource connection must default to autocommit");
            assertSelectOne(conn);
        } finally {
            conn.close();
        }
        assertTrue(conn.isClosed());
    }

    @Test
    void simpleDataSourceConnectsViaUrlAndExplicitCredentials() throws SQLException {
        PgSimpleDataSource ds = new PgSimpleDataSource();
        ds.setUrl(jdbcUrl());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        try (Connection conn = ds.getConnection(pgUser(), pgPassword())) {
            assertTrue(conn.getAutoCommit());
            assertSelectOne(conn);
        }
    }

    @Test
    void simpleDataSourceExplicitCredentialsOverrideBeanCredentials() throws SQLException {
        PgSimpleDataSource ds = simpleDataSourceViaSetters();
        ds.setUser("dsring_no_such_user");
        ds.setPassword("dsring_wrong");

        // The per-call credentials must win over the bean-level ones.
        try (Connection conn = ds.getConnection(pgUser(), pgPassword())) {
            assertSelectOne(conn);
        }
    }

    // -- PgConnectionPoolDataSource / PgPooledConnection. --

    @Test
    void pooledConnectionServesLogicalHandlesAndFiresClosedEvents() throws SQLException {
        PgConnectionPoolDataSource ds = new PgConnectionPoolDataSource();
        ds.setUrl(jdbcUrl());
        ds.setUser(pgUser());
        ds.setPassword(pgPassword());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        PooledConnection pooled = ds.getPooledConnection();
        RecordingListener listener = new RecordingListener();
        pooled.addConnectionEventListener(listener);
        try {
            Connection first = pooled.getConnection();
            assertSelectOne(first);
            assertFalse(first.isClosed());

            first.close();
            assertTrue(first.isClosed());
            assertEquals(1, listener.closed.size(), "closing the logical handle must fire connectionClosed");
            assertSame(pooled, listener.closed.get(0).getSource(), "the event source is the PooledConnection");
            assertTrue(listener.errors.isEmpty());

            // Closing an already-closed handle must not fire a second event.
            first.close();
            assertEquals(1, listener.closed.size());

            // The physical connection survives the logical close: a second handle works.
            Connection second = pooled.getConnection();
            assertSelectOne(second);
            second.close();
            assertEquals(2, listener.closed.size());
        } finally {
            pooled.close();
        }

        // PooledConnection.close() really closes: no further handles are available.
        assertThrows(SQLException.class, pooled::getConnection);
    }

    @Test
    void pooledConnectionGetPooledConnectionWithCredentials() throws SQLException {
        PgConnectionPoolDataSource ds = new PgConnectionPoolDataSource();
        ds.setUrl(jdbcUrl());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        PooledConnection pooled = ds.getPooledConnection(pgUser(), pgPassword());
        try {
            try (Connection conn = pooled.getConnection()) {
                assertSelectOne(conn);
            }
        } finally {
            pooled.close();
        }
    }

    // -- PgXADataSource. --

    @Test
    void xaConnectionConnectsAndExposesAnXAResource() throws SQLException {
        PgXADataSource ds = new PgXADataSource();
        ds.setUrl(jdbcUrl());
        ds.setUser(pgUser());
        ds.setPassword(pgPassword());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        XAConnection xaConnection = ds.getXAConnection();
        try {
            assertNotNull(xaConnection.getXAResource());
            try (Connection conn = xaConnection.getConnection()) {
                assertTrue(conn.getAutoCommit());
                assertSelectOne(conn);
            }
        } finally {
            xaConnection.close();
        }
    }

    @Test
    void xaOnePhaseCommitPersistsTheWrite() throws Exception {
        PgXADataSource ds = new PgXADataSource();
        ds.setUrl(jdbcUrl());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        XAConnection xaConnection = ds.getXAConnection(pgUser(), pgPassword());
        try {
            XAResource xa = xaConnection.getXAResource();
            Connection conn = xaConnection.getConnection();
            Xid xid = new TestXid(0x4a11, new byte[] {1, 2, 3}, new byte[] {4});

            xa.start(xid, XAResource.TMNOFLAGS);
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("insert into " + XA_TABLE + " (id, note) values (1, 'one-phase')");
            }
            xa.end(xid, XAResource.TMSUCCESS);
            xa.commit(xid, true);

            assertTrue(conn.getAutoCommit(), "autocommit must be restored after the one-phase commit");
            conn.close();
        } finally {
            xaConnection.close();
        }

        // The row is visible from a completely separate connection.
        try (Connection verify = connect();
                Statement st = verify.createStatement();
                ResultSet rs = st.executeQuery("select note from " + XA_TABLE + " where id = 1")) {
            assertTrue(rs.next(), "the one-phase committed row must be durable");
            assertEquals("one-phase", rs.getString(1));
        }
    }

    @Test
    void xaRollbackOfUnpreparedBranchDiscardsTheWrite() throws Exception {
        PgXADataSource ds = new PgXADataSource();
        ds.setUrl(jdbcUrl());
        ds.setUser(pgUser());
        ds.setPassword(pgPassword());
        ds.setProperty("sslmode", "disable");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");

        XAConnection xaConnection = ds.getXAConnection();
        try {
            XAResource xa = xaConnection.getXAResource();
            Connection conn = xaConnection.getConnection();
            Xid xid = new TestXid(0x4a12, new byte[] {9, 9}, new byte[] {1});

            xa.start(xid, XAResource.TMNOFLAGS);
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("insert into " + XA_TABLE + " (id, note) values (2, 'rolled-back')");
            }
            xa.end(xid, XAResource.TMFAIL);
            xa.rollback(xid);

            assertTrue(conn.getAutoCommit(), "autocommit must be restored after the rollback");
            conn.close();
        } finally {
            xaConnection.close();
        }

        try (Connection verify = connect();
                Statement st = verify.createStatement();
                ResultSet rs = st.executeQuery("select count(*) from " + XA_TABLE + " where id = 2")) {
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1), "the rolled-back row must not be visible");
        }
    }

    // -- Shared CommonDataSource surface. --

    @Test
    void loginTimeoutRoundTripsOnEveryDataSource() throws SQLException {
        PgSimpleDataSource simple = new PgSimpleDataSource();
        simple.setLoginTimeout(11);
        assertEquals(11, simple.getLoginTimeout());

        PgConnectionPoolDataSource pool = new PgConnectionPoolDataSource();
        pool.setLoginTimeout(12);
        assertEquals(12, pool.getLoginTimeout());

        PgXADataSource xa = new PgXADataSource();
        xa.setLoginTimeout(13);
        assertEquals(13, xa.getLoginTimeout());

        assertThrows(SQLException.class, () -> pool.setLoginTimeout(-1));
        assertThrows(SQLException.class, () -> xa.setLoginTimeout(-1));
    }

    @Test
    void simpleDataSourceUnwrapSanity() throws SQLException {
        // Only DataSource extends java.sql.Wrapper; the pool/XA variants have no unwrap surface.
        PgSimpleDataSource ds = new PgSimpleDataSource();

        assertTrue(ds.isWrapperFor(DataSource.class));
        assertSame(ds, ds.unwrap(DataSource.class));
        assertSame(ds, ds.unwrap(PgSimpleDataSource.class));
        assertFalse(ds.isWrapperFor(javax.sql.XADataSource.class));
        assertThrows(SQLException.class, () -> ds.unwrap(javax.sql.XADataSource.class));
    }

    /** Records connection events so tests can assert exactly what fired. */
    private static final class RecordingListener implements ConnectionEventListener {
        final List<ConnectionEvent> closed = new ArrayList<>();
        final List<ConnectionEvent> errors = new ArrayList<>();

        @Override
        public void connectionClosed(ConnectionEvent event) {
            closed.add(event);
        }

        @Override
        public void connectionErrorOccurred(ConnectionEvent event) {
            errors.add(event);
        }
    }

    /** A minimal {@link Xid} for driving the XAResource directly (no transaction manager). */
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
}
