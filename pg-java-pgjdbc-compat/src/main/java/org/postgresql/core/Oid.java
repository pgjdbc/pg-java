package org.postgresql.core;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * Constants for the well-known backend type OIDs, re-implemented for source/binary compatibility
 * with {@code org.postgresql.core.Oid}. The values are PostgreSQL system-catalog OIDs; application
 * and test-suite code references these constants (for example {@code Oid.BOOL}) and the
 * name/number helpers directly, so this class mirrors the pgjdbc constant identifiers and values so
 * that code compiles and runs unchanged.
 */
public class Oid {
    public static final int UNSPECIFIED = 0;
    public static final int INT2 = 21;
    public static final int INT2_ARRAY = 1005;
    public static final int INT4 = 23;
    public static final int INT4_ARRAY = 1007;
    public static final int INT8 = 20;
    public static final int INT8_ARRAY = 1016;
    public static final int TEXT = 25;
    public static final int TEXT_ARRAY = 1009;
    public static final int NUMERIC = 1700;
    public static final int NUMERIC_ARRAY = 1231;
    public static final int FLOAT4 = 700;
    public static final int FLOAT4_ARRAY = 1021;
    public static final int FLOAT8 = 701;
    public static final int FLOAT8_ARRAY = 1022;
    public static final int BOOL = 16;
    public static final int BOOL_ARRAY = 1000;
    public static final int DATE = 1082;
    public static final int DATE_ARRAY = 1182;
    public static final int TIME = 1083;
    public static final int TIME_ARRAY = 1183;
    public static final int TIMETZ = 1266;
    public static final int TIMETZ_ARRAY = 1270;
    public static final int TIMESTAMP = 1114;
    public static final int TIMESTAMP_ARRAY = 1115;
    public static final int TIMESTAMPTZ = 1184;
    public static final int TIMESTAMPTZ_ARRAY = 1185;
    public static final int BYTEA = 17;
    public static final int BYTEA_ARRAY = 1001;
    public static final int VARCHAR = 1043;
    public static final int VARCHAR_ARRAY = 1015;
    public static final int OID = 26;
    public static final int OID_ARRAY = 1028;
    public static final int BPCHAR = 1042;
    public static final int BPCHAR_ARRAY = 1014;
    public static final int MONEY = 790;
    public static final int MONEY_ARRAY = 791;
    public static final int NAME = 19;
    public static final int NAME_ARRAY = 1003;
    public static final int BIT = 1560;
    public static final int BIT_ARRAY = 1561;
    public static final int VOID = 2278;
    public static final int INTERVAL = 1186;
    public static final int INTERVAL_ARRAY = 1187;
    public static final int CHAR = 18; // This is not char(N), this is "char" a single byte type.
    public static final int CHAR_ARRAY = 1002;
    public static final int VARBIT = 1562;
    public static final int VARBIT_ARRAY = 1563;
    public static final int UUID = 2950;
    public static final int UUID_ARRAY = 2951;
    public static final int XML = 142;
    public static final int XML_ARRAY = 143;
    public static final int POINT = 600;
    public static final int POINT_ARRAY = 1017;
    public static final int BOX = 603;
    public static final int BOX_ARRAY = 1020;
    public static final int JSONB = 3802;
    public static final int JSONB_ARRAY = 3807;
    public static final int JSON = 114;
    public static final int JSON_ARRAY = 199;
    public static final int REFCURSOR = 1790;
    public static final int REFCURSOR_ARRAY = 2201;
    public static final int REF_CURSOR = REFCURSOR;
    public static final int REF_CURSOR_ARRAY = REFCURSOR_ARRAY;
    public static final int LINE = 628;
    public static final int LINE_ARRAY = 629;
    public static final int LSEG = 601;
    public static final int LSEG_ARRAY = 1018;
    public static final int PATH = 602;
    public static final int PATH_ARRAY = 1019;
    public static final int POLYGON = 604;
    public static final int POLYGON_ARRAY = 1027;
    public static final int CIRCLE = 718;
    public static final int CIRCLE_ARRAY = 719;
    public static final int CIDR = 650;
    public static final int INET = 869;
    public static final int MACADDR = 829;
    public static final int MACADDR8 = 774;
    public static final int TSVECTOR = 3614;
    public static final int TSQUERY = 3615;
    public static final int RECORD = 2249;
    public static final int RECORD_ARRAY = 2287;

    private static final Map<Integer, String> OID_TO_NAME = new HashMap<>(150);
    private static final Map<String, Integer> NAME_TO_OID = new HashMap<>(150);

    static {
        for (Field field : Oid.class.getFields()) {
            if (field.getType() != Integer.TYPE) {
                continue;
            }
            try {
                int value = field.getInt(null);
                OID_TO_NAME.put(value, field.getName());
                NAME_TO_OID.put(field.getName(), value);
            } catch (IllegalAccessException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /**
     * Returns the constant name for an OID, or {@code <unknown:oid>} if none is known.
     *
     * @param oid the type OID
     * @return the name of the type
     */
    public static String toString(int oid) {
        String name = OID_TO_NAME.get(oid);
        return name != null ? name : "<unknown:" + oid + ">";
    }

    /**
     * Resolves an OID from either a numeric string or a known type name.
     *
     * @param oid the type name or numeric OID
     * @return the type OID
     * @throws PSQLException if {@code oid} is neither a known type name nor a number
     */
    public static int valueOf(String oid) throws PSQLException {
        if (oid.length() > 0 && !Character.isDigit(oid.charAt(0))) {
            Integer id = NAME_TO_OID.get(oid);
            if (id == null) {
                id = NAME_TO_OID.get(oid.toUpperCase(Locale.ROOT));
            }
            if (id != null) {
                return id;
            }
        } else {
            try {
                // OIDs are unsigned 32-bit integers, so Integer.parseInt is not enough.
                return (int) Long.parseLong(oid);
            } catch (NumberFormatException ex) {
                // Fall through to the exception below.
            }
        }
        throw new PSQLException("oid type " + oid + " not known and not a number", PSQLState.INVALID_PARAMETER_VALUE);
    }
}
