package org.postgresql.util;

import java.io.Serializable;
import org.postgresql.client.core.PgServerMessage;

/**
 * The structured fields of a PostgreSQL {@code ErrorResponse}/{@code NoticeResponse}, re-implemented
 * for compatibility with {@code org.postgresql.util.ServerErrorMessage}. pgjdbc code reaches these
 * via {@code PSQLException.getServerErrorMessage()} and reads individual fields (SQLSTATE, detail,
 * hint, position, constraint, ...).
 *
 * <p>Built from the core {@link PgServerMessage} so every server field is surfaced with fidelity
 * (ADR-0007).
 */
public class ServerErrorMessage implements Serializable {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    private static final int UNKNOWN = 0;

    private final String severity;
    private final String severityNonLocalized;
    private final String sqlState;
    private final String message;
    private final String detail;
    private final String hint;
    private final int position;
    private final int internalPosition;
    private final String internalQuery;
    private final String where;
    private final String schema;
    private final String table;
    private final String column;
    private final String datatype;
    private final String constraint;
    private final String file;
    private final int line;
    private final String routine;

    /** Builds a server-error message from the core message record. */
    public ServerErrorMessage(PgServerMessage server) {
        this.severity = server.severity();
        this.severityNonLocalized = server.severityNonLocalized();
        this.sqlState = server.sqlState();
        this.message = server.message();
        this.detail = server.detail();
        this.hint = server.hint();
        this.position = server.position() == null ? UNKNOWN : server.position();
        this.internalPosition = server.internalPosition() == null ? UNKNOWN : server.internalPosition();
        this.internalQuery = server.internalQuery();
        this.where = server.where();
        this.schema = server.schema();
        this.table = server.table();
        this.column = server.column();
        this.datatype = server.dataTypeName();
        this.constraint = server.constraint();
        this.file = server.file();
        this.line = parseIntOrUnknown(server.line());
        this.routine = server.routine();
    }

    private static int parseIntOrUnknown(String value) {
        if (value == null || value.isEmpty()) {
            return UNKNOWN;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return UNKNOWN;
        }
    }

    public String getSeverity() {
        return severity;
    }

    public String getNonLocalizedSeverity() {
        return severityNonLocalized;
    }

    public String getSQLState() {
        return sqlState;
    }

    public String getMessage() {
        return message;
    }

    public String getDetail() {
        return detail;
    }

    public String getHint() {
        return hint;
    }

    public int getPosition() {
        return position;
    }

    public int getInternalPosition() {
        return internalPosition;
    }

    public String getInternalQuery() {
        return internalQuery;
    }

    public String getWhere() {
        return where;
    }

    public String getSchema() {
        return schema;
    }

    public String getTable() {
        return table;
    }

    public String getColumn() {
        return column;
    }

    public String getDatatype() {
        return datatype;
    }

    public String getConstraint() {
        return constraint;
    }

    public String getFile() {
        return file;
    }

    public int getLine() {
        return line;
    }

    public String getRoutine() {
        return routine;
    }

    /**
     * The error text without the potentially-sensitive parts (Detail/Hint carry data values, e.g. a
     * duplicate key's value): severity and primary message only. pgjdbc API; used when the
     * {@code logServerErrorDetail} connection property is false.
     */
    public String getNonSensitiveErrorMessage() {
        StringBuilder sb = new StringBuilder();
        if (severity != null) {
            sb.append(severity).append(": ");
        }
        if (message != null) {
            sb.append(message);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (severity != null) {
            sb.append(severity).append(": ");
        }
        if (message != null) {
            sb.append(message);
        }
        if (detail != null) {
            sb.append("\n  Detail: ").append(detail);
        }
        if (hint != null) {
            sb.append("\n  Hint: ").append(hint);
        }
        if (position != UNKNOWN) {
            sb.append("\n  Position: ").append(position);
        }
        if (where != null) {
            sb.append("\n  Where: ").append(where);
        }
        return sb.toString();
    }
}
