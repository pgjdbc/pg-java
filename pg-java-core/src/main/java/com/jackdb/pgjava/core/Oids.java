package com.jackdb.pgjava.core;

/**
 * Core-owned re-export of the well-known built-in PostgreSQL type OIDs, so layers above core (the
 * JDBC module) can name type OIDs without importing the framing-layer
 * {@link com.jackdb.pgjava.protocol.Oids} directly. Each constant references its protocol
 * counterpart, so the two catalogs cannot drift and the value equality is checked by the compiler
 * (N4.4 / analysis-006 F8: restore the strict {@code jdbc -> core -> protocol} source layering).
 *
 * <p>This is a name/number catalog only; encoding/decoding is the type system's concern.
 */
public final class Oids {

    private Oids() {}

    /** Sentinel for an unspecified/unknown OID (0). */
    public static final int UNSPECIFIED = com.jackdb.pgjava.protocol.Oids.UNSPECIFIED;

    // Booleans and binary.
    public static final int BOOL = com.jackdb.pgjava.protocol.Oids.BOOL;
    public static final int BYTEA = com.jackdb.pgjava.protocol.Oids.BYTEA;

    // Character/text family.
    public static final int CHAR = com.jackdb.pgjava.protocol.Oids.CHAR;
    public static final int NAME = com.jackdb.pgjava.protocol.Oids.NAME;
    public static final int TEXT = com.jackdb.pgjava.protocol.Oids.TEXT;
    public static final int BPCHAR = com.jackdb.pgjava.protocol.Oids.BPCHAR;
    public static final int VARCHAR = com.jackdb.pgjava.protocol.Oids.VARCHAR;

    // Integers and object identifiers.
    public static final int INT8 = com.jackdb.pgjava.protocol.Oids.INT8;
    public static final int INT2 = com.jackdb.pgjava.protocol.Oids.INT2;
    public static final int INT4 = com.jackdb.pgjava.protocol.Oids.INT4;
    public static final int OID = com.jackdb.pgjava.protocol.Oids.OID;

    // Floating point and arbitrary precision.
    public static final int FLOAT4 = com.jackdb.pgjava.protocol.Oids.FLOAT4;
    public static final int FLOAT8 = com.jackdb.pgjava.protocol.Oids.FLOAT8;
    public static final int NUMERIC = com.jackdb.pgjava.protocol.Oids.NUMERIC;
    public static final int MONEY = com.jackdb.pgjava.protocol.Oids.MONEY;

    // JSON and XML.
    public static final int JSON = com.jackdb.pgjava.protocol.Oids.JSON;
    public static final int JSONB = com.jackdb.pgjava.protocol.Oids.JSONB;
    public static final int XML = com.jackdb.pgjava.protocol.Oids.XML;

    // The pseudo-type the server assigns to an untyped literal.
    public static final int UNKNOWN = com.jackdb.pgjava.protocol.Oids.UNKNOWN;

    // A named server-side cursor; the wire value is the cursor's name.
    public static final int REFCURSOR = com.jackdb.pgjava.protocol.Oids.REFCURSOR;
    public static final int REFCURSOR_ARRAY = com.jackdb.pgjava.protocol.Oids.REFCURSOR_ARRAY;

    // UUID.
    public static final int UUID = com.jackdb.pgjava.protocol.Oids.UUID;

    // Date/time.
    public static final int DATE = com.jackdb.pgjava.protocol.Oids.DATE;
    public static final int TIME = com.jackdb.pgjava.protocol.Oids.TIME;
    public static final int TIMETZ = com.jackdb.pgjava.protocol.Oids.TIMETZ;
    public static final int TIMESTAMP = com.jackdb.pgjava.protocol.Oids.TIMESTAMP;
    public static final int TIMESTAMPTZ = com.jackdb.pgjava.protocol.Oids.TIMESTAMPTZ;
    public static final int INTERVAL = com.jackdb.pgjava.protocol.Oids.INTERVAL;

    // Network address types.
    public static final int INET = com.jackdb.pgjava.protocol.Oids.INET;
    public static final int CIDR = com.jackdb.pgjava.protocol.Oids.CIDR;
    public static final int MACADDR = com.jackdb.pgjava.protocol.Oids.MACADDR;
    public static final int MACADDR8 = com.jackdb.pgjava.protocol.Oids.MACADDR8;

    // Bit strings.
    public static final int BIT = com.jackdb.pgjava.protocol.Oids.BIT;
    public static final int VARBIT = com.jackdb.pgjava.protocol.Oids.VARBIT;

    // Geometric types.
    public static final int POINT = com.jackdb.pgjava.protocol.Oids.POINT;
    public static final int LSEG = com.jackdb.pgjava.protocol.Oids.LSEG;
    public static final int PATH = com.jackdb.pgjava.protocol.Oids.PATH;
    public static final int BOX = com.jackdb.pgjava.protocol.Oids.BOX;
    public static final int POLYGON = com.jackdb.pgjava.protocol.Oids.POLYGON;
    public static final int LINE = com.jackdb.pgjava.protocol.Oids.LINE;
    public static final int CIRCLE = com.jackdb.pgjava.protocol.Oids.CIRCLE;

    // Text search.
    public static final int TSVECTOR = com.jackdb.pgjava.protocol.Oids.TSVECTOR;
    public static final int TSQUERY = com.jackdb.pgjava.protocol.Oids.TSQUERY;

    // Pseudo-types: an anonymous row and the "returns nothing" marker of a void function.
    public static final int RECORD = com.jackdb.pgjava.protocol.Oids.RECORD;
    public static final int VOID = com.jackdb.pgjava.protocol.Oids.VOID;

    // Commonly seen array OIDs (the _name form).
    public static final int BOOL_ARRAY = com.jackdb.pgjava.protocol.Oids.BOOL_ARRAY;
    public static final int BYTEA_ARRAY = com.jackdb.pgjava.protocol.Oids.BYTEA_ARRAY;
    public static final int CHAR_ARRAY = com.jackdb.pgjava.protocol.Oids.CHAR_ARRAY;
    public static final int NAME_ARRAY = com.jackdb.pgjava.protocol.Oids.NAME_ARRAY;
    public static final int INT2_ARRAY = com.jackdb.pgjava.protocol.Oids.INT2_ARRAY;
    public static final int INT4_ARRAY = com.jackdb.pgjava.protocol.Oids.INT4_ARRAY;
    public static final int INT8_ARRAY = com.jackdb.pgjava.protocol.Oids.INT8_ARRAY;
    public static final int TEXT_ARRAY = com.jackdb.pgjava.protocol.Oids.TEXT_ARRAY;
    public static final int BPCHAR_ARRAY = com.jackdb.pgjava.protocol.Oids.BPCHAR_ARRAY;
    public static final int VARCHAR_ARRAY = com.jackdb.pgjava.protocol.Oids.VARCHAR_ARRAY;
    public static final int FLOAT4_ARRAY = com.jackdb.pgjava.protocol.Oids.FLOAT4_ARRAY;
    public static final int FLOAT8_ARRAY = com.jackdb.pgjava.protocol.Oids.FLOAT8_ARRAY;
    public static final int OID_ARRAY = com.jackdb.pgjava.protocol.Oids.OID_ARRAY;
    public static final int NUMERIC_ARRAY = com.jackdb.pgjava.protocol.Oids.NUMERIC_ARRAY;
    public static final int UUID_ARRAY = com.jackdb.pgjava.protocol.Oids.UUID_ARRAY;
    public static final int JSON_ARRAY = com.jackdb.pgjava.protocol.Oids.JSON_ARRAY;
    public static final int JSONB_ARRAY = com.jackdb.pgjava.protocol.Oids.JSONB_ARRAY;
    public static final int DATE_ARRAY = com.jackdb.pgjava.protocol.Oids.DATE_ARRAY;
    public static final int TIME_ARRAY = com.jackdb.pgjava.protocol.Oids.TIME_ARRAY;
    public static final int TIMETZ_ARRAY = com.jackdb.pgjava.protocol.Oids.TIMETZ_ARRAY;
    public static final int TIMESTAMP_ARRAY = com.jackdb.pgjava.protocol.Oids.TIMESTAMP_ARRAY;
    public static final int TIMESTAMPTZ_ARRAY = com.jackdb.pgjava.protocol.Oids.TIMESTAMPTZ_ARRAY;
    public static final int INTERVAL_ARRAY = com.jackdb.pgjava.protocol.Oids.INTERVAL_ARRAY;
    public static final int MONEY_ARRAY = com.jackdb.pgjava.protocol.Oids.MONEY_ARRAY;
    public static final int BIT_ARRAY = com.jackdb.pgjava.protocol.Oids.BIT_ARRAY;
    public static final int VARBIT_ARRAY = com.jackdb.pgjava.protocol.Oids.VARBIT_ARRAY;
    public static final int XML_ARRAY = com.jackdb.pgjava.protocol.Oids.XML_ARRAY;
    public static final int POINT_ARRAY = com.jackdb.pgjava.protocol.Oids.POINT_ARRAY;
    public static final int LSEG_ARRAY = com.jackdb.pgjava.protocol.Oids.LSEG_ARRAY;
    public static final int PATH_ARRAY = com.jackdb.pgjava.protocol.Oids.PATH_ARRAY;
    public static final int BOX_ARRAY = com.jackdb.pgjava.protocol.Oids.BOX_ARRAY;
    public static final int POLYGON_ARRAY = com.jackdb.pgjava.protocol.Oids.POLYGON_ARRAY;
    public static final int LINE_ARRAY = com.jackdb.pgjava.protocol.Oids.LINE_ARRAY;
    public static final int CIRCLE_ARRAY = com.jackdb.pgjava.protocol.Oids.CIRCLE_ARRAY;
    public static final int RECORD_ARRAY = com.jackdb.pgjava.protocol.Oids.RECORD_ARRAY;

    // Range types (PG-builtin).
    public static final int INT4RANGE = com.jackdb.pgjava.protocol.Oids.INT4RANGE;
    public static final int NUMRANGE = com.jackdb.pgjava.protocol.Oids.NUMRANGE;
    public static final int TSRANGE = com.jackdb.pgjava.protocol.Oids.TSRANGE;
    public static final int TSTZRANGE = com.jackdb.pgjava.protocol.Oids.TSTZRANGE;
    public static final int DATERANGE = com.jackdb.pgjava.protocol.Oids.DATERANGE;
    public static final int INT8RANGE = com.jackdb.pgjava.protocol.Oids.INT8RANGE;

    // Multirange types (PG14+).
    public static final int INT4MULTIRANGE = com.jackdb.pgjava.protocol.Oids.INT4MULTIRANGE;
    public static final int NUMMULTIRANGE = com.jackdb.pgjava.protocol.Oids.NUMMULTIRANGE;
    public static final int TSMULTIRANGE = com.jackdb.pgjava.protocol.Oids.TSMULTIRANGE;
    public static final int TSTZMULTIRANGE = com.jackdb.pgjava.protocol.Oids.TSTZMULTIRANGE;
    public static final int DATEMULTIRANGE = com.jackdb.pgjava.protocol.Oids.DATEMULTIRANGE;
    public static final int INT8MULTIRANGE = com.jackdb.pgjava.protocol.Oids.INT8MULTIRANGE;
}
