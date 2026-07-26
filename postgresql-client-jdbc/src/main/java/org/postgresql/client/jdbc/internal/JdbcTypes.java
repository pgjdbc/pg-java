package org.postgresql.client.jdbc.internal;

import java.sql.Types;
import org.postgresql.client.core.Oids;

/**
 * Maps PostgreSQL type OIDs to JDBC {@link Types} codes, type names, and Java class names (C23.9).
 *
 * <p>Only built-in OIDs are mapped here; they are global and stable (ADR-0004). Unknown OIDs fall
 * back to {@link Types#OTHER} and a generic type name, which keeps the driver usable for
 * user-defined types via the text/raw path.
 */
public final class JdbcTypes {

    private JdbcTypes() {}

    /** The JDBC {@link Types} code for a column of the given type OID. */
    public static int sqlType(int oid) {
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
            case Oids.REFCURSOR -> Types.REF_CURSOR;
            default -> arrayElementOid(oid) != Oids.UNSPECIFIED ? Types.ARRAY : Types.OTHER;
        };
    }

    /**
     * The element type OID for a built-in array OID, or {@link Oids#UNSPECIFIED} if {@code oid} is
     * not a known array type. Used to recognize array columns and to describe their element type.
     */
    public static int arrayElementOid(int oid) {
        return switch (oid) {
            case Oids.BOOL_ARRAY -> Oids.BOOL;
            case Oids.BYTEA_ARRAY -> Oids.BYTEA;
            case Oids.CHAR_ARRAY -> Oids.CHAR;
            case Oids.NAME_ARRAY -> Oids.NAME;
            case Oids.INT2_ARRAY -> Oids.INT2;
            case Oids.INT4_ARRAY -> Oids.INT4;
            case Oids.INT8_ARRAY -> Oids.INT8;
            case Oids.OID_ARRAY -> Oids.OID;
            case Oids.TEXT_ARRAY -> Oids.TEXT;
            case Oids.BPCHAR_ARRAY -> Oids.BPCHAR;
            case Oids.VARCHAR_ARRAY -> Oids.VARCHAR;
            case Oids.FLOAT4_ARRAY -> Oids.FLOAT4;
            case Oids.FLOAT8_ARRAY -> Oids.FLOAT8;
            case Oids.NUMERIC_ARRAY -> Oids.NUMERIC;
            case Oids.UUID_ARRAY -> Oids.UUID;
            case Oids.JSON_ARRAY -> Oids.JSON;
            case Oids.JSONB_ARRAY -> Oids.JSONB;
            case Oids.DATE_ARRAY -> Oids.DATE;
            case Oids.TIME_ARRAY -> Oids.TIME;
            case Oids.TIMETZ_ARRAY -> Oids.TIMETZ;
            case Oids.TIMESTAMP_ARRAY -> Oids.TIMESTAMP;
            case Oids.TIMESTAMPTZ_ARRAY -> Oids.TIMESTAMPTZ;
            case Oids.INTERVAL_ARRAY -> Oids.INTERVAL;
            default -> Oids.UNSPECIFIED;
        };
    }

    /**
     * The built-in array type OID whose element type is {@code elementOid}, or
     * {@link Oids#UNSPECIFIED} if none is known. The inverse of {@link #arrayElementOid}; used to
     * declare an array parameter's type when its elements cannot infer one (an all-null or empty
     * {@code createArrayOf} array).
     */
    public static int arrayOidForElement(int elementOid) {
        return switch (elementOid) {
            case Oids.BOOL -> Oids.BOOL_ARRAY;
            case Oids.BYTEA -> Oids.BYTEA_ARRAY;
            case Oids.CHAR -> Oids.CHAR_ARRAY;
            case Oids.NAME -> Oids.NAME_ARRAY;
            case Oids.INT2 -> Oids.INT2_ARRAY;
            case Oids.INT4 -> Oids.INT4_ARRAY;
            case Oids.INT8 -> Oids.INT8_ARRAY;
            case Oids.OID -> Oids.OID_ARRAY;
            case Oids.TEXT -> Oids.TEXT_ARRAY;
            case Oids.BPCHAR -> Oids.BPCHAR_ARRAY;
            case Oids.VARCHAR -> Oids.VARCHAR_ARRAY;
            case Oids.FLOAT4 -> Oids.FLOAT4_ARRAY;
            case Oids.FLOAT8 -> Oids.FLOAT8_ARRAY;
            case Oids.NUMERIC -> Oids.NUMERIC_ARRAY;
            case Oids.UUID -> Oids.UUID_ARRAY;
            case Oids.JSON -> Oids.JSON_ARRAY;
            case Oids.JSONB -> Oids.JSONB_ARRAY;
            case Oids.DATE -> Oids.DATE_ARRAY;
            case Oids.TIME -> Oids.TIME_ARRAY;
            case Oids.TIMETZ -> Oids.TIMETZ_ARRAY;
            case Oids.TIMESTAMP -> Oids.TIMESTAMP_ARRAY;
            case Oids.TIMESTAMPTZ -> Oids.TIMESTAMPTZ_ARRAY;
            case Oids.INTERVAL -> Oids.INTERVAL_ARRAY;
            default -> Oids.UNSPECIFIED;
        };
    }

    /** The PostgreSQL type name reported for a type OID (for {@code getColumnTypeName}). */
    public static String typeName(int oid) {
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
            case Oids.POINT -> "point";
            case Oids.LINE -> "line";
            case Oids.LSEG -> "lseg";
            case Oids.BOX -> "box";
            case Oids.PATH -> "path";
            case Oids.POLYGON -> "polygon";
            case Oids.CIRCLE -> "circle";
            case Oids.INET -> "inet";
            case Oids.CIDR -> "cidr";
            case Oids.MACADDR -> "macaddr";
            case Oids.MACADDR8 -> "macaddr8";
            case Oids.BIT -> "bit";
            case Oids.VARBIT -> "varbit";
            case Oids.INT4RANGE -> "int4range";
            case Oids.INT8RANGE -> "int8range";
            case Oids.NUMRANGE -> "numrange";
            case Oids.DATERANGE -> "daterange";
            case Oids.TSRANGE -> "tsrange";
            case Oids.TSTZRANGE -> "tstzrange";
            case Oids.INT4MULTIRANGE -> "int4multirange";
            case Oids.INT8MULTIRANGE -> "int8multirange";
            case Oids.NUMMULTIRANGE -> "nummultirange";
            case Oids.DATEMULTIRANGE -> "datemultirange";
            case Oids.TSMULTIRANGE -> "tsmultirange";
            case Oids.TSTZMULTIRANGE -> "tstzmultirange";
            default -> {
                int element = arrayElementOid(oid);
                yield element != Oids.UNSPECIFIED ? "_" + typeName(element) : "unknown";
            }
        };
    }

    /**
     * The element type OID for a {@code Connection.createArrayOf} type name (best-effort), accepting
     * PostgreSQL spellings and common SQL aliases; {@link Oids#UNSPECIFIED} for an unrecognized name.
     * A leading underscore (the PostgreSQL array-type spelling) is ignored.
     */
    public static int oidForName(String typeName) {
        String name = typeName.toLowerCase(java.util.Locale.ROOT).trim();
        if (name.startsWith("_")) {
            name = name.substring(1);
        }
        return switch (name) {
            case "bool", "boolean" -> Oids.BOOL;
            case "bytea" -> Oids.BYTEA;
            case "char" -> Oids.CHAR;
            case "name" -> Oids.NAME;
            case "int2", "smallint" -> Oids.INT2;
            case "int4", "int", "integer" -> Oids.INT4;
            case "int8", "bigint" -> Oids.INT8;
            case "oid" -> Oids.OID;
            case "text" -> Oids.TEXT;
            case "bpchar" -> Oids.BPCHAR;
            case "varchar" -> Oids.VARCHAR;
            case "float4", "real" -> Oids.FLOAT4;
            case "float8", "double", "double precision" -> Oids.FLOAT8;
            case "numeric", "decimal" -> Oids.NUMERIC;
            case "uuid" -> Oids.UUID;
            case "json" -> Oids.JSON;
            case "jsonb" -> Oids.JSONB;
            case "date" -> Oids.DATE;
            case "time" -> Oids.TIME;
            case "timetz" -> Oids.TIMETZ;
            case "timestamp" -> Oids.TIMESTAMP;
            case "timestamptz" -> Oids.TIMESTAMPTZ;
            case "interval" -> Oids.INTERVAL;
            default -> Oids.UNSPECIFIED;
        };
    }

    /**
     * The PostgreSQL type OID to declare for a {@link Types} code (used by {@code setNull} to send a
     * typed NULL). An unmapped or genuinely untyped code yields {@link Oids#UNSPECIFIED}, leaving
     * the type to server inference.
     */
    public static int oidForSqlType(int sqlType) {
        return switch (sqlType) {
            case Types.BIT, Types.BOOLEAN -> Oids.BOOL;
            case Types.TINYINT, Types.SMALLINT -> Oids.INT2;
            case Types.INTEGER -> Oids.INT4;
            case Types.BIGINT -> Oids.INT8;
            case Types.REAL -> Oids.FLOAT4;
            case Types.FLOAT, Types.DOUBLE -> Oids.FLOAT8;
            case Types.NUMERIC, Types.DECIMAL -> Oids.NUMERIC;
            case Types.CHAR -> Oids.BPCHAR;
            case Types.VARCHAR, Types.LONGVARCHAR -> Oids.VARCHAR;
            case Types.DATE -> Oids.DATE;
            case Types.TIME -> Oids.TIME;
            case Types.TIME_WITH_TIMEZONE -> Oids.TIMETZ;
            case Types.TIMESTAMP -> Oids.TIMESTAMP;
            case Types.TIMESTAMP_WITH_TIMEZONE -> Oids.TIMESTAMPTZ;
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> Oids.BYTEA;
            default -> Oids.UNSPECIFIED;
        };
    }

    /** The Java class name reported for a type OID (for {@code getColumnClassName}). */
    public static String className(int oid) {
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
    public static boolean isSigned(int oid) {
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
    public static int precision(int oid, int typeModifier) {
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
    public static int scale(int oid, int typeModifier) {
        if (oid == Oids.NUMERIC && typeModifier >= 4) {
            return (typeModifier - 4) & 0xFFFF;
        }
        return 0;
    }
}
