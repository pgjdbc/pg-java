package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.sql.Connection;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.largeobject.LargeObject;
import org.postgresql.largeobject.LargeObjectManager;

/**
 * Verifies the large-object {@link InputStream} supports mark/reset and skip (via object seek), mirroring
 * pgjdbc's BlobTest.markResetStream / skip cases.
 */
class LargeObjectStreamIT extends AbstractCompatPostgresIT {

    private long writeObject(Connection con, byte[] data) throws Exception {
        LargeObjectManager lom = con.unwrap(PGConnection.class).getLargeObjectAPI();
        long oid = lom.createLO(LargeObjectManager.READWRITE);
        LargeObject lo = lom.open(oid, LargeObjectManager.WRITE);
        lo.write(data);
        lo.close();
        return oid;
    }

    @Test
    void markAndResetRewindTheStream() throws Exception {
        Connection con = connect();
        con.setAutoCommit(false);
        try {
            long oid = writeObject(con, "<?xml".getBytes("US-ASCII"));
            LargeObject lo = con.unwrap(PGConnection.class).getLargeObjectAPI().open(oid);
            InputStream in = lo.getInputStream();
            assertEquals('<', in.read());
            in.mark(4);
            assertEquals('?', in.read());
            assertEquals('x', in.read());
            in.reset();
            assertEquals('?', in.read());
            assertEquals('x', in.read());
            assertEquals('m', in.read());
            assertEquals('l', in.read());
            assertEquals(-1, in.read());
        } finally {
            con.rollback();
            con.close();
        }
    }

    @Test
    void skipAdvancesTheStream() throws Exception {
        Connection con = connect();
        con.setAutoCommit(false);
        try {
            long oid = writeObject(con, "0123456789".getBytes("US-ASCII"));
            LargeObject lo = con.unwrap(PGConnection.class).getLargeObjectAPI().open(oid);
            InputStream in = lo.getInputStream();
            assertEquals('0', in.read());
            assertEquals(4, in.skip(4));
            assertEquals('5', in.read());
            // skipping past the end returns only what is available
            assertEquals(4, in.skip(100));
            assertEquals(-1, in.read());
        } finally {
            con.rollback();
            con.close();
        }
    }
}
