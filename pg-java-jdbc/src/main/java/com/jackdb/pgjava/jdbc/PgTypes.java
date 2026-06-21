package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.protocol.Oids;
import java.sql.Types;

/**
 * Maps PostgreSQL type OIDs to JDBC {@link Types} codes, type names, and Java class names (C23.9).
 *
 * <p>Only built-in OIDs are mapped here; they are global and stable (ADR-0004). Unknown OIDs fall
 * back to {@link Types#OTHER} and a generic type name, which keeps the driver usable for
 * user-defined types via the text/raw path.
 */
final class PgTypes {

    private PgTypes() {}

    /** The JDBC {@link Types} code for a column of the given type OID. */
    static int sqlType(int oid) {
        return switch (oid) {
            case Oids.BOOL -> Types.BOOLEAN;
            case Oids.BYTEA -> Types.BINARY;
            case Oids.INT2 -> Types.SMALLINT;
            case Oids.INT4, Oids.OID -> Types.INTEGER;
            case Oids.INT8 -> Types.BIGINT;
            case Oids.FLOAT4 -> Types.REAL;
            case Oids.FLOAT8 -> Types.DOUBLE;
            case Oids.NUMERIC -> Types.NUMERIC;
            case Oids.CHAR, Oids.BPCHAR -> Types.CHAR;
            case Oids.VARCHAR, Oids.NAME -> Types.VARCHAR;
            case Oids.TEXT, Oids.JSON, Oids.JSONB, Oids.XML -> Types.VARCHAR;
            case Oids.DATE -> Types.DATE;
            case Oids.TIME -> Types.TIME;
            case Oids.TIMETZ -> Types.TIME_WITH_TIMEZONE;
            case Oids.TIMESTAMP -> Types.TIMESTAMP;
            case Oids.TIMESTAMPTZ -> Types.TIMESTAMP_WITH_TIMEZONE;
            case Oids.BIT -> Types.BIT;
            case Oids.VARBIT -> Types.OTHER;
            case Oids.UUID -> Types.OTHER;
            case Oids.BOOL_ARRAY,
                    Oids.BYTEA_ARRAY,
                    Oids.INT2_ARRAY,
                    Oids.INT4_ARRAY,
                    Oids.INT8_ARRAY,
                    Oids.TEXT_ARRAY,
                    Oids.VARCHAR_ARRAY,
                    Oids.FLOAT4_ARRAY,
                    Oids.FLOAT8_ARRAY,
                    Oids.NUMERIC_ARRAY,
                    Oids.UUID_ARRAY -> Types.ARRAY;
            default -> Types.OTHER;
        };
    }

    /** The PostgreSQL type name reported for a type OID (for {@code getColumnTypeName}). */
    static String typeName(int oid) {
        return switch (oid) {
            case Oids.BOOL -> "bool";
            case Oids.BYTEA -> "bytea";
            case Oids.CHAR -> "char";
            case Oids.NAME -> "name";
            case Oids.INT8 -> "int8";
            case Oids.INT2 -> "int2";
            case Oids.INT4 -> "int4";
            case Oids.OID -> "oid";
            case Oids.TEXT -> "text";
            case Oids.BPCHAR -> "bpchar";
            case Oids.VARCHAR -> "varchar";
            case Oids.FLOAT4 -> "float4";
            case Oids.FLOAT8 -> "float8";
            case Oids.NUMERIC -> "numeric";
            case Oids.MONEY -> "money";
            case Oids.JSON -> "json";
            case Oids.JSONB -> "jsonb";
            case Oids.XML -> "xml";
            case Oids.UUID -> "uuid";
            case Oids.DATE -> "date";
            case Oids.TIME -> "time";
            case Oids.TIMETZ -> "timetz";
            case Oids.TIMESTAMP -> "timestamp";
            case Oids.TIMESTAMPTZ -> "timestamptz";
            case Oids.INTERVAL -> "interval";
            case Oids.INET -> "inet";
            case Oids.CIDR -> "cidr";
            case Oids.MACADDR -> "macaddr";
            case Oids.MACADDR8 -> "macaddr8";
            case Oids.BIT -> "bit";
            case Oids.VARBIT -> "varbit";
            default -> "unknown";
        };
    }

    /** The Java class name reported for a type OID (for {@code getColumnClassName}). */
    static String className(int oid) {
        return switch (sqlType(oid)) {
            case Types.BOOLEAN, Types.BIT -> Boolean.class.getName();
            case Types.SMALLINT -> Integer.class.getName();
            case Types.INTEGER -> Integer.class.getName();
            case Types.BIGINT -> Long.class.getName();
            case Types.REAL -> Float.class.getName();
            case Types.DOUBLE -> Double.class.getName();
            case Types.NUMERIC -> java.math.BigDecimal.class.getName();
            case Types.CHAR, Types.VARCHAR -> String.class.getName();
            case Types.BINARY -> "[B";
            case Types.DATE -> java.time.LocalDate.class.getName();
            case Types.TIME -> java.time.LocalTime.class.getName();
            case Types.TIME_WITH_TIMEZONE -> java.time.OffsetTime.class.getName();
            case Types.TIMESTAMP -> java.time.LocalDateTime.class.getName();
            case Types.TIMESTAMP_WITH_TIMEZONE -> java.time.OffsetDateTime.class.getName();
            case Types.ARRAY -> java.sql.Array.class.getName();
            default -> String.class.getName();
        };
    }

    /** Whether the type is a signed number (for {@code ResultSetMetaData.isSigned}). */
    static boolean isSigned(int oid) {
        return switch (oid) {
            case Oids.INT2, Oids.INT4, Oids.INT8, Oids.FLOAT4, Oids.FLOAT8, Oids.NUMERIC, Oids.MONEY -> true;
            default -> false;
        };
    }

    /**
     * The declared precision for a type given its modifier, or 0 when not applicable. For
     * {@code varchar}/{@code bpchar} the modifier carries the length plus a 4-byte header; for
     * {@code numeric} the high half of the adjusted modifier carries the precision.
     */
    static int precision(int oid, int typeModifier) {
        return switch (oid) {
            case Oids.VARCHAR, Oids.BPCHAR -> typeModifier >= 4 ? typeModifier - 4 : 0;
            case Oids.NUMERIC -> typeModifier >= 4 ? ((typeModifier - 4) >> 16) & 0xFFFF : 0;
            case Oids.INT2 -> 5;
            case Oids.INT4 -> 10;
            case Oids.INT8 -> 19;
            case Oids.FLOAT4 -> 8;
            case Oids.FLOAT8 -> 17;
            default -> 0;
        };
    }

    /** The declared scale for a type given its modifier, or 0 when not applicable. */
    static int scale(int oid, int typeModifier) {
        if (oid == Oids.NUMERIC && typeModifier >= 4) {
            return (typeModifier - 4) & 0xFFFF;
        }
        return 0;
    }
}
