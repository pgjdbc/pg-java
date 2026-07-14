package org.postgresql.core;

import com.jackdb.pgjava.core.Oids;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * Constants for the well-known backend type OIDs, re-implemented for source/binary compatibility
 * with {@code org.postgresql.core.Oid}. Application and test-suite code references these constants
 * (for example {@code Oid.BOOL}) and the name/number helpers directly, so this class mirrors the
 * pgjdbc constant identifiers and values so that code compiles and runs unchanged.
 *
 * <p>Every constant the core catalog also names references {@link Oids}, so the two cannot drift;
 * only the types pgjdbc names but the core catalog does not (geometric, text-search, record, void,
 * and a few array forms) carry their PostgreSQL system-catalog OID as a literal here.
 */
public class Oid {
    public static final int UNSPECIFIED = Oids.UNSPECIFIED;
    public static final int INT2 = Oids.INT2;
    public static final int INT2_ARRAY = Oids.INT2_ARRAY;
    public static final int INT4 = Oids.INT4;
    public static final int INT4_ARRAY = Oids.INT4_ARRAY;
    public static final int INT8 = Oids.INT8;
    public static final int INT8_ARRAY = Oids.INT8_ARRAY;
    public static final int TEXT = Oids.TEXT;
    public static final int TEXT_ARRAY = Oids.TEXT_ARRAY;
    public static final int NUMERIC = Oids.NUMERIC;
    public static final int NUMERIC_ARRAY = Oids.NUMERIC_ARRAY;
    public static final int FLOAT4 = Oids.FLOAT4;
    public static final int FLOAT4_ARRAY = Oids.FLOAT4_ARRAY;
    public static final int FLOAT8 = Oids.FLOAT8;
    public static final int FLOAT8_ARRAY = Oids.FLOAT8_ARRAY;
    public static final int BOOL = Oids.BOOL;
    public static final int BOOL_ARRAY = Oids.BOOL_ARRAY;
    public static final int DATE = Oids.DATE;
    public static final int DATE_ARRAY = Oids.DATE_ARRAY;
    public static final int TIME = Oids.TIME;
    public static final int TIME_ARRAY = Oids.TIME_ARRAY;
    public static final int TIMETZ = Oids.TIMETZ;
    public static final int TIMETZ_ARRAY = Oids.TIMETZ_ARRAY;
    public static final int TIMESTAMP = Oids.TIMESTAMP;
    public static final int TIMESTAMP_ARRAY = Oids.TIMESTAMP_ARRAY;
    public static final int TIMESTAMPTZ = Oids.TIMESTAMPTZ;
    public static final int TIMESTAMPTZ_ARRAY = Oids.TIMESTAMPTZ_ARRAY;
    public static final int BYTEA = Oids.BYTEA;
    public static final int BYTEA_ARRAY = Oids.BYTEA_ARRAY;
    public static final int VARCHAR = Oids.VARCHAR;
    public static final int VARCHAR_ARRAY = Oids.VARCHAR_ARRAY;
    public static final int OID = Oids.OID;
    public static final int OID_ARRAY = Oids.OID_ARRAY;
    public static final int BPCHAR = Oids.BPCHAR;
    public static final int BPCHAR_ARRAY = Oids.BPCHAR_ARRAY;
    public static final int MONEY = Oids.MONEY;
    public static final int MONEY_ARRAY = 791;
    public static final int NAME = Oids.NAME;
    public static final int NAME_ARRAY = Oids.NAME_ARRAY;
    public static final int BIT = Oids.BIT;
    public static final int BIT_ARRAY = 1561;
    public static final int VOID = 2278;
    public static final int INTERVAL = Oids.INTERVAL;
    public static final int INTERVAL_ARRAY = Oids.INTERVAL_ARRAY;
    public static final int CHAR = Oids.CHAR; // This is not char(N), this is "char" a single byte type.
    public static final int CHAR_ARRAY = Oids.CHAR_ARRAY;
    public static final int VARBIT = Oids.VARBIT;
    public static final int VARBIT_ARRAY = 1563;
    public static final int UUID = Oids.UUID;
    public static final int UUID_ARRAY = Oids.UUID_ARRAY;
    public static final int XML = Oids.XML;
    public static final int XML_ARRAY = 143;
    public static final int POINT = 600;
    public static final int POINT_ARRAY = 1017;
    public static final int BOX = 603;
    public static final int BOX_ARRAY = 1020;
    public static final int JSONB = Oids.JSONB;
    public static final int JSONB_ARRAY = Oids.JSONB_ARRAY;
    public static final int JSON = Oids.JSON;
    public static final int JSON_ARRAY = Oids.JSON_ARRAY;
    public static final int REFCURSOR = Oids.REFCURSOR;
    public static final int REFCURSOR_ARRAY = Oids.REFCURSOR_ARRAY;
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
    public static final int CIDR = Oids.CIDR;
    public static final int INET = Oids.INET;
    public static final int MACADDR = Oids.MACADDR;
    public static final int MACADDR8 = Oids.MACADDR8;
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
