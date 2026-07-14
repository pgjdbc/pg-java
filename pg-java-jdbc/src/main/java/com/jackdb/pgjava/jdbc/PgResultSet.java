package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.Oids;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.Row;
import com.jackdb.pgjava.core.RowMetadata;
import com.jackdb.pgjava.core.ScrollableResultStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.Date;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.chrono.IsoEra;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.SignStyle;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A forward-only, read-only JDBC {@link ResultSet} over a core pull {@link PgResultStream} (C23.7).
 *
 * <p>Rows are streamed one at a time (ADR-0005); the cursor never scrolls backward and is never
 * updatable, so scroll and update operations throw {@link SQLFeatureNotSupportedException}. Typed
 * getters read the current row via the core {@link Row} and track {@link #wasNull()}.
 */
final class PgResultSet implements ResultSet {

    private interface RowReader<T> {
        T read(Row row, int column) throws SQLException;
    }

    private final Statement statement;
    private final PgResultStream stream;
    private final RowMetadata metadata;
    private final int resultSetType;
    private final int concurrency;
    private final ScrollableResultStream scrollStream;
    private Row currentRow;
    private int rowNumber;
    private boolean closed;
    private boolean afterLast;
    private boolean streamClosed;
    private boolean lastWasNull;
    private int fetchSize;
    private int maxRows;
    private int maxFieldSize;

    // Updatable result set state (C23.16); all null/false until the first update operation.
    private Updatability updatability;
    private Map<Integer, Object> pendingUpdates;
    private boolean onInsertRow;
    private boolean rowUpdated;
    private boolean rowInserted;
    private boolean rowDeleted;

    PgResultSet(Statement statement, PgResultStream stream) {
        this(statement, stream, TYPE_FORWARD_ONLY, CONCUR_READ_ONLY);
    }

    PgResultSet(Statement statement, PgResultStream stream, int resultSetType, int concurrency) {
        this.statement = statement;
        this.stream = stream;
        this.metadata = stream.metadata();
        this.resultSetType = resultSetType;
        this.concurrency = concurrency;
        this.scrollStream = stream instanceof ScrollableResultStream ss
                        && (resultSetType != TYPE_FORWARD_ONLY || concurrency == CONCUR_UPDATABLE)
                ? ss
                : null;
    }

    /** The backing in-memory stream when this result set is materialized (generated keys), else null. */
    MaterializedResultStream materialized() {
        return stream instanceof MaterializedResultStream ms ? ms : null;
    }

    /**
     * The decoded-{@code Object[]} backing an updatable result set, for reading key values and
     * deleting rows in place. Updatable result sets always buffer this way (see
     * {@code PgStatement.consume}), so the cast is total on the updatable path.
     */
    private MaterializedResultStream editableRows() {
        return (MaterializedResultStream) scrollStream;
    }

    /** Sets the current row after a scroll movement and returns whether a row is now current. */
    private boolean moved(boolean onRow) {
        resetRowEdits();
        currentRow = onRow ? scrollStream.currentRow() : null;
        return onRow;
    }

    /** Discards any uncommitted row edit/insert state; called whenever the cursor moves. */
    private void resetRowEdits() {
        if (pendingUpdates != null) {
            pendingUpdates.clear();
        }
        onInsertRow = false;
        rowUpdated = false;
        rowInserted = false;
        rowDeleted = false;
    }

    // -- Cursor movement. --

    @Override
    public boolean next() throws SQLException {
        if (closed) {
            throw new SQLException("result set is closed");
        }
        if (scrollStream != null) {
            return moved(scrollStream.next());
        }
        if (maxRows > 0 && rowNumber >= maxRows) {
            currentRow = null;
            afterLast = true;
            // Honor Statement.setMaxRows and free the connection now (drain/discard the remaining
            // rows) rather than pinning it busy until an explicit close().
            drainStream();
            return false;
        }
        try {
            resetRowEdits();
            boolean hasRow = stream.next();
            if (hasRow) {
                currentRow = stream.currentRow();
                rowNumber++;
            } else {
                currentRow = null;
                afterLast = true;
            }
            return hasRow;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        drainStream();
        warmUpUserTypes();
    }

    /** Closes the underlying stream once, freeing the connection; safe to call more than once. */
    private void drainStream() throws SQLException {
        if (streamClosed) {
            return;
        }
        streamClosed = true;
        try {
            stream.close();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /**
     * After the cursor closes (the connection is now idle), resolve any unknown column type OIDs so
     * a subsequent query decodes user-defined enums/domains/composites instead of falling back to
     * text. Resolution runs catalog queries, so it is confined to the autocommit/idle case to avoid
     * injecting reads into a caller's explicit transaction; resolved types are cached per connection.
     */
    private void warmUpUserTypes() {
        if (!(statement instanceof PgStatement pg)) {
            return;
        }
        CoreConnection core = pg.core;
        if (!core.isOpen() || core.isBroken() || !core.isAutoCommit() || core.inTransaction()) {
            return;
        }
        for (int i = 1; i <= metadata.columnCount(); i++) {
            try {
                core.resolveType(metadata.column(i).typeOid());
            } catch (RuntimeException ignored) {
                // best-effort warm-up; decoding still works via the text fallback
            }
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public boolean wasNull() {
        return lastWasNull;
    }

    // -- Column access plumbing. --

    private void checkRow(int column) throws SQLException {
        if (closed) {
            throw new SQLException("result set is closed");
        }
        if (currentRow == null) {
            throw new SQLException("no current row; call next() first");
        }
        if (column < 1 || column > metadata.columnCount()) {
            throw new SQLException("column index out of range: " + column);
        }
    }

    private <T> T read(int column, RowReader<T> reader) throws SQLException {
        checkRow(column);
        try {
            T value = reader.read(currentRow, column);
            lastWasNull = value == null;
            return value;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    // Primitive readers: return the value without boxing and track wasNull() via isNull(), so the
    // JDBC getInt/getLong/getDouble/getBoolean path allocates no Integer/Long/Double/Boolean (task 11).

    private int readInt(int column) throws SQLException {
        checkRow(column);
        try {
            int value = currentRow.getIntPrimitive(column);
            lastWasNull = currentRow.isNull(column);
            return value;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    private long readLong(int column) throws SQLException {
        checkRow(column);
        try {
            long value = currentRow.getLongPrimitive(column);
            lastWasNull = currentRow.isNull(column);
            return value;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    private double readDouble(int column) throws SQLException {
        checkRow(column);
        try {
            double value = currentRow.getDoublePrimitive(column);
            lastWasNull = currentRow.isNull(column);
            return value;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    private boolean readBoolean(int column) throws SQLException {
        checkRow(column);
        try {
            boolean value = currentRow.getBooleanPrimitive(column);
            lastWasNull = currentRow.isNull(column);
            return value;
        } catch (RuntimeException e) {
            // The core parse only accepts the canonical t/f/1/0/yes/no/on/off spellings, so a value
            // like "1.0" from a float/numeric column reaches here. JDBC permits getBoolean on the
            // numeric types (spec Appendix B, Table B-6) even though ResultSet.getBoolean only spells
            // out the integer/char cases; interpret it by the universal convention (0 => false, any
            // non-zero => true, matching pgjdbc) before surfacing the strict conversion error.
            Boolean numeric = booleanFromNumericText(column);
            if (numeric != null) {
                lastWasNull = false;
                return numeric;
            }
            throw PgSqlExceptions.wrap(e);
        }
    }

    /**
     * Interprets a value the canonical boolean parse rejected as a number for JDBC's getBoolean
     * numeric conversion (0 => false, non-zero => true). Returns {@code null} when the value is not
     * numeric, so the caller surfaces the original strict conversion error unchanged.
     */
    private Boolean booleanFromNumericText(int column) {
        String text;
        try {
            text = currentRow.getString(column);
        } catch (RuntimeException ignored) {
            return null;
        }
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text.trim()).signum() != 0;
        } catch (NumberFormatException notNumeric) {
            return null;
        }
    }

    @Override
    public int findColumn(String columnLabel) throws SQLException {
        int index = metadata.indexOf(columnLabel);
        if (index < 0) {
            throw new SQLException("no such column: " + columnLabel);
        }
        return index;
    }

    // -- Typed getters by index. --

    @Override
    public String getString(int columnIndex) throws SQLException {
        String value = read(columnIndex, Row::getString);
        if (maxFieldSize > 0 && value != null && value.length() > maxFieldSize) {
            return value.substring(0, maxFieldSize);
        }
        return value;
    }

    @Override
    public boolean getBoolean(int columnIndex) throws SQLException {
        return readBoolean(columnIndex);
    }

    @Override
    public byte getByte(int columnIndex) throws SQLException {
        long value = readLong(columnIndex);
        if (value < Byte.MIN_VALUE || value > Byte.MAX_VALUE) {
            throw new SQLException("value out of range for byte in column " + columnIndex + ": " + value);
        }
        return (byte) value;
    }

    @Override
    public short getShort(int columnIndex) throws SQLException {
        long value = readLong(columnIndex);
        if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
            throw new SQLException("value out of range for short in column " + columnIndex + ": " + value);
        }
        return (short) value;
    }

    @Override
    public int getInt(int columnIndex) throws SQLException {
        return readInt(columnIndex);
    }

    @Override
    public long getLong(int columnIndex) throws SQLException {
        return readLong(columnIndex);
    }

    @Override
    public float getFloat(int columnIndex) throws SQLException {
        return (float) readDouble(columnIndex);
    }

    @Override
    public double getDouble(int columnIndex) throws SQLException {
        return readDouble(columnIndex);
    }

    @Override
    public BigDecimal getBigDecimal(int columnIndex) throws SQLException {
        return read(columnIndex, PgResultSet::toBigDecimal);
    }

    /**
     * Converts a column to {@link BigDecimal} without the text round-trip a binary numeric column
     * used to pay: its codec already decodes to {@link BigDecimal}, so getObject returns it directly
     * (task 14). Exact-integer natural types convert without a String too; anything else (float/double,
     * or a value delivered only as text) keeps the {@code new BigDecimal(getString().trim())} path so
     * the decimal-string semantics are unchanged.
     */
    private static BigDecimal toBigDecimal(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return BigDecimal.valueOf(((Number) value).longValue());
        }
        String text = row.getString(col);
        return text == null ? null : new BigDecimal(text.trim());
    }

    @Override
    @Deprecated
    public BigDecimal getBigDecimal(int columnIndex, int scale) throws SQLException {
        BigDecimal value = getBigDecimal(columnIndex);
        return value == null ? null : value.setScale(scale, java.math.RoundingMode.HALF_UP);
    }

    @Override
    public byte[] getBytes(int columnIndex) throws SQLException {
        byte[] value;
        if (metadata.columnTypeOid(columnIndex) == Oids.BYTEA) {
            value = read(columnIndex, Row::getBytes);
        } else {
            // Core restricts getBytes to bytea (JDBC's binary types). pgjdbc is lenient and returns
            // bytes for other types too, so the JDBC layer preserves that compatibility by handing
            // back the value's text representation as bytes in the session encoding. Unlike pgjdbc's
            // text-vs-binary flip (pgjdbc #4277), this is always the text form, hence consistent.
            String text = getString(columnIndex);
            value = text == null ? null : text.getBytes(sessionEncoding());
        }
        if (maxFieldSize > 0 && value != null && value.length > maxFieldSize) {
            return java.util.Arrays.copyOf(value, maxFieldSize);
        }
        return value;
    }

    /** The connection's client encoding, or UTF-8 when detached from a connection (materialized rows). */
    private java.nio.charset.Charset sessionEncoding() {
        return statement instanceof PgStatement pg ? pg.core.codecContext().encoding() : StandardCharsets.UTF_8;
    }

    @Override
    public Object getObject(int columnIndex) throws SQLException {
        int typeOid = metadata.columnTypeOid(columnIndex);
        // JDBC Appendix B maps the SQL temporal types to java.sql.Date/Time/Timestamp, not the
        // java.time objects the codec produces natively; pgjdbc's getObject does the same, so ported
        // code doing (Timestamp) rs.getObject(i) works instead of throwing ClassCastException
        // (analysis-013 F6).
        switch (typeOid) {
            case Oids.DATE:
                return getDate(columnIndex);
            case Oids.TIME:
            case Oids.TIMETZ:
                return getTime(columnIndex);
            case Oids.TIMESTAMP:
            case Oids.TIMESTAMPTZ:
                return getTimestamp(columnIndex);
            default:
                break;
        }
        // A refcursor's wire value is the name of a server-side cursor; JDBC surfaces it as a
        // ResultSet that FETCHes that cursor's rows (matching pgjdbc). It needs a live connection,
        // so a detached/materialized result set falls through and returns the name String instead.
        if (typeOid == Oids.REFCURSOR && statement instanceof PgStatement pg) {
            String cursorName = getString(columnIndex);
            return cursorName == null ? null : openRefCursor(pg.core, cursorName);
        }
        Object value = read(columnIndex, Row::getObject);
        // A composite column decodes to the core PgComposite carrier; surface it (and any composite
        // inside a user-defined array's List) as java.sql.Struct per the JDBC contract (C23.16).
        value = PgStruct.convertComposites(value);
        // An array column's natural value is a List; surface it as java.sql.Array per the JDBC contract.
        if (value instanceof List<?> list && PgTypes.arrayElementOid(typeOid) != 0) {
            return new PgArray(list, PgTypes.arrayElementOid(typeOid));
        }
        return value;
    }

    /**
     * Opens a JDBC {@link ResultSet} over a server-side named cursor by running {@code FETCH ALL IN
     * "<name>"} and buffering every row, which returns the connection to idle immediately. The rows
     * are then independent of the cursor, so a later commit (which drops the cursor) does not affect
     * them. The now-drained cursor is closed best-effort while the transaction is still open, mirroring
     * pgjdbc's fully-buffered refcursor path. Buffering the whole cursor trades memory for that
     * commit-independence; the server default fetch size is intentionally not applied here.
     */
    private ResultSet openRefCursor(CoreConnection core, String cursorName) throws SQLException {
        String quoted = UpdatableResultSetSupport.quoteIdentifier(cursorName);
        try {
            PgResultStream fetched = core.execute("FETCH ALL IN " + quoted);
            ResultSet rs = new PgResultSet(
                    statement, MaterializedResultStream.drain(fetched), resultSetType, CONCUR_READ_ONLY);
            if (core.inTransaction()) {
                try {
                    core.execute("CLOSE " + quoted).close();
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup: the rows are already buffered, and commit/rollback will
                    // drop the cursor anyway, so a failed CLOSE does not compromise the result.
                }
            }
            return rs;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /** The type OID of the 1-based {@code column}, for callers that special-case a wire type. */
    int columnTypeOid(int column) {
        return metadata.columnTypeOid(column);
    }

    /** The number of columns, for callers scanning the row without a {@link ResultSetMetaData}. */
    int columnCount() {
        return metadata.columnCount();
    }

    // Non-capturing reader constants: a plain method reference allocates nothing per call, unlike the
    // former inner () -> row.getString(col) supplier the temporal conversions captured (task 17).
    private static final RowReader<Date> DATE_READER = PgResultSet::toDate;
    private static final RowReader<Time> TIME_READER = PgResultSet::toTime;
    private static final RowReader<Timestamp> TIMESTAMP_READER = PgResultSet::toTimestamp;

    @Override
    public Date getDate(int columnIndex) throws SQLException {
        return read(columnIndex, DATE_READER);
    }

    @Override
    public Time getTime(int columnIndex) throws SQLException {
        return read(columnIndex, TIME_READER);
    }

    @Override
    public Timestamp getTimestamp(int columnIndex) throws SQLException {
        return read(columnIndex, TIMESTAMP_READER);
    }

    // -- Temporal conversions from the core's natural java.time objects. The text form is a lazy
    // fallback (only decoded if the codec ever yields a non-java.time value), so the common path
    // decodes the column exactly once via getObject instead of also allocating a String. --

    /** PostgreSQL ISO date, unsigned proleptic year of 4-10 digits; BC is a trailing " BC" marker. */
    private static final DateTimeFormatter PG_LOCAL_DATE = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4, 10, SignStyle.NEVER)
            .appendLiteral('-')
            .appendValue(ChronoField.MONTH_OF_YEAR, 2)
            .appendLiteral('-')
            .appendValue(ChronoField.DAY_OF_MONTH, 2)
            .toFormatter();

    private static Date toDate(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalDate date =
                switch (value) {
                    case LocalDate d -> d;
                    case LocalDateTime dt -> dt.toLocalDate();
                    case OffsetDateTime dt -> dt.toLocalDate();
                    default -> parsePgDate(row.getString(col));
                };
        return Date.valueOf(date);
    }

    /**
     * Parses the date portion of a PostgreSQL ISO date/timestamp text (the fallback used only when the
     * codec yields a non-{@code java.time} value). Honors wide years (5+ digit years, which the old
     * fixed 10-char substring truncated) and a trailing " BC" era marker (which it silently dropped,
     * turning a BC date into AD) -- A7-F9.
     */
    static LocalDate parsePgDate(String raw) {
        String t = raw.trim();
        boolean bc = t.endsWith(" BC");
        if (bc) {
            t = t.substring(0, t.length() - 3).trim();
        }
        int space = t.indexOf(' '); // strip any time-of-day portion of a timestamp text
        LocalDate date = LocalDate.parse(space < 0 ? t : t.substring(0, space), PG_LOCAL_DATE);
        return bc ? date.with(ChronoField.ERA, IsoEra.BCE.getValue()) : date;
    }

    private static Time toTime(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalTime time =
                switch (value) {
                    case LocalTime t -> t;
                    case OffsetTime t -> t.toLocalTime();
                    case LocalDateTime dt -> dt.toLocalTime();
                    case OffsetDateTime dt -> dt.toLocalTime();
                    default -> LocalTime.parse(row.getString(col).trim());
                };
        return Time.valueOf(time);
    }

    private static Timestamp toTimestamp(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case LocalDateTime dt -> Timestamp.valueOf(dt);
            case OffsetDateTime dt -> Timestamp.from(dt.toInstant());
            case LocalDate d -> Timestamp.valueOf(d.atStartOfDay());
            case java.time.Instant i -> Timestamp.from(i);
            default -> Timestamp.valueOf(row.getString(col).trim());
        };
    }

    // -- Single-value streams (ADR-0005 scope boundary: one value, materialized). --

    @Override
    public InputStream getBinaryStream(int columnIndex) throws SQLException {
        byte[] bytes = getBytes(columnIndex);
        return bytes == null ? null : new ByteArrayInputStream(bytes);
    }

    @Override
    public InputStream getAsciiStream(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new ByteArrayInputStream(value.getBytes(StandardCharsets.US_ASCII));
    }

    @Override
    @Deprecated
    public InputStream getUnicodeStream(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Reader getCharacterStream(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new StringReader(value);
    }

    @Override
    public String getNString(int columnIndex) throws SQLException {
        return getString(columnIndex);
    }

    @Override
    public Reader getNCharacterStream(int columnIndex) throws SQLException {
        return getCharacterStream(columnIndex);
    }

    // -- Calendar-aware temporal getters. The calendar supplies the time zone used to interpret a
    // value with no zone of its own (timestamp/date/time WITHOUT time zone); an absolute value
    // (timestamptz) is projected into that zone. A null calendar falls back to the JVM default zone,
    // matching the no-arg getters (A12-M14). --

    @Override
    public Date getDate(int columnIndex, Calendar cal) throws SQLException {
        java.time.ZoneId zone = JdbcTemporals.zoneOf(cal);
        return read(columnIndex, (row, col) -> toDate(row, col, zone));
    }

    @Override
    public Time getTime(int columnIndex, Calendar cal) throws SQLException {
        java.time.ZoneId zone = JdbcTemporals.zoneOf(cal);
        return read(columnIndex, (row, col) -> toTime(row, col, zone));
    }

    @Override
    public Timestamp getTimestamp(int columnIndex, Calendar cal) throws SQLException {
        java.time.ZoneId zone = JdbcTemporals.zoneOf(cal);
        return read(columnIndex, (row, col) -> toTimestamp(row, col, zone));
    }

    private static Date toDate(Row row, int col, java.time.ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        // A date/timestamp carries a wall-clock date directly; a timestamptz's date is the one seen
        // in the target zone. The java.sql.Date is that date at midnight in the target zone.
        LocalDate date =
                switch (value) {
                    case LocalDate d -> d;
                    case LocalDateTime dt -> dt.toLocalDate();
                    case OffsetDateTime dt -> dt.atZoneSameInstant(zone).toLocalDate();
                    default -> parsePgDate(row.getString(col));
                };
        return new Date(date.atStartOfDay(zone).toInstant().toEpochMilli());
    }

    private static Time toTime(Row row, int col, java.time.ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalTime time =
                switch (value) {
                    case LocalTime t -> t;
                    case OffsetTime t -> t.toLocalTime();
                    case LocalDateTime dt -> dt.toLocalTime();
                    case OffsetDateTime dt -> dt.atZoneSameInstant(zone).toLocalTime();
                    default -> LocalTime.parse(row.getString(col).trim());
                };
        return new Time(time.atDate(LocalDate.EPOCH).atZone(zone).toInstant().toEpochMilli());
    }

    private static Timestamp toTimestamp(Row row, int col, java.time.ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        // A value with no zone (LocalDateTime/LocalDate) is interpreted in the target zone; an
        // absolute value (OffsetDateTime/Instant) already fixes the instant, so the zone is ignored.
        return switch (value) {
            case LocalDateTime dt -> Timestamp.from(dt.atZone(zone).toInstant());
            case OffsetDateTime dt -> Timestamp.from(dt.toInstant());
            case LocalDate d -> Timestamp.from(d.atStartOfDay(zone).toInstant());
            case java.time.Instant i -> Timestamp.from(i);
            default ->
                Timestamp.from(LocalDateTime.parse(row.getString(col).trim().replace(' ', 'T'))
                        .atZone(zone)
                        .toInstant());
        };
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getObject(int columnIndex, Class<T> type) throws SQLException {
        if (type == null) {
            throw new SQLException("target type is null");
        }
        Object value;
        if (type == String.class) {
            value = getString(columnIndex);
        } else if (type == Boolean.class) {
            value = read(columnIndex, Row::getBoolean);
        } else if (type == Integer.class) {
            value = read(columnIndex, Row::getInt);
        } else if (type == Long.class) {
            value = read(columnIndex, Row::getLong);
        } else if (type == Double.class) {
            value = read(columnIndex, Row::getDouble);
        } else if (type == Float.class) {
            Double d = read(columnIndex, Row::getDouble);
            value = d == null ? null : d.floatValue();
        } else if (type == BigDecimal.class) {
            value = getBigDecimal(columnIndex);
        } else if (type == byte[].class) {
            value = getBytes(columnIndex);
        } else if (type == Date.class) {
            value = getDate(columnIndex);
        } else if (type == Time.class) {
            value = getTime(columnIndex);
        } else if (type == Timestamp.class) {
            value = getTimestamp(columnIndex);
        } else if (type == BigInteger.class) {
            BigDecimal d = getBigDecimal(columnIndex);
            value = d == null ? null : d.toBigIntegerExact();
        } else if (type == SQLXML.class) {
            value = getSQLXML(columnIndex);
        } else if (type == Array.class) {
            value = getArray(columnIndex);
        } else if (type == java.util.Date.class) {
            // A plain java.util.Date backed by the timestamp value (pgjdbc semantics).
            Timestamp ts = getTimestamp(columnIndex);
            value = ts == null ? null : new java.util.Date(ts.getTime());
        } else if (type == Calendar.class) {
            Timestamp ts = getTimestamp(columnIndex);
            if (ts == null) {
                value = null;
            } else {
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(ts.getTime());
                value = cal;
            }
        } else {
            value = read(columnIndex, (row, col) -> row.get(col, type));
        }
        return (T) value;
    }

    @Override
    public Object getObject(int columnIndex, Map<String, Class<?>> map) throws SQLException {
        return getObject(columnIndex);
    }

    // -- Label-based getters delegate to the index forms. --

    @Override
    public String getString(String columnLabel) throws SQLException {
        return getString(findColumn(columnLabel));
    }

    @Override
    public boolean getBoolean(String columnLabel) throws SQLException {
        return getBoolean(findColumn(columnLabel));
    }

    @Override
    public byte getByte(String columnLabel) throws SQLException {
        return getByte(findColumn(columnLabel));
    }

    @Override
    public short getShort(String columnLabel) throws SQLException {
        return getShort(findColumn(columnLabel));
    }

    @Override
    public int getInt(String columnLabel) throws SQLException {
        return getInt(findColumn(columnLabel));
    }

    @Override
    public long getLong(String columnLabel) throws SQLException {
        return getLong(findColumn(columnLabel));
    }

    @Override
    public float getFloat(String columnLabel) throws SQLException {
        return getFloat(findColumn(columnLabel));
    }

    @Override
    public double getDouble(String columnLabel) throws SQLException {
        return getDouble(findColumn(columnLabel));
    }

    @Override
    @Deprecated
    public BigDecimal getBigDecimal(String columnLabel, int scale) throws SQLException {
        return getBigDecimal(findColumn(columnLabel), scale);
    }

    @Override
    public BigDecimal getBigDecimal(String columnLabel) throws SQLException {
        return getBigDecimal(findColumn(columnLabel));
    }

    @Override
    public byte[] getBytes(String columnLabel) throws SQLException {
        return getBytes(findColumn(columnLabel));
    }

    @Override
    public Object getObject(String columnLabel) throws SQLException {
        return getObject(findColumn(columnLabel));
    }

    @Override
    public <T> T getObject(String columnLabel, Class<T> type) throws SQLException {
        return getObject(findColumn(columnLabel), type);
    }

    @Override
    public Object getObject(String columnLabel, Map<String, Class<?>> map) throws SQLException {
        return getObject(findColumn(columnLabel));
    }

    @Override
    public Date getDate(String columnLabel) throws SQLException {
        return getDate(findColumn(columnLabel));
    }

    @Override
    public Time getTime(String columnLabel) throws SQLException {
        return getTime(findColumn(columnLabel));
    }

    @Override
    public Timestamp getTimestamp(String columnLabel) throws SQLException {
        return getTimestamp(findColumn(columnLabel));
    }

    @Override
    public Date getDate(String columnLabel, Calendar cal) throws SQLException {
        return getDate(findColumn(columnLabel), cal);
    }

    @Override
    public Time getTime(String columnLabel, Calendar cal) throws SQLException {
        return getTime(findColumn(columnLabel), cal);
    }

    @Override
    public Timestamp getTimestamp(String columnLabel, Calendar cal) throws SQLException {
        return getTimestamp(findColumn(columnLabel), cal);
    }

    @Override
    public InputStream getBinaryStream(String columnLabel) throws SQLException {
        return getBinaryStream(findColumn(columnLabel));
    }

    @Override
    public InputStream getAsciiStream(String columnLabel) throws SQLException {
        return getAsciiStream(findColumn(columnLabel));
    }

    @Override
    @Deprecated
    public InputStream getUnicodeStream(String columnLabel) throws SQLException {
        return getUnicodeStream(findColumn(columnLabel));
    }

    @Override
    public Reader getCharacterStream(String columnLabel) throws SQLException {
        return getCharacterStream(findColumn(columnLabel));
    }

    @Override
    public String getNString(String columnLabel) throws SQLException {
        return getNString(findColumn(columnLabel));
    }

    @Override
    public Reader getNCharacterStream(String columnLabel) throws SQLException {
        return getNCharacterStream(findColumn(columnLabel));
    }

    // -- Metadata, warnings, cursor identity. --

    @Override
    public ResultSetMetaData getMetaData() {
        return new PgResultSetMetaData(metadata, statement);
    }

    @Override
    public SQLWarning getWarnings() {
        return null;
    }

    @Override
    public void clearWarnings() {
        // no per-result-set warnings tracked
    }

    @Override
    public String getCursorName() throws SQLException {
        throw new SQLFeatureNotSupportedException("named cursors are not supported");
    }

    @Override
    public Statement getStatement() {
        return statement;
    }

    @Override
    public int getRow() {
        if (scrollStream != null) {
            return scrollStream.rowNumber();
        }
        return afterLast ? 0 : rowNumber;
    }

    @Override
    public boolean isBeforeFirst() {
        if (scrollStream != null) {
            return scrollStream.isBeforeFirst();
        }
        return rowNumber == 0 && !afterLast;
    }

    @Override
    public boolean isAfterLast() {
        if (scrollStream != null) {
            return scrollStream.isAfterLast();
        }
        return afterLast;
    }

    @Override
    public boolean isFirst() {
        if (scrollStream != null) {
            return scrollStream.isFirst();
        }
        return rowNumber == 1;
    }

    @Override
    public boolean isLast() throws SQLException {
        if (scrollStream != null) {
            return scrollStream.isLast();
        }
        throw new SQLFeatureNotSupportedException("isLast is not supported on a forward-only result set");
    }

    @Override
    public int getType() {
        return resultSetType;
    }

    @Override
    public int getConcurrency() {
        return concurrency;
    }

    @Override
    public int getHoldability() {
        return HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public int getFetchSize() {
        return fetchSize;
    }

    /**
     * Sets the fetch size hint. 0 (the default, unbounded) streams the whole result from a single
     * {@code Execute} with no extra round trips; a positive value bounds client memory by reading
     * the portal in batches (an {@code Execute} + {@code Flush} per batch) and trades round trips
     * for bounded memory, not speed.
     */
    @Override
    public void setFetchSize(int rows) throws SQLException {
        if (rows < 0) {
            throw new SQLException("fetch size must be >= 0");
        }
        this.fetchSize = rows;
    }

    /** Caps the number of rows {@link #next()} will surface (from {@code Statement.setMaxRows}). */
    void setMaxRows(int rows) {
        this.maxRows = rows;
    }

    /** Caps the length of String/byte[] column values (from {@code Statement.setMaxFieldSize}); 0 = no limit. */
    void setMaxFieldSize(int max) {
        this.maxFieldSize = max;
    }

    @Override
    public int getFetchDirection() {
        return FETCH_FORWARD;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        if (direction != FETCH_FORWARD && direction != FETCH_REVERSE && direction != FETCH_UNKNOWN) {
            throw new SQLException("invalid fetch direction: " + direction);
        }
        if (direction != FETCH_FORWARD && (scrollStream == null || resultSetType == TYPE_FORWARD_ONLY)) {
            throw new SQLFeatureNotSupportedException("only FETCH_FORWARD is supported on a forward-only result set");
        }
    }

    // -- Scrolling: unsupported on a forward-only stream. --

    @Override
    public void beforeFirst() throws SQLException {
        requireScrollable();
        scrollStream.beforeFirst();
        currentRow = null;
    }

    @Override
    public void afterLast() throws SQLException {
        requireScrollable();
        scrollStream.afterLast();
        currentRow = null;
    }

    @Override
    public boolean first() throws SQLException {
        requireScrollable();
        return moved(scrollStream.first());
    }

    @Override
    public boolean last() throws SQLException {
        requireScrollable();
        return moved(scrollStream.last());
    }

    @Override
    public boolean absolute(int row) throws SQLException {
        requireScrollable();
        return moved(scrollStream.absolute(row));
    }

    @Override
    public boolean relative(int rows) throws SQLException {
        requireScrollable();
        return moved(scrollStream.relative(rows));
    }

    @Override
    public boolean previous() throws SQLException {
        requireScrollable();
        return moved(scrollStream.previous());
    }

    private void requireScrollable() throws SQLException {
        if (closed) {
            throw new SQLException("result set is closed");
        }
        if (scrollStream == null || resultSetType == TYPE_FORWARD_ONLY) {
            throw new SQLFeatureNotSupportedException("result set is forward-only");
        }
    }

    // -- Row-status / update operations (C23.16). --

    @Override
    public boolean rowUpdated() {
        return rowUpdated;
    }

    @Override
    public boolean rowInserted() {
        return rowInserted;
    }

    @Override
    public boolean rowDeleted() {
        return rowDeleted;
    }

    private static SQLException notUpdatable() {
        return new SQLFeatureNotSupportedException("result set is not updatable");
    }

    private static SQLException notSupported(String feature) {
        return new SQLFeatureNotSupportedException(feature + " is not supported");
    }

    @Override
    public void updateRow() throws SQLException {
        Updatability u = ensureUpdatable();
        if (onInsertRow) {
            throw new SQLException("cannot updateRow on the insert row; use insertRow");
        }
        if (currentRow == null) {
            throw new SQLException("no current row to update");
        }
        if (pendingUpdates == null || pendingUpdates.isEmpty()) {
            return; // nothing changed
        }
        Object[] values = editableRows().currentValues();
        List<String> setColumns = new ArrayList<>();
        List<Object> bindings = new ArrayList<>();
        for (Map.Entry<Integer, Object> e : pendingUpdates.entrySet()) {
            setColumns.add(u.columnName(e.getKey()));
            bindings.add(e.getValue());
        }
        for (int keyColumn : u.keyColumns) {
            bindings.add(values[keyColumn - 1]);
        }
        String sql = UpdatableResultSetSupport.buildUpdate(u.table, setColumns, u.keyColumnNames());
        executeDml(sql, bindings);
        for (Map.Entry<Integer, Object> e : pendingUpdates.entrySet()) {
            values[e.getKey() - 1] = e.getValue(); // reflect the change in the buffered row
        }
        pendingUpdates.clear();
        rowUpdated = true;
    }

    @Override
    public void insertRow() throws SQLException {
        Updatability u = ensureUpdatable();
        if (!onInsertRow) {
            throw new SQLException("not on the insert row; call moveToInsertRow first");
        }
        if (pendingUpdates == null || pendingUpdates.isEmpty()) {
            throw new SQLException("no column values set for the insert row");
        }
        List<String> columns = new ArrayList<>();
        List<Object> bindings = new ArrayList<>();
        for (Map.Entry<Integer, Object> e : pendingUpdates.entrySet()) {
            columns.add(u.columnName(e.getKey()));
            bindings.add(e.getValue());
        }
        String sql = UpdatableResultSetSupport.buildInsert(u.table, columns);
        executeDml(sql, bindings);
        pendingUpdates.clear();
        rowInserted = true; // the inserted row is not made visible in the buffered scroll window
    }

    @Override
    public void deleteRow() throws SQLException {
        Updatability u = ensureUpdatable();
        if (onInsertRow) {
            throw new SQLException("cannot deleteRow on the insert row");
        }
        if (currentRow == null) {
            throw new SQLException("no current row to delete");
        }
        Object[] values = editableRows().currentValues();
        List<Object> bindings = new ArrayList<>();
        for (int keyColumn : u.keyColumns) {
            bindings.add(values[keyColumn - 1]);
        }
        String sql = UpdatableResultSetSupport.buildDelete(u.table, u.keyColumnNames());
        executeDml(sql, bindings);
        editableRows().deleteCurrentRow();
        currentRow = null;
        rowDeleted = true;
    }

    @Override
    public void refreshRow() throws SQLException {
        ensureUpdatable();
        if (onInsertRow) {
            throw new SQLException("cannot refresh the insert row");
        }
        // Honestly unsupported (N1.21): the buffered row cannot be re-fetched from the server
        // yet, and the old silent no-op lied to read-modify-write callers expecting fresh values.
        throw new SQLFeatureNotSupportedException("refreshRow is not supported");
    }

    @Override
    public void cancelRowUpdates() throws SQLException {
        ensureUpdatable();
        if (pendingUpdates != null) {
            pendingUpdates.clear();
        }
    }

    @Override
    public void moveToInsertRow() throws SQLException {
        ensureUpdatable();
        onInsertRow = true;
        currentRow = null; // reads on the insert row are not supported in this first cut
        if (pendingUpdates != null) {
            pendingUpdates.clear();
        }
    }

    @Override
    public void moveToCurrentRow() throws SQLException {
        ensureUpdatable();
        onInsertRow = false;
        if (pendingUpdates != null) {
            pendingUpdates.clear();
        }
        currentRow = scrollStream.rowNumber() > 0 ? scrollStream.currentRow() : null;
    }

    // -- Updatable result set support (C23.16). --

    /** Buffers a column value for the current (or insert) row; resolves and validates updatability lazily. */
    private void updateValue(int columnIndex, Object value) throws SQLException {
        ensureUpdatable();
        if (columnIndex < 1 || columnIndex > metadata.columnCount()) {
            throw new SQLException("column index out of range: " + columnIndex);
        }
        if (!onInsertRow && currentRow == null) {
            throw new SQLException("no current row to update");
        }
        if (pendingUpdates == null) {
            pendingUpdates = new LinkedHashMap<>();
        }
        pendingUpdates.put(columnIndex, value);
    }

    private void updateValue(String columnLabel, Object value) throws SQLException {
        updateValue(findColumn(columnLabel), value);
    }

    /** Resolves (and caches) the base table, its key columns, and per-column names, or throws if not updatable. */
    private Updatability ensureUpdatable() throws SQLException {
        if (closed) {
            throw new SQLException("result set is closed");
        }
        if (updatability != null) {
            return updatability;
        }
        if (concurrency != CONCUR_UPDATABLE || scrollStream == null) {
            throw notUpdatable();
        }
        int baseOid = UpdatableResultSetSupport.baseTableOid(metadata).orElseThrow(PgResultSet::notUpdatable);
        Connection connection = statementConnection();
        String[] table = CatalogLookups.tableName(connection, baseOid);
        if (table == null) {
            throw notUpdatable();
        }
        Map<Integer, String> attNames = new HashMap<>();
        java.util.Set<Integer> primaryKey = new java.util.LinkedHashSet<>();
        lookupColumns(connection, baseOid, attNames, primaryKey);
        if (primaryKey.isEmpty()) {
            throw new SQLFeatureNotSupportedException("result set is not updatable: table has no primary key");
        }
        // Map result columns to underlying table column names, and locate the key columns.
        String[] columnNames = new String[metadata.columnCount() + 1];
        Map<Integer, Integer> attnumToColumn = new HashMap<>();
        for (int i = 1; i <= metadata.columnCount(); i++) {
            ColumnMetadataRef ref = new ColumnMetadataRef(
                    metadata.column(i).tableOid(), metadata.column(i).columnAttributeNumber());
            if (ref.tableOid() == baseOid && ref.attnum() > 0) {
                columnNames[i] = attNames.get(ref.attnum());
                attnumToColumn.putIfAbsent(ref.attnum(), i);
            }
        }
        int[] keyColumns = new int[primaryKey.size()];
        int k = 0;
        for (int attnum : primaryKey) {
            Integer column = attnumToColumn.get(attnum);
            if (column == null) {
                throw new SQLFeatureNotSupportedException(
                        "result set is not updatable: a primary key column is not in the result");
            }
            keyColumns[k++] = column;
        }
        updatability =
                new Updatability(UpdatableResultSetSupport.qualifiedName(table[0], table[1]), columnNames, keyColumns);
        return updatability;
    }

    private Connection statementConnection() throws SQLException {
        Connection connection = statement.getConnection();
        if (connection == null || connection.isClosed()) {
            throw new SQLException("connection is not available for an updatable result set");
        }
        return connection;
    }

    private void lookupColumns(
            Connection connection, int tableOid, Map<Integer, String> attNames, java.util.Set<Integer> primaryKey)
            throws SQLException {
        String sql = "SELECT a.attnum, a.attname,"
                + " COALESCE(i.indisprimary, false) AS is_pk"
                + " FROM pg_catalog.pg_attribute a"
                + " LEFT JOIN pg_catalog.pg_index i"
                + "   ON i.indrelid = a.attrelid AND i.indisprimary AND a.attnum = ANY(i.indkey)"
                + " WHERE a.attrelid = ? AND a.attnum > 0 AND NOT a.attisdropped"
                + " ORDER BY a.attnum";
        try (java.sql.PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, tableOid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int attnum = rs.getInt(1);
                    attNames.put(attnum, rs.getString(2));
                    if (rs.getBoolean(3)) {
                        primaryKey.add(attnum);
                    }
                }
            }
        }
    }

    private void executeDml(String sql, List<Object> bindings) throws SQLException {
        try (java.sql.PreparedStatement ps = statementConnection().prepareStatement(sql)) {
            for (int i = 0; i < bindings.size(); i++) {
                ps.setObject(i + 1, bindings.get(i));
            }
            ps.executeUpdate();
        }
    }

    /** A single attnum/tableOid pair, used while mapping result columns to base-table columns. */
    private record ColumnMetadataRef(int tableOid, int attnum) {}

    /** Resolved updatability facts for this result set's single base table. */
    private static final class Updatability {
        private final String table; // schema-qualified, quoted
        private final String[] columnNames; // 1-based; null for non-table-backed columns
        private final int[] keyColumns; // result column indices forming the primary key

        Updatability(String table, String[] columnNames, int[] keyColumns) {
            this.table = table;
            this.columnNames = columnNames;
            this.keyColumns = keyColumns;
        }

        String columnName(int columnIndex) throws SQLException {
            String name = columnNames[columnIndex];
            if (name == null) {
                throw new SQLException("column " + columnIndex + " is not an updatable table column");
            }
            return name;
        }

        List<String> keyColumnNames() throws SQLException {
            List<String> names = new ArrayList<>(keyColumns.length);
            for (int column : keyColumns) {
                names.add(columnName(column));
            }
            return names;
        }
    }

    // -- Advanced value types: unsupported in the first cut. --

    @Override
    public Ref getRef(int columnIndex) throws SQLException {
        throw notSupported("getRef");
    }

    @Override
    public Ref getRef(String columnLabel) throws SQLException {
        throw notSupported("getRef");
    }

    @Override
    public Blob getBlob(int columnIndex) throws SQLException {
        byte[] bytes = getBytes(columnIndex);
        return bytes == null ? null : new PgBlob(bytes);
    }

    @Override
    public Blob getBlob(String columnLabel) throws SQLException {
        return getBlob(findColumn(columnLabel));
    }

    @Override
    public Clob getClob(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new PgClob(value);
    }

    @Override
    public Clob getClob(String columnLabel) throws SQLException {
        return getClob(findColumn(columnLabel));
    }

    @Override
    public NClob getNClob(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new PgClob(value);
    }

    @Override
    public NClob getNClob(String columnLabel) throws SQLException {
        return getNClob(findColumn(columnLabel));
    }

    @Override
    public Array getArray(int columnIndex) throws SQLException {
        Object value = read(columnIndex, Row::getObject);
        if (value == null) {
            return null;
        }
        if (value instanceof List<?> list) {
            // A composite[] column's elements decode to core PgComposite values; convert them to
            // java.sql.Struct so the array's materialized elements stay within JDBC types.
            return new PgArray(
                    (List<?>) PgStruct.convertComposites(list),
                    PgTypes.arrayElementOid(metadata.column(columnIndex).typeOid()));
        }
        throw new SQLException("column " + columnIndex + " is not an array");
    }

    @Override
    public Array getArray(String columnLabel) throws SQLException {
        return getArray(findColumn(columnLabel));
    }

    @Override
    public URL getURL(int columnIndex) throws SQLException {
        throw notSupported("getURL");
    }

    @Override
    public URL getURL(String columnLabel) throws SQLException {
        throw notSupported("getURL");
    }

    @Override
    public RowId getRowId(int columnIndex) throws SQLException {
        throw notSupported("getRowId");
    }

    @Override
    public RowId getRowId(String columnLabel) throws SQLException {
        throw notSupported("getRowId");
    }

    @Override
    public SQLXML getSQLXML(int columnIndex) throws SQLException {
        String value = getString(columnIndex);
        return value == null ? null : new PgSQLXML(value);
    }

    @Override
    public SQLXML getSQLXML(String columnLabel) throws SQLException {
        return getSQLXML(findColumn(columnLabel));
    }

    // -- Updaters: all unsupported (read-only result set). --

    @Override
    public void updateNull(int columnIndex) throws SQLException {
        updateValue(columnIndex, null);
    }

    @Override
    public void updateBoolean(int columnIndex, boolean x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateByte(int columnIndex, byte x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateShort(int columnIndex, short x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateInt(int columnIndex, int x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateLong(int columnIndex, long x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateFloat(int columnIndex, float x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateDouble(int columnIndex, double x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateBigDecimal(int columnIndex, BigDecimal x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateString(int columnIndex, String x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateBytes(int columnIndex, byte[] x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateDate(int columnIndex, Date x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateTime(int columnIndex, Time x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateTimestamp(int columnIndex, Timestamp x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x, int length) throws SQLException {
        throw notSupported("updateAsciiStream");
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x, int length) throws SQLException {
        throw notSupported("updateBinaryStream");
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x, int length) throws SQLException {
        throw notSupported("updateCharacterStream");
    }

    @Override
    public void updateObject(int columnIndex, Object x, int scaleOrLength) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateObject(int columnIndex, Object x) throws SQLException {
        updateValue(columnIndex, x);
    }

    @Override
    public void updateNull(String columnLabel) throws SQLException {
        updateValue(columnLabel, null);
    }

    @Override
    public void updateBoolean(String columnLabel, boolean x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateByte(String columnLabel, byte x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateShort(String columnLabel, short x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateInt(String columnLabel, int x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateLong(String columnLabel, long x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateFloat(String columnLabel, float x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateDouble(String columnLabel, double x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateBigDecimal(String columnLabel, BigDecimal x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateString(String columnLabel, String x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateBytes(String columnLabel, byte[] x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateDate(String columnLabel, Date x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateTime(String columnLabel, Time x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateTimestamp(String columnLabel, Timestamp x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x, int length) throws SQLException {
        throw notSupported("updateAsciiStream");
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x, int length) throws SQLException {
        throw notSupported("updateBinaryStream");
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader reader, int length) throws SQLException {
        throw notSupported("updateCharacterStream");
    }

    @Override
    public void updateObject(String columnLabel, Object x, int scaleOrLength) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateObject(String columnLabel, Object x) throws SQLException {
        updateValue(columnLabel, x);
    }

    @Override
    public void updateRef(int columnIndex, Ref x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateRef(String columnLabel, Ref x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(int columnIndex, Blob x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(String columnLabel, Blob x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(int columnIndex, Clob x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(String columnLabel, Clob x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateArray(int columnIndex, Array x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateArray(String columnLabel, Array x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateRowId(int columnIndex, RowId x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateRowId(String columnLabel, RowId x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNString(int columnIndex, String nString) throws SQLException {
        updateValue(columnIndex, nString);
    }

    @Override
    public void updateNString(String columnLabel, String nString) throws SQLException {
        updateValue(columnLabel, nString);
    }

    @Override
    public void updateNClob(int columnIndex, NClob nClob) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNClob(String columnLabel, NClob nClob) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateSQLXML(int columnIndex, SQLXML xmlObject) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateSQLXML(String columnLabel, SQLXML xmlObject) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNCharacterStream(int columnIndex, Reader x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNCharacterStream(String columnLabel, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(int columnIndex, InputStream inputStream, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(String columnLabel, InputStream inputStream, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(int columnIndex, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(String columnLabel, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNClob(int columnIndex, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNClob(String columnLabel, Reader reader, long length) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNCharacterStream(int columnIndex, Reader x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNCharacterStream(String columnLabel, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateAsciiStream(int columnIndex, InputStream x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBinaryStream(int columnIndex, InputStream x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateCharacterStream(int columnIndex, Reader x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateAsciiStream(String columnLabel, InputStream x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBinaryStream(String columnLabel, InputStream x) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateCharacterStream(String columnLabel, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(int columnIndex, InputStream inputStream) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateBlob(String columnLabel, InputStream inputStream) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(int columnIndex, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateClob(String columnLabel, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNClob(int columnIndex, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    @Override
    public void updateNClob(String columnLabel, Reader reader) throws SQLException {
        throw notUpdatable();
    }

    // -- Wrapping. --

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
