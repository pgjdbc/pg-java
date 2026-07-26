package org.postgresql.client.jdbc;

import java.sql.ParameterMetaData;
import java.sql.SQLException;
import org.postgresql.client.core.Oids;
import org.postgresql.client.jdbc.internal.JdbcTypes;

/**
 * {@link ParameterMetaData} for a prepared statement (C23.8).
 *
 * <p>Backed by the parameter type OIDs the server inferred during {@code Describe}. When a
 * statement has not been described, the OIDs are unknown ({@link Oids#UNSPECIFIED}) and the type
 * facts fall back to {@code OTHER}.
 */
final class PgParameterMetaData implements ParameterMetaData {

    private final int[] parameterOids;
    private final int parameterCount;

    PgParameterMetaData(int[] parameterOids, int parameterCount) {
        this.parameterOids = parameterOids;
        this.parameterCount = parameterCount;
    }

    private int oid(int param) throws SQLException {
        if (param < 1 || param > parameterCount) {
            throw new SQLException("parameter index out of range: " + param);
        }
        return param <= parameterOids.length ? parameterOids[param - 1] : Oids.UNSPECIFIED;
    }

    @Override
    public int getParameterCount() {
        return parameterCount;
    }

    @Override
    public int getParameterType(int param) throws SQLException {
        return JdbcTypes.sqlType(oid(param));
    }

    @Override
    public String getParameterTypeName(int param) throws SQLException {
        return JdbcTypes.typeName(oid(param));
    }

    @Override
    public String getParameterClassName(int param) throws SQLException {
        return JdbcTypes.className(oid(param));
    }

    @Override
    public int getParameterMode(int param) throws SQLException {
        oid(param);
        return parameterModeIn;
    }

    @Override
    public int isNullable(int param) throws SQLException {
        oid(param);
        return parameterNullableUnknown;
    }

    @Override
    public boolean isSigned(int param) throws SQLException {
        return JdbcTypes.isSigned(oid(param));
    }

    @Override
    public int getPrecision(int param) throws SQLException {
        oid(param);
        return 0;
    }

    @Override
    public int getScale(int param) throws SQLException {
        oid(param);
        return 0;
    }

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
