package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * The stream/LOB length handling used by the {@code setBinaryStream}/{@code setCharacterStream}/
 * {@code setBlob}/{@code setClob} setters must reject out-of-range lengths and read exactly the
 * declared number of bytes/characters (N3.7).
 */
class PgPreparedStatementStreamTest {

    @Test
    void checkedLengthRejectsNegativeAndOversized() throws SQLException {
        assertEquals(0, PgPreparedStatement.checkedLength(0));
        assertEquals(Integer.MAX_VALUE, PgPreparedStatement.checkedLength(Integer.MAX_VALUE));
        assertThrows(SQLException.class, () -> PgPreparedStatement.checkedLength(-1));
        assertThrows(SQLException.class, () -> PgPreparedStatement.checkedLength((long) Integer.MAX_VALUE + 1));
    }

    @Test
    void readNReadsExactlyTheRequestedByteCount() throws SQLException {
        byte[] data = {1, 2, 3, 4, 5};
        assertArrayEquals(new byte[] {1, 2, 3}, PgPreparedStatement.readN(new ByteArrayInputStream(data), 3));
    }

    @Test
    void readNRejectsShortStream() {
        byte[] data = {1, 2};
        // A declared length longer than the stream is a caller error, not a silent truncation (F5).
        assertThrows(SQLException.class, () -> PgPreparedStatement.readN(new ByteArrayInputStream(data), 10));
    }

    @Test
    void readNRejectsOversizedByteLength() {
        ByteArrayInputStream in = new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8));
        assertThrows(SQLException.class, () -> PgPreparedStatement.readN(in, (long) Integer.MAX_VALUE + 1));
    }

    @Test
    void readNReadsExactlyTheRequestedCharCount() throws SQLException {
        assertEquals("hel", PgPreparedStatement.readN(new StringReader("hello"), 3));
    }

    @Test
    void readNRejectsShortReader() {
        // A reader that ends before the declared character count is a caller error (F5).
        assertThrows(SQLException.class, () -> PgPreparedStatement.readN(new StringReader("hi"), 10));
    }

    @Test
    void readNRejectsOversizedCharLength() {
        assertThrows(SQLException.class, () -> PgPreparedStatement.readN(new StringReader("x"), -5));
    }
}
