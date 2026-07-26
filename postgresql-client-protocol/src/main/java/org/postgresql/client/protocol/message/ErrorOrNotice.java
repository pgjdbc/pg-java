package org.postgresql.client.protocol.message;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * The fields shared by {@code ErrorResponse} and {@code NoticeResponse}, which have
 * an identical wire format: a sequence of {@code (field type byte, value C string)}
 * pairs terminated by a single zero byte.
 *
 * <p>All fields are optional and server-version dependent, so every typed accessor
 * may return {@code null}. Unknown field type codes are preserved verbatim in
 * {@link #fields()} so nothing is silently dropped (forward compatibility with newer
 * servers). Full fidelity is a project requirement (ADR-0007).
 */
public final class ErrorOrNotice {

    // Field type codes, per the PostgreSQL protocol error/notice field list.
    public static final byte SEVERITY = 'S';
    public static final byte SEVERITY_NON_LOCALIZED = 'V';
    public static final byte SQLSTATE = 'C';
    public static final byte MESSAGE = 'M';
    public static final byte DETAIL = 'D';
    public static final byte HINT = 'H';
    public static final byte POSITION = 'P';
    public static final byte INTERNAL_POSITION = 'p';
    public static final byte INTERNAL_QUERY = 'q';
    public static final byte WHERE = 'W';
    public static final byte SCHEMA = 's';
    public static final byte TABLE = 't';
    public static final byte COLUMN = 'c';
    public static final byte DATA_TYPE = 'd';
    public static final byte CONSTRAINT = 'n';
    public static final byte FILE = 'F';
    public static final byte LINE = 'L';
    public static final byte ROUTINE = 'R';

    private final Map<Byte, String> fields;

    private ErrorOrNotice(Map<Byte, String> fields) {
        this.fields = fields;
    }

    /** Decodes the field list from the payload, consuming through the terminating zero byte. */
    public static ErrorOrNotice decode(PgReadBuffer payload) {
        Map<Byte, String> fields = new LinkedHashMap<>();
        for (byte code = payload.readByte(); code != 0; code = payload.readByte()) {
            String value = payload.readCString();
            // First occurrence wins if a server ever repeats a code; preserve order.
            fields.putIfAbsent(code, value);
        }
        return new ErrorOrNotice(Collections.unmodifiableMap(fields));
    }

    /** The raw value of a field by its type code, or {@code null} if absent. */
    public @Nullable String field(byte code) {
        return fields.get(code);
    }

    /** All decoded fields by type code, in wire order; unmodifiable. */
    public Map<Byte, String> fields() {
        return fields;
    }

    /** Localized severity (for example {@code ERROR}, {@code FATAL}, {@code NOTICE}). */
    public @Nullable String severity() {
        return field(SEVERITY);
    }

    /** Non-localized severity (PG 9.6+); preferred for programmatic checks when present. */
    public @Nullable String severityNonLocalized() {
        return field(SEVERITY_NON_LOCALIZED);
    }

    public @Nullable String sqlState() {
        return field(SQLSTATE);
    }

    public @Nullable String message() {
        return field(MESSAGE);
    }

    public @Nullable String detail() {
        return field(DETAIL);
    }

    public @Nullable String hint() {
        return field(HINT);
    }

    /** 1-based character position in the original query, or {@code null} if absent/unparseable. */
    public @Nullable Integer position() {
        return parseIntOrNull(field(POSITION));
    }

    /** 1-based position in an internally generated query, or {@code null}. */
    public @Nullable Integer internalPosition() {
        return parseIntOrNull(field(INTERNAL_POSITION));
    }

    public @Nullable String internalQuery() {
        return field(INTERNAL_QUERY);
    }

    public @Nullable String where() {
        return field(WHERE);
    }

    public @Nullable String schema() {
        return field(SCHEMA);
    }

    public @Nullable String table() {
        return field(TABLE);
    }

    public @Nullable String column() {
        return field(COLUMN);
    }

    public @Nullable String dataTypeName() {
        return field(DATA_TYPE);
    }

    public @Nullable String constraint() {
        return field(CONSTRAINT);
    }

    public @Nullable String file() {
        return field(FILE);
    }

    public @Nullable String line() {
        return field(LINE);
    }

    public @Nullable String routine() {
        return field(ROUTINE);
    }

    @Override
    public String toString() {
        return "ErrorOrNotice{severity=" + severity() + ", sqlState=" + sqlState() + ", message=" + message() + "}";
    }

    private static @Nullable Integer parseIntOrNull(@Nullable String s) {
        if (s == null) {
            return null;
        }
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException e) {
            // Server bytes are untrusted; a malformed position must not crash decoding.
            return null;
        }
    }
}
