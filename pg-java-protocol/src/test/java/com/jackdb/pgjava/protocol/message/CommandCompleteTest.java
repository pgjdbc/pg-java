package com.jackdb.pgjava.protocol.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import org.junit.jupiter.api.Test;

class CommandCompleteTest {

    private static CommandComplete tag(String tag) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString(tag);
        return CommandComplete.decode(new PgReadBuffer(buf.toByteArray()));
    }

    @Test
    void parsesSelectCount() {
        CommandComplete cc = tag("SELECT 5");
        assertEquals("SELECT", cc.command());
        assertEquals(5, cc.affectedRows());
        assertTrue(cc.hasAffectedRows());
        assertEquals(-1, cc.insertOid());
    }

    @Test
    void parsesInsertWithOid() {
        CommandComplete cc = tag("INSERT 0 3");
        assertEquals("INSERT", cc.command());
        assertEquals(3, cc.affectedRows());
        assertEquals(0, cc.insertOid());
    }

    @Test
    void parsesUpdateAndDelete() {
        assertEquals(2, tag("UPDATE 2").affectedRows());
        assertEquals("UPDATE", tag("UPDATE 2").command());
        assertEquals(1, tag("DELETE 1").affectedRows());
        assertEquals(4, tag("MERGE 4").affectedRows());
    }

    @Test
    void handlesTagsWithoutCount() {
        CommandComplete create = tag("CREATE TABLE");
        assertEquals("CREATE TABLE", create.command());
        assertFalse(create.hasAffectedRows());
        assertEquals(-1, create.affectedRows());

        CommandComplete begin = tag("BEGIN");
        assertEquals("BEGIN", begin.command());
        assertFalse(begin.hasAffectedRows());
    }

    @Test
    void preservesRawTag() {
        assertEquals("INSERT 0 3", tag("INSERT 0 3").tag());
    }

    @Test
    void reusesParsedTagAcrossAccessors() {
        // N5.7 P11: the tag is parsed once at construction; every accessor reads the memoized result,
        // so repeated and mixed reads stay consistent.
        CommandComplete cc = tag("INSERT 0 3");
        for (int i = 0; i < 3; i++) {
            assertEquals("INSERT", cc.command());
            assertEquals(3, cc.affectedRows());
            assertTrue(cc.hasAffectedRows());
            assertEquals(0, cc.insertOid());
            assertEquals("INSERT 0 3", cc.tag());
        }
        assertEquals("CommandComplete[tag=INSERT 0 3]", cc.toString());
    }

    @Test
    void commonSingleRowTagsParseLikeTheGeneralPath() {
        // N5.7 P11 fast path: the shared preallocated Parsed for the common completions must yield
        // exactly what the general parser produces for the same tag.
        CommandComplete insert = tag("INSERT 0 1");
        assertEquals("INSERT", insert.command());
        assertEquals(1, insert.affectedRows());
        assertEquals(0, insert.insertOid());

        CommandComplete update = tag("UPDATE 1");
        assertEquals("UPDATE", update.command());
        assertEquals(1, update.affectedRows());
        assertEquals(-1, update.insertOid());

        CommandComplete delete = tag("DELETE 1");
        assertEquals("DELETE", delete.command());
        assertEquals(1, delete.affectedRows());

        CommandComplete select = tag("SELECT 1");
        assertEquals("SELECT", select.command());
        assertEquals(1, select.affectedRows());
        assertTrue(select.hasAffectedRows());
        assertEquals(-1, select.insertOid());
    }

    @Test
    void largeRowCountUsesLong() {
        long big = 5_000_000_000L; // exceeds Integer.MAX_VALUE
        CommandComplete cc = tag("DELETE " + big);
        assertEquals(big, cc.affectedRows());
    }

    @Test
    void emptyQueryAndPortalSuspendedAreSingletons() {
        assertEquals(new EmptyQueryResponse(), EmptyQueryResponse.decode());
        assertEquals(new PortalSuspended(), PortalSuspended.decode());
    }
}
