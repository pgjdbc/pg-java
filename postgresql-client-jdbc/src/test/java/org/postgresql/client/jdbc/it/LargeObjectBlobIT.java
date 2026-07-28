package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Blob}/{@code Clob} over an {@code oid} column, which is how PostgreSQL stores a value out
 * of line and how ported pgjdbc applications have always stored one: the column holds a large
 * object's identity, not its bytes.
 *
 * <p>Everything here runs with autocommit off. A large object handle is only valid inside a
 * transaction, which is the server's rule, not the driver's.
 */
class LargeObjectBlobIT extends AbstractJdbcPostgresIT {

    private static final byte[] CONTENT =
            "the quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);

    /** Creates a large object holding {@code data} and returns its OID. */
    private static long store(Connection con, byte[] data) throws SQLException {
        long oid;
        try (Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT lo_create(0)")) {
            assertTrue(rs.next());
            oid = rs.getLong(1);
        }
        try (PreparedStatement ps = con.prepareStatement(storeSql())) {
            ps.setLong(1, oid);
            ps.setBytes(2, data);
            ps.execute();
        }
        return oid;
    }

    /**
     * Fills a large object in one statement. {@code lo_put} arrived in 9.4; on older servers write
     * through a server-side descriptor instead ({@code INV_WRITE} is 0x20000, and the descriptor
     * closes with the transaction). What is under test is the driver's Blob/Clob handling, not the
     * server function used to seed the object, so the older servers keep the full coverage.
     */
    private static String storeSql() throws SQLException {
        return serverVersionNum() >= 904 ? "SELECT lo_put(?, 0, ?)" : "SELECT lowrite(lo_open(?, 131072), ?)";
    }

    /** Reads a large object back whole. {@code lo_get} is 9.4+ too; {@code INV_READ} is 0x40000. */
    private static String readSql() throws SQLException {
        return serverVersionNum() >= 904 ? "SELECT lo_get(?)" : "SELECT loread(lo_open(?, 262144), 1024)";
    }

    private static Connection transactional() throws SQLException {
        Connection con = connect();
        con.setAutoCommit(false);
        return con;
    }

    @Test
    void anOidColumnYieldsALargeObjectBackedBlob() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                Blob blob = rs.getBlob(1);

                assertEquals(CONTENT.length, blob.length());
                assertArrayEquals(CONTENT, blob.getBytes(1, CONTENT.length));
                // A window in the middle, 1-based like every other JDBC position.
                assertArrayEquals("quick".getBytes(StandardCharsets.UTF_8), blob.getBytes(5, 5));
            }
            con.rollback();
        }
    }

    /** The bytes arrive in chunks, so a stream that stops early or mis-counts shows up here. */
    @Test
    void theBinaryStreamReadsTheWholeObject() throws SQLException, java.io.IOException {
        byte[] large = new byte[40_000];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) (i % 251);
        }
        try (Connection con = transactional()) {
            long oid = store(con, large);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                try (InputStream in = rs.getBlob(1).getBinaryStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    in.transferTo(out);
                    assertArrayEquals(large, out.toByteArray());
                }
            }
            con.rollback();
        }
    }

    @Test
    void writingThroughTheBlobChangesTheStoredObject() throws SQLException, java.io.IOException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                Blob blob = rs.getBlob(1);
                blob.setBytes(5, "slow!".getBytes(StandardCharsets.UTF_8));
                try (OutputStream out = blob.setBinaryStream(blob.length() + 1)) {
                    out.write("!!".getBytes(StandardCharsets.UTF_8));
                }
            }
            try (PreparedStatement ps = con.prepareStatement(readSql())) {
                ps.setLong(1, oid);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(
                            "the slow! brown fox jumps over the lazy dog!!",
                            new String(rs.getBytes(1), StandardCharsets.UTF_8));
                }
            }
            con.rollback();
        }
    }

    @Test
    void truncateShortensTheObject() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                Blob blob = rs.getBlob(1);
                blob.truncate(3);
                assertEquals(3, blob.length());
                assertArrayEquals("the".getBytes(StandardCharsets.UTF_8), blob.getBytes(1, 10));
            }
            con.rollback();
        }
    }

    @Test
    void positionFindsAPattern() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                Blob blob = rs.getBlob(1);
                assertEquals(5, blob.position("quick".getBytes(StandardCharsets.UTF_8), 1));
                assertEquals(-1, blob.position("zebra".getBytes(StandardCharsets.UTF_8), 1));
            }
            con.rollback();
        }
    }

    /**
     * Binding the blob must write the object's identity, not a copy of its bytes: an oid column
     * would reject the bytes outright, and the point of a large object is that it is referenced.
     */
    @Test
    void bindingABlobStoresItsOid() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TEMP TABLE lo_holder (id int, data oid)");
            }
            Blob blob;
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                blob = rs.getBlob(1);
            }
            try (PreparedStatement ps = con.prepareStatement("INSERT INTO lo_holder VALUES (1, ?)")) {
                ps.setBlob(1, blob);
                assertEquals(1, ps.executeUpdate());
            }
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT data FROM lo_holder")) {
                assertTrue(rs.next());
                assertEquals(oid, rs.getLong(1));
                assertArrayEquals(CONTENT, rs.getBlob(1).getBytes(1, CONTENT.length));
            }
            con.rollback();
        }
    }

    @Test
    void anOidColumnYieldsALargeObjectBackedClob() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, "hello clob".getBytes(StandardCharsets.UTF_8));
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                Clob clob = rs.getClob(1);
                assertEquals(10, clob.length());
                assertEquals("hello", clob.getSubString(1, 5));
                assertEquals(7, clob.position("clob", 1));
            }
            con.rollback();
        }
    }

    /** A bytea column carries the value itself, so it keeps yielding the in-memory form. */
    @Test
    void aByteaColumnIsStillInMemory() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT 'abc'::bytea, 'xyz'::text")) {
            assertTrue(rs.next());
            assertArrayEquals(
                    "abc".getBytes(StandardCharsets.UTF_8), rs.getBlob(1).getBytes(1, 3));
            assertEquals("xyz", rs.getClob(2).getSubString(1, 3));
        }
    }

    @Test
    void aNullOidColumnHasNoBlob() throws SQLException {
        try (Connection con = transactional();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT NULL::oid")) {
            assertTrue(rs.next());
            assertNull(rs.getBlob(1));
            assertNull(rs.getClob(1));
            con.rollback();
        }
    }

    @Test
    void theBlobIsLargeObjectBacked() throws SQLException {
        try (Connection con = transactional()) {
            long oid = store(con, CONTENT);
            try (Statement stmt = con.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT " + oid + "::oid")) {
                assertTrue(rs.next());
                assertInstanceOf(java.sql.Blob.class, rs.getBlob(1));
                assertEquals(CONTENT.length, rs.getBlob(1).length());
            }
            con.rollback();
        }
    }
}
