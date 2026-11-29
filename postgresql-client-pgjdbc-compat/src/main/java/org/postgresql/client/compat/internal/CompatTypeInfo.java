package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.postgresql.client.jdbc.internal.JdbcTypes;
import org.postgresql.core.Oid;
import org.postgresql.core.TypeInfo;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * {@link TypeInfo} over one connection. The built-in mappings come from the JDBC driver's own
 * {@link JdbcTypes} table (one copy, shared, no round trip); anything else is resolved against the
 * catalog and cached for the life of the connection.
 *
 * <p>Name resolution goes through {@code ::regtype}, which is exactly PostgreSQL's own rule: an
 * unqualified name is matched against {@code search_path} in order. That makes the result depend on
 * session state, which is why misses are not cached -- a name that does not resolve under today's
 * search path may resolve under tomorrow's.
 */
public final class CompatTypeInfo implements TypeInfo {

    /** The SQL aliases PostgreSQL accepts for its built-in types, as pgjdbc's TypeInfoCache maps them. */
    private static final Map<String, String> TYPE_ALIASES = Map.ofEntries(
            Map.entry("bool", "bool"),
            Map.entry("boolean", "bool"),
            Map.entry("smallint", "int2"),
            Map.entry("int2", "int2"),
            Map.entry("int", "int4"),
            Map.entry("integer", "int4"),
            Map.entry("int4", "int4"),
            Map.entry("long", "int8"),
            Map.entry("int8", "int8"),
            Map.entry("bigint", "int8"),
            Map.entry("float", "float8"),
            Map.entry("real", "float4"),
            Map.entry("float4", "float4"),
            Map.entry("double", "float8"),
            Map.entry("double precision", "float8"),
            Map.entry("float8", "float8"),
            Map.entry("decimal", "numeric"),
            Map.entry("numeric", "numeric"),
            Map.entry("character varying", "varchar"),
            Map.entry("varchar", "varchar"),
            Map.entry("time without time zone", "time"),
            Map.entry("time", "time"),
            Map.entry("time with time zone", "timetz"),
            Map.entry("timetz", "timetz"),
            Map.entry("timestamp without time zone", "timestamp"),
            Map.entry("timestamp", "timestamp"),
            Map.entry("timestamp with time zone", "timestamptz"),
            Map.entry("timestamptz", "timestamptz"));

    private final Connection connection;

    /** Catalog-resolved OIDs by type name. Only hits are cached; see the class doc. */
    private final Map<String, Integer> resolvedOids = new ConcurrentHashMap<>();

    /** Catalog-resolved names by OID. An OID is immutable once assigned, so hits never go stale. */
    private final Map<Integer, String> resolvedNames = new ConcurrentHashMap<>();

    public CompatTypeInfo(Connection connection) {
        this.connection = connection;
    }

    @Override
    public int getSQLType(int oid) {
        return JdbcTypes.sqlType(oid);
    }

    @Override
    public int getSQLType(String pgTypeName) throws SQLException {
        int oid = getPGType(pgTypeName);
        return oid == Oid.UNSPECIFIED ? Types.OTHER : getSQLType(oid);
    }

    @Override
    public int getPGType(String pgTypeName) throws SQLException {
        String name = getTypeForAlias(pgTypeName);
        int builtin = JdbcTypes.oidForName(name);
        if (builtin != Oid.UNSPECIFIED) {
            return builtin;
        }
        Integer cached = resolvedOids.get(name);
        if (cached != null) {
            return cached;
        }
        int resolved = lookupOid(name);
        if (resolved != Oid.UNSPECIFIED) {
            resolvedOids.put(name, resolved);
        }
        return resolved;
    }

    @Override
    public String getPGType(int oid) throws SQLException {
        String builtin = JdbcTypes.typeName(oid);
        if (builtin != null && !"unknown".equals(builtin)) {
            return builtin;
        }
        String cached = resolvedNames.get(oid);
        if (cached != null) {
            return cached;
        }
        String resolved = lookupName(oid);
        if (resolved != null) {
            resolvedNames.put(oid, resolved);
        }
        return resolved;
    }

    @Override
    public int getPGArrayElement(int oid) {
        return JdbcTypes.arrayElementOid(oid);
    }

    @Override
    public int getPGArrayType(String elementTypeName) throws SQLException {
        int element = getPGType(elementTypeName);
        return element == Oid.UNSPECIFIED ? Oid.UNSPECIFIED : JdbcTypes.arrayOidForElement(element);
    }

    @Override
    public String getJavaClass(int oid) {
        return JdbcTypes.className(oid);
    }

    @Override
    public String getTypeForAlias(String alias) {
        if (alias == null) {
            return null;
        }
        String exact = TYPE_ALIASES.get(alias);
        if (exact != null) {
            return exact;
        }
        String lower = TYPE_ALIASES.get(alias.toLowerCase(Locale.ROOT));
        return lower != null ? lower : alias;
    }

    @Override
    public boolean isSigned(int oid) {
        return JdbcTypes.isSigned(oid);
    }

    @Override
    public int getPrecision(int oid, int typmod) {
        return JdbcTypes.precision(oid, typmod);
    }

    @Override
    public int getScale(int oid, int typmod) {
        return JdbcTypes.scale(oid, typmod);
    }

    @Override
    public int longOidToInt(long oid) throws SQLException {
        if ((oid & 0xFFFF_FFFF_0000_0000L) != 0) {
            throw new PSQLException("Value is not an OID: " + oid, PSQLState.NUMERIC_VALUE_OUT_OF_RANGE);
        }
        return (int) oid;
    }

    @Override
    public long intOidToLong(int oid) {
        return ((long) oid) & 0xFFFFFFFFL;
    }

    /**
     * The OID a type name resolves to, via {@code ::regtype} so that {@code search_path} decides for
     * an unqualified name. A name that matches nothing raises 42704 (undefined_object), which is the
     * answer rather than a failure, so it reports absent.
     */
    private int lookupOid(String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT CAST(? AS regtype)::oid")) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : Oid.UNSPECIFIED;
            }
        } catch (SQLException e) {
            if (PSQLState.UNDEFINED_OBJECT.getState().equals(e.getSQLState())
                    || PSQLState.SYNTAX_ERROR.getState().equals(e.getSQLState())) {
                return Oid.UNSPECIFIED;
            }
            throw e;
        }
    }

    private String lookupName(int oid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT typname FROM pg_catalog.pg_type WHERE oid OPERATOR(pg_catalog.=) ?")) {
            statement.setInt(1, oid);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }
}
