package org.postgresql.client.protocol;

/**
 * Object identifiers (OIDs) of well-known built-in PostgreSQL types.
 *
 * <p>Built-in type OIDs are stable and global across servers, so they are safe to
 * hard-code here. User-defined type OIDs (enums, domains, composites) are assigned
 * per database and must never be cached globally (ADR-0004, ADR-0011); they are
 * resolved per connection and are intentionally absent from this catalog.
 *
 * <p>This is the framing-layer name/number catalog only; how each type is encoded
 * and decoded is the type system's concern (Phase 10).
 */
public final class Oids {

    private Oids() {}

    /** Sentinel for an unspecified/unknown OID (0). */
    public static final int UNSPECIFIED = 0;

    // Booleans and binary.
    public static final int BOOL = 16;
    public static final int BYTEA = 17;

    // Character/text family.
    public static final int CHAR = 18;
    public static final int NAME = 19;
    public static final int TEXT = 25;
    public static final int BPCHAR = 1042;
    public static final int VARCHAR = 1043;

    // Integers and object identifiers.
    public static final int INT8 = 20;
    public static final int INT2 = 21;
    public static final int INT4 = 23;
    public static final int OID = 26;

    // Floating point and arbitrary precision.
    public static final int FLOAT4 = 700;
    public static final int FLOAT8 = 701;
    public static final int NUMERIC = 1700;
    public static final int MONEY = 790;

    // JSON and XML.
    public static final int JSON = 114;
    public static final int JSONB = 3802;
    public static final int XML = 142;

    // The pseudo-type the server assigns to an untyped literal.
    public static final int UNKNOWN = 705;

    // A named server-side cursor. The wire value is the cursor's name (text); JDBC surfaces it as a
    // ResultSet that FETCHes from that cursor (see PgResultSet.getObject).
    public static final int REFCURSOR = 1790;
    public static final int REFCURSOR_ARRAY = 2201;

    // UUID.
    public static final int UUID = 2950;

    // Date/time.
    public static final int DATE = 1082;
    public static final int TIME = 1083;
    public static final int TIMETZ = 1266;
    public static final int TIMESTAMP = 1114;
    public static final int TIMESTAMPTZ = 1184;
    public static final int INTERVAL = 1186;

    // Network address types.
    public static final int INET = 869;
    public static final int CIDR = 650;
    public static final int MACADDR = 829;
    public static final int MACADDR8 = 774;

    // Bit strings.
    public static final int BIT = 1560;
    public static final int VARBIT = 1562;

    // Geometric types.
    public static final int POINT = 600;
    public static final int LSEG = 601;
    public static final int PATH = 602;
    public static final int BOX = 603;
    public static final int POLYGON = 604;
    public static final int LINE = 628;
    public static final int CIRCLE = 718;

    // Text search.
    public static final int TSVECTOR = 3614;
    public static final int TSQUERY = 3615;

    // Pseudo-types: an anonymous row (e.g. a bare ROW(...) or a record-returning function) and the
    // "returns nothing" marker of a void function.
    public static final int RECORD = 2249;
    public static final int VOID = 2278;

    // Commonly seen array OIDs (the _name form). The element OID for each is resolved by
    // ArrayCodecs; built-in array OIDs are global and stable.
    public static final int BOOL_ARRAY = 1000;
    public static final int BYTEA_ARRAY = 1001;
    public static final int CHAR_ARRAY = 1002;
    public static final int NAME_ARRAY = 1003;
    public static final int INT2_ARRAY = 1005;
    public static final int INT4_ARRAY = 1007;
    public static final int INT8_ARRAY = 1016;
    public static final int TEXT_ARRAY = 1009;
    public static final int BPCHAR_ARRAY = 1014;
    public static final int VARCHAR_ARRAY = 1015;
    public static final int FLOAT4_ARRAY = 1021;
    public static final int FLOAT8_ARRAY = 1022;
    public static final int OID_ARRAY = 1028;
    public static final int NUMERIC_ARRAY = 1231;
    public static final int UUID_ARRAY = 2951;
    public static final int JSON_ARRAY = 199;
    public static final int JSONB_ARRAY = 3807;
    public static final int DATE_ARRAY = 1182;
    public static final int TIME_ARRAY = 1183;
    public static final int TIMETZ_ARRAY = 1270;
    public static final int TIMESTAMP_ARRAY = 1115;
    public static final int TIMESTAMPTZ_ARRAY = 1185;
    public static final int INTERVAL_ARRAY = 1187;
    public static final int MONEY_ARRAY = 791;
    public static final int BIT_ARRAY = 1561;
    public static final int VARBIT_ARRAY = 1563;
    public static final int XML_ARRAY = 143;
    public static final int POINT_ARRAY = 1017;
    public static final int LSEG_ARRAY = 1018;
    public static final int PATH_ARRAY = 1019;
    public static final int BOX_ARRAY = 1020;
    public static final int POLYGON_ARRAY = 1027;
    public static final int LINE_ARRAY = 629;
    public static final int CIRCLE_ARRAY = 719;
    public static final int RECORD_ARRAY = 2287;

    // Range types (PG-builtin). The element ("subtype") OID is resolved by RangeCodecs.
    public static final int INT4RANGE = 3904;
    public static final int NUMRANGE = 3906;
    public static final int TSRANGE = 3908;
    public static final int TSTZRANGE = 3910;
    public static final int DATERANGE = 3912;
    public static final int INT8RANGE = 3926;

    // Multirange types (PG14+).
    public static final int INT4MULTIRANGE = 4451;
    public static final int NUMMULTIRANGE = 4532;
    public static final int TSMULTIRANGE = 4533;
    public static final int TSTZMULTIRANGE = 4534;
    public static final int DATEMULTIRANGE = 4535;
    public static final int INT8MULTIRANGE = 4536;
}
