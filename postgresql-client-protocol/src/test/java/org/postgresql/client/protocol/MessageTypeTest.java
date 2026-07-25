package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MessageTypeTest {

    @Test
    void frontendTags() {
        assertEquals((byte) 'Q', MessageType.Frontend.QUERY);
        assertEquals((byte) 'P', MessageType.Frontend.PARSE);
        assertEquals((byte) 'B', MessageType.Frontend.BIND);
        assertEquals((byte) 'p', MessageType.Frontend.PASSWORD);
        assertEquals((byte) 'X', MessageType.Frontend.TERMINATE);
    }

    @Test
    void backendTags() {
        assertEquals((byte) 'R', MessageType.Backend.AUTHENTICATION);
        assertEquals((byte) 'Z', MessageType.Backend.READY_FOR_QUERY);
        assertEquals((byte) 'T', MessageType.Backend.ROW_DESCRIPTION);
        assertEquals((byte) 'D', MessageType.Backend.DATA_ROW);
        assertEquals((byte) 'C', MessageType.Backend.COMMAND_COMPLETE);
        assertEquals((byte) 'E', MessageType.Backend.ERROR_RESPONSE);
        assertEquals((byte) 'K', MessageType.Backend.BACKEND_KEY_DATA);
    }

    @Test
    void sameByteDiffersByDirection() {
        // 'D' is Describe from the frontend but DataRow from the backend.
        assertEquals(MessageType.Frontend.DESCRIBE, MessageType.Backend.DATA_ROW);
        // 'C' is Close from the frontend but CommandComplete from the backend.
        assertEquals(MessageType.Frontend.CLOSE, MessageType.Backend.COMMAND_COMPLETE);
        // 'E' is Execute from the frontend but ErrorResponse from the backend.
        assertEquals(MessageType.Frontend.EXECUTE, MessageType.Backend.ERROR_RESPONSE);
    }
}
