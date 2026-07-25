package org.postgresql.client.core;

/**
 * Core-owned re-export of the well-known built-in PostgreSQL type OIDs, so layers above core (the
 * JDBC module) can name type OIDs without importing the framing-layer
 * {@link org.postgresql.client.protocol.Oids} directly. Each constant references its protocol
 * counterpart, so the two catalogs cannot drift and the value equality is checked by the compiler
 * (N4.4 / analysis-006 F8: restore the strict {@code jdbc -> core -> protocol} source layering).
 *
 * <p>This is a name/number catalog only; encoding/decoding is the type system's concern.
 */
public final class Oids {

    private Oids() {}

    /** Sentinel for an unspecified/unknown OID (0). */
    public static final int UNSPECIFIED = org.postgresql.client.protocol.Oids.UNSPECIFIED;

    // Booleans and binary.
    public static final int BOOL = org.postgresql.client.protocol.Oids.BOOL;
    public static final int BYTEA = org.postgresql.client.protocol.Oids.BYTEA;

    // Character/text family.
    public static final int CHAR = org.postgresql.client.protocol.Oids.CHAR;
    public static final int NAME = org.postgresql.client.protocol.Oids.NAME;
    public static final int TEXT = org.postgresql.client.protocol.Oids.TEXT;
    public static final int BPCHAR = org.postgresql.client.protocol.Oids.BPCHAR;
    public static final int VARCHAR = org.postgresql.client.protocol.Oids.VARCHAR;

    // Integers and object identifiers.
    public static final int INT8 = org.postgresql.client.protocol.Oids.INT8;
    public static final int INT2 = org.postgresql.client.protocol.Oids.INT2;
    public static final int INT4 = org.postgresql.client.protocol.Oids.INT4;
    public static final int OID = org.postgresql.client.protocol.Oids.OID;

    // Floating point and arbitrary precision.
    public static final int FLOAT4 = org.postgresql.client.protocol.Oids.FLOAT4;
    public static final int FLOAT8 = org.postgresql.client.protocol.Oids.FLOAT8;
    public static final int NUMERIC = org.postgresql.client.protocol.Oids.NUMERIC;
    public static final int MONEY = org.postgresql.client.protocol.Oids.MONEY;

    // JSON and XML.
    public static final int JSON = org.postgresql.client.protocol.Oids.JSON;
    public static final int JSONB = org.postgresql.client.protocol.Oids.JSONB;
    public static final int XML = org.postgresql.client.protocol.Oids.XML;

    // The pseudo-type the server assigns to an untyped literal.
    public static final int UNKNOWN = org.postgresql.client.protocol.Oids.UNKNOWN;

    // A named server-side cursor; the wire value is the cursor's name.
    public static final int REFCURSOR = org.postgresql.client.protocol.Oids.REFCURSOR;
    public static final int REFCURSOR_ARRAY = org.postgresql.client.protocol.Oids.REFCURSOR_ARRAY;

    // UUID.
    public static final int UUID = org.postgresql.client.protocol.Oids.UUID;

    // Date/time.
    public static final int DATE = org.postgresql.client.protocol.Oids.DATE;
    public static final int TIME = org.postgresql.client.protocol.Oids.TIME;
    public static final int TIMETZ = org.postgresql.client.protocol.Oids.TIMETZ;
    public static final int TIMESTAMP = org.postgresql.client.protocol.Oids.TIMESTAMP;
    public static final int TIMESTAMPTZ = org.postgresql.client.protocol.Oids.TIMESTAMPTZ;
    public static final int INTERVAL = org.postgresql.client.protocol.Oids.INTERVAL;

    // Network address types.
    public static final int INET = org.postgresql.client.protocol.Oids.INET;
    public static final int CIDR = org.postgresql.client.protocol.Oids.CIDR;
    public static final int MACADDR = org.postgresql.client.protocol.Oids.MACADDR;
    public static final int MACADDR8 = org.postgresql.client.protocol.Oids.MACADDR8;

    // Bit strings.
    public static final int BIT = org.postgresql.client.protocol.Oids.BIT;
    public static final int VARBIT = org.postgresql.client.protocol.Oids.VARBIT;

    // Geometric types.
    public static final int POINT = org.postgresql.client.protocol.Oids.POINT;
    public static final int LSEG = org.postgresql.client.protocol.Oids.LSEG;
    public static final int PATH = org.postgresql.client.protocol.Oids.PATH;
    public static final int BOX = org.postgresql.client.protocol.Oids.BOX;
    public static final int POLYGON = org.postgresql.client.protocol.Oids.POLYGON;
    public static final int LINE = org.postgresql.client.protocol.Oids.LINE;
    public static final int CIRCLE = org.postgresql.client.protocol.Oids.CIRCLE;

    // Text search.
    public static final int TSVECTOR = org.postgresql.client.protocol.Oids.TSVECTOR;
    public static final int TSQUERY = org.postgresql.client.protocol.Oids.TSQUERY;

    // Pseudo-types: an anonymous row and the "returns nothing" marker of a void function.
    public static final int RECORD = org.postgresql.client.protocol.Oids.RECORD;
    public static final int VOID = org.postgresql.client.protocol.Oids.VOID;

    // Commonly seen array OIDs (the _name form).
    public static final int BOOL_ARRAY = org.postgresql.client.protocol.Oids.BOOL_ARRAY;
    public static final int BYTEA_ARRAY = org.postgresql.client.protocol.Oids.BYTEA_ARRAY;
    public static final int CHAR_ARRAY = org.postgresql.client.protocol.Oids.CHAR_ARRAY;
    public static final int NAME_ARRAY = org.postgresql.client.protocol.Oids.NAME_ARRAY;
    public static final int INT2_ARRAY = org.postgresql.client.protocol.Oids.INT2_ARRAY;
    public static final int INT4_ARRAY = org.postgresql.client.protocol.Oids.INT4_ARRAY;
    public static final int INT8_ARRAY = org.postgresql.client.protocol.Oids.INT8_ARRAY;
    public static final int TEXT_ARRAY = org.postgresql.client.protocol.Oids.TEXT_ARRAY;
    public static final int BPCHAR_ARRAY = org.postgresql.client.protocol.Oids.BPCHAR_ARRAY;
    public static final int VARCHAR_ARRAY = org.postgresql.client.protocol.Oids.VARCHAR_ARRAY;
    public static final int FLOAT4_ARRAY = org.postgresql.client.protocol.Oids.FLOAT4_ARRAY;
    public static final int FLOAT8_ARRAY = org.postgresql.client.protocol.Oids.FLOAT8_ARRAY;
    public static final int OID_ARRAY = org.postgresql.client.protocol.Oids.OID_ARRAY;
    public static final int NUMERIC_ARRAY = org.postgresql.client.protocol.Oids.NUMERIC_ARRAY;
    public static final int UUID_ARRAY = org.postgresql.client.protocol.Oids.UUID_ARRAY;
    public static final int JSON_ARRAY = org.postgresql.client.protocol.Oids.JSON_ARRAY;
    public static final int JSONB_ARRAY = org.postgresql.client.protocol.Oids.JSONB_ARRAY;
    public static final int DATE_ARRAY = org.postgresql.client.protocol.Oids.DATE_ARRAY;
    public static final int TIME_ARRAY = org.postgresql.client.protocol.Oids.TIME_ARRAY;
    public static final int TIMETZ_ARRAY = org.postgresql.client.protocol.Oids.TIMETZ_ARRAY;
    public static final int TIMESTAMP_ARRAY = org.postgresql.client.protocol.Oids.TIMESTAMP_ARRAY;
    public static final int TIMESTAMPTZ_ARRAY = org.postgresql.client.protocol.Oids.TIMESTAMPTZ_ARRAY;
    public static final int INTERVAL_ARRAY = org.postgresql.client.protocol.Oids.INTERVAL_ARRAY;
    public static final int MONEY_ARRAY = org.postgresql.client.protocol.Oids.MONEY_ARRAY;
    public static final int BIT_ARRAY = org.postgresql.client.protocol.Oids.BIT_ARRAY;
    public static final int VARBIT_ARRAY = org.postgresql.client.protocol.Oids.VARBIT_ARRAY;
    public static final int XML_ARRAY = org.postgresql.client.protocol.Oids.XML_ARRAY;
    public static final int POINT_ARRAY = org.postgresql.client.protocol.Oids.POINT_ARRAY;
    public static final int LSEG_ARRAY = org.postgresql.client.protocol.Oids.LSEG_ARRAY;
    public static final int PATH_ARRAY = org.postgresql.client.protocol.Oids.PATH_ARRAY;
    public static final int BOX_ARRAY = org.postgresql.client.protocol.Oids.BOX_ARRAY;
    public static final int POLYGON_ARRAY = org.postgresql.client.protocol.Oids.POLYGON_ARRAY;
    public static final int LINE_ARRAY = org.postgresql.client.protocol.Oids.LINE_ARRAY;
    public static final int CIRCLE_ARRAY = org.postgresql.client.protocol.Oids.CIRCLE_ARRAY;
    public static final int RECORD_ARRAY = org.postgresql.client.protocol.Oids.RECORD_ARRAY;

    // Range types (PG-builtin).
    public static final int INT4RANGE = org.postgresql.client.protocol.Oids.INT4RANGE;
    public static final int NUMRANGE = org.postgresql.client.protocol.Oids.NUMRANGE;
    public static final int TSRANGE = org.postgresql.client.protocol.Oids.TSRANGE;
    public static final int TSTZRANGE = org.postgresql.client.protocol.Oids.TSTZRANGE;
    public static final int DATERANGE = org.postgresql.client.protocol.Oids.DATERANGE;
    public static final int INT8RANGE = org.postgresql.client.protocol.Oids.INT8RANGE;

    // Multirange types (PG14+).
    public static final int INT4MULTIRANGE = org.postgresql.client.protocol.Oids.INT4MULTIRANGE;
    public static final int NUMMULTIRANGE = org.postgresql.client.protocol.Oids.NUMMULTIRANGE;
    public static final int TSMULTIRANGE = org.postgresql.client.protocol.Oids.TSMULTIRANGE;
    public static final int TSTZMULTIRANGE = org.postgresql.client.protocol.Oids.TSTZMULTIRANGE;
    public static final int DATEMULTIRANGE = org.postgresql.client.protocol.Oids.DATEMULTIRANGE;
    public static final int INT8MULTIRANGE = org.postgresql.client.protocol.Oids.INT8MULTIRANGE;
}
