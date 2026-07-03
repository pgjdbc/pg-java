package org.postgresql.largeobject;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgLargeObject;
import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.util.PSQLException;

/**
 * pgjdbc-compatible handle to an open large object (N4.3), wrapping the core {@link PgLargeObject}.
 * Valid only within the transaction that opened it; {@link #close()} releases the descriptor.
 */
public class LargeObject implements AutoCloseable {

    /** Seek relative to the start of the object. */
    public static final int SEEK_SET = 0;

    /** Seek relative to the current position. */
    public static final int SEEK_CUR = 1;

    /** Seek relative to the end of the object. */
    public static final int SEEK_END = 2;

    private final PgLargeObject lo;
    private final long oid;

    LargeObject(PgLargeObject lo, long oid) {
        this.lo = lo;
        this.oid = oid;
    }

    /** The OID of this large object. */
    public long getLongOID() {
        return oid;
    }

    /** Reads up to {@code len} bytes from the current position. */
    public byte[] read(int len) throws SQLException {
        try {
            return lo.read(len);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Reads up to {@code len} bytes into {@code buf} at {@code off}; returns the count read. */
    public int read(byte[] buf, int off, int len) throws SQLException {
        byte[] data = read(len);
        System.arraycopy(data, 0, buf, off, data.length);
        return data.length;
    }

    /** Writes all of {@code buf} at the current position. */
    public void write(byte[] buf) throws SQLException {
        try {
            lo.write(buf);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Writes {@code len} bytes of {@code buf} starting at {@code off}. */
    public void write(byte[] buf, int off, int len) throws SQLException {
        write(Arrays.copyOfRange(buf, off, off + len));
    }

    /** Seeks to {@code pos} relative to {@code ref} ({@link #SEEK_SET}/{@link #SEEK_CUR}/{@link #SEEK_END}). */
    public void seek(int pos, int ref) throws SQLException {
        try {
            lo.seek(pos, ref);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Seeks to absolute position {@code pos}. */
    public void seek(int pos) throws SQLException {
        seek(pos, SEEK_SET);
    }

    /** The current read/write position. */
    public int tell() throws SQLException {
        try {
            return lo.tell();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Seeks to {@code pos} relative to {@code ref} via {@code lo_lseek64}, exact past 2 GB. */
    public void seek64(long pos, int ref) throws SQLException {
        try {
            lo.seek64(pos, ref);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** The current read/write position via {@code lo_tell64}, exact past 2 GB. */
    public long tell64() throws SQLException {
        try {
            return lo.tell64();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /**
     * The size of the object in bytes (seeks to the end and restores the position). Overflows past
     * 2 GB; use {@link #size64()} there.
     */
    public int size() throws SQLException {
        int current = tell();
        seek(0, SEEK_END);
        int length = tell();
        seek(current, SEEK_SET);
        return length;
    }

    /** The size of the object in bytes as a long, exact past 2 GB. */
    public long size64() throws SQLException {
        long current = tell64();
        seek64(0, SEEK_END);
        long length = tell64();
        seek64(current, SEEK_SET);
        return length;
    }

    @Override
    public void close() throws SQLException {
        try {
            lo.close();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }
}
