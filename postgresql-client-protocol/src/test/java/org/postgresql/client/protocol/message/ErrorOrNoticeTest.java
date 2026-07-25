package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class ErrorOrNoticeTest {

    /** Builds an error/notice payload: repeated (code, C-string) then a terminating 0. */
    private static PgReadBuffer payload(Object... codeValuePairs) {
        PgWriteBuffer buf = new PgWriteBuffer();
        for (int i = 0; i < codeValuePairs.length; i += 2) {
            buf.writeByte((char) codeValuePairs[i]);
            buf.writeCString((String) codeValuePairs[i + 1]);
        }
        buf.writeByte(0);
        return new PgReadBuffer(buf.toByteArray());
    }

    @Test
    void decodesAllCommonFields() {
        ErrorOrNotice e = ErrorOrNotice.decode(payload(
                'S', "ERROR",
                'V', "ERROR",
                'C', "23505",
                'M', "duplicate key value violates unique constraint \"users_pkey\"",
                'D', "Key (id)=(1) already exists.",
                'H', "Consider using a different id.",
                'P', "15",
                's', "public",
                't', "users",
                'c', "id",
                'n', "users_pkey",
                'F', "nbtinsert.c",
                'L', "664",
                'R', "_bt_check_unique"));

        assertEquals("ERROR", e.severity());
        assertEquals("ERROR", e.severityNonLocalized());
        assertEquals("23505", e.sqlState());
        assertEquals("duplicate key value violates unique constraint \"users_pkey\"", e.message());
        assertEquals("Key (id)=(1) already exists.", e.detail());
        assertEquals("Consider using a different id.", e.hint());
        assertEquals(15, e.position());
        assertEquals("public", e.schema());
        assertEquals("users", e.table());
        assertEquals("id", e.column());
        assertEquals("users_pkey", e.constraint());
        assertEquals("nbtinsert.c", e.file());
        assertEquals("664", e.line());
        assertEquals("_bt_check_unique", e.routine());
    }

    @Test
    void absentFieldsAreNull() {
        ErrorOrNotice e = ErrorOrNotice.decode(payload('M', "boom"));
        assertEquals("boom", e.message());
        assertNull(e.severity());
        assertNull(e.detail());
        assertNull(e.position());
        assertNull(e.hint());
    }

    @Test
    void preservesUnknownFieldCodes() {
        // 'Z' is not a known field code; it must still be retained.
        ErrorOrNotice e = ErrorOrNotice.decode(payload('M', "msg", 'Z', "future"));
        assertEquals("future", e.field((byte) 'Z'));
        assertEquals(2, e.fields().size());
    }

    @Test
    void unparseablePositionReturnsNull() {
        ErrorOrNotice e = ErrorOrNotice.decode(payload('P', "not-a-number"));
        assertNull(e.position());
        assertEquals("not-a-number", e.field(ErrorOrNotice.POSITION));
    }

    @Test
    void emptyFieldListDecodesToNoFields() {
        ErrorOrNotice e = ErrorOrNotice.decode(payload());
        assertEquals(0, e.fields().size());
    }

    @Test
    void fieldsMapIsUnmodifiable() {
        ErrorOrNotice e = ErrorOrNotice.decode(payload('M', "x"));
        assertThrows(UnsupportedOperationException.class, () -> e.fields().clear());
    }

    @Test
    void missingTerminatorThrowsProtocolException() {
        // A field with no terminating zero byte: readByte underflows past the end.
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('M');
        buf.writeCString("oops");
        // no trailing 0
        PgReadBuffer truncated = new PgReadBuffer(buf.toByteArray());
        assertThrows(ProtocolException.class, () -> ErrorOrNotice.decode(truncated));
    }

    @Test
    void wrappedInErrorAndNoticeResponses() {
        ErrorResponse error = ErrorResponse.decode(payload('C', "42601", 'M', "syntax error"));
        assertEquals("42601", error.fields().sqlState());

        NoticeResponse notice = NoticeResponse.decode(payload('S', "NOTICE", 'M', "table created"));
        assertEquals("NOTICE", notice.fields().severity());
    }
}
