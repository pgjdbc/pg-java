package org.postgresql.client.protocol;

/**
 * The single-byte message type tags of the PostgreSQL protocol.
 *
 * <p>Frontend and backend tags are namespaced separately because the same byte
 * can mean different things by direction (for example {@code 'D'} is Describe from
 * the frontend but DataRow from the backend, and {@code 'C'} is Close versus
 * CommandComplete). Startup-phase frontend messages (StartupMessage, SSLRequest,
 * CancelRequest, GSSENCRequest) have no type byte and are framed by length alone.
 */
public final class MessageType {

    private MessageType() {}

    /** Frontend (client to server) message type tags. */
    public static final class Frontend {

        private Frontend() {}

        public static final byte BIND = 'B';
        public static final byte CLOSE = 'C';
        public static final byte COPY_DATA = 'd';
        public static final byte COPY_DONE = 'c';
        public static final byte COPY_FAIL = 'f';
        public static final byte DESCRIBE = 'D';
        public static final byte EXECUTE = 'E';
        public static final byte FLUSH = 'H';
        public static final byte FUNCTION_CALL = 'F';
        public static final byte PARSE = 'P';

        /** Password, SASLInitialResponse, and SASLResponse all share the tag 'p'. */
        public static final byte PASSWORD = 'p';

        public static final byte QUERY = 'Q';
        public static final byte SYNC = 'S';
        public static final byte TERMINATE = 'X';
    }

    /** Backend (server to client) message type tags. */
    public static final class Backend {

        private Backend() {}

        /** Authentication request family; the subtype is the following int32. */
        public static final byte AUTHENTICATION = 'R';

        public static final byte BACKEND_KEY_DATA = 'K';
        public static final byte BIND_COMPLETE = '2';
        public static final byte CLOSE_COMPLETE = '3';
        public static final byte COMMAND_COMPLETE = 'C';
        public static final byte COPY_DATA = 'd';
        public static final byte COPY_DONE = 'c';
        public static final byte COPY_IN_RESPONSE = 'G';
        public static final byte COPY_OUT_RESPONSE = 'H';
        public static final byte COPY_BOTH_RESPONSE = 'W';
        public static final byte DATA_ROW = 'D';
        public static final byte EMPTY_QUERY_RESPONSE = 'I';
        public static final byte ERROR_RESPONSE = 'E';
        public static final byte FUNCTION_CALL_RESPONSE = 'V';
        public static final byte NEGOTIATE_PROTOCOL_VERSION = 'v';
        public static final byte NO_DATA = 'n';
        public static final byte NOTICE_RESPONSE = 'N';
        public static final byte NOTIFICATION_RESPONSE = 'A';
        public static final byte PARAMETER_DESCRIPTION = 't';
        public static final byte PARAMETER_STATUS = 'S';
        public static final byte PARSE_COMPLETE = '1';
        public static final byte PORTAL_SUSPENDED = 's';
        public static final byte READY_FOR_QUERY = 'Z';
        public static final byte ROW_DESCRIPTION = 'T';
    }
}
