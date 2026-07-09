package org.postgresql.copy;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import org.postgresql.util.ByteStreamWriter;
import org.postgresql.util.PSQLException;

/**
 * pgjdbc-compatible bulk-copy API (N4.3), a shim over the core COPY streams
 * ({@link CoreConnection#copyIn(String)} / {@link CoreConnection#copyOut(String)}). Obtain one from a
 * connection via {@code conn.unwrap(org.postgresql.PGConnection.class).getCopyAPI()} or by
 * construction.
 */
public class CopyManager {

    // Shared with the PGCopy*Stream views in this package.
    static final int DEFAULT_BUFFER_SIZE = 65536;

    private final CoreConnection core;

    // Reused across copyIn(sql, InputStream, ...) calls on this manager so a caller running many bulk
    // copies does not allocate a fresh transfer buffer each time (task 16). COPY operations on a
    // connection are serial (the connection is busy for the whole copy), so sharing the field is safe.
    private byte[] transferBuffer;

    /** Builds a manager over the pg-java core connection unwrapped from {@code connection}. */
    public CopyManager(Connection connection) throws SQLException {
        this(connection.unwrap(CoreConnection.class));
    }

    CopyManager(CoreConnection core) {
        this.core = Objects.requireNonNull(core, "core");
    }

    /** Starts a {@code COPY ... FROM STDIN} and returns a handle for streaming rows in. */
    public CopyIn copyIn(String sql) throws SQLException {
        try {
            return new CopyInImpl(core.copyIn(sql));
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Copies all of {@code from} (encoded as UTF-8, the pg-java client encoding) into a copy. */
    public long copyIn(String sql, Reader from) throws SQLException, IOException {
        return copyIn(sql, from, DEFAULT_BUFFER_SIZE);
    }

    /** Copies {@code from} into a {@code COPY ... FROM STDIN} using {@code bufferSize} char chunks. */
    public long copyIn(String sql, Reader from, int bufferSize) throws SQLException, IOException {
        CopyIn op = copyIn(sql);
        char[] chars = new char[bufferSize];
        try {
            int read;
            while ((read = from.read(chars)) >= 0) {
                if (read > 0) {
                    byte[] bytes = new String(chars, 0, read).getBytes(StandardCharsets.UTF_8);
                    op.writeToCopy(bytes, 0, bytes.length);
                }
            }
            return op.endCopy();
        } catch (IOException e) {
            op.cancelCopy();
            throw e;
        }
    }

    /** Copies all of {@code from} into the target of a {@code COPY ... FROM STDIN}; returns rows. */
    public long copyIn(String sql, InputStream from) throws SQLException, IOException {
        return copyIn(sql, from, DEFAULT_BUFFER_SIZE);
    }

    /** Copies {@code from} into a {@code COPY ... FROM STDIN} using {@code bufferSize} chunks. */
    public long copyIn(String sql, InputStream from, int bufferSize) throws SQLException, IOException {
        CopyIn op = copyIn(sql);
        byte[] buffer = transferBuffer;
        if (buffer == null || buffer.length != bufferSize) {
            buffer = new byte[bufferSize];
            transferBuffer = buffer;
        }
        try {
            int read;
            while ((read = from.read(buffer)) >= 0) {
                if (read > 0) {
                    op.writeToCopy(buffer, 0, read);
                }
            }
            return op.endCopy();
        } catch (IOException e) {
            op.cancelCopy();
            throw e;
        }
    }

    /** Copies the bytes produced by {@code from} into a {@code COPY ... FROM STDIN}; returns rows. */
    public long copyIn(String sql, ByteStreamWriter from) throws SQLException {
        CopyIn op = copyIn(sql);
        try {
            op.writeToCopy(from);
            return op.endCopy();
        } catch (SQLException e) {
            op.cancelCopy();
            throw e;
        }
    }

    /** Starts a {@code COPY ... TO STDOUT} and returns a handle for streaming rows out. */
    public CopyOut copyOut(String sql) throws SQLException {
        try {
            return new CopyOutImpl(core.copyOut(sql));
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Writes all of a {@code COPY ... TO STDOUT} to {@code to}; returns the row count. */
    public long copyOut(String sql, OutputStream to) throws SQLException, IOException {
        CopyOut op = copyOut(sql);
        byte[] chunk;
        while ((chunk = op.readFromCopy()) != null) {
            to.write(chunk);
        }
        return op.getHandledRowCount();
    }

    /** Writes a {@code COPY ... TO STDOUT} to {@code to}, decoding as UTF-8; returns the row count. */
    public long copyOut(String sql, Writer to) throws SQLException, IOException {
        CopyOut op = copyOut(sql);
        byte[] chunk;
        while ((chunk = op.readFromCopy()) != null) {
            // COPY text chunks are whole rows, so a chunk never splits a multi-byte sequence.
            to.write(new String(chunk, StandardCharsets.UTF_8));
        }
        return op.getHandledRowCount();
    }
}
