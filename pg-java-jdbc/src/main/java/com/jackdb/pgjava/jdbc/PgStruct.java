package com.jackdb.pgjava.jdbc;

import java.sql.SQLException;
import java.sql.Struct;
import java.util.Map;

/**
 * A simple {@link Struct} (C23.16) over a composite value's attributes. The core composite codec
 * decodes a row type to an ordered list of field values; this wraps that with the SQL type name so
 * it can be returned from {@code Connection.createStruct} and used as a parameter.
 */
final class PgStruct implements Struct {

    private final String typeName;
    private final Object[] attributes;

    PgStruct(String typeName, Object[] attributes) {
        this.typeName = typeName;
        this.attributes = attributes.clone();
    }

    @Override
    public String getSQLTypeName() {
        return typeName;
    }

    @Override
    public Object[] getAttributes() {
        return attributes.clone();
    }

    @Override
    public Object[] getAttributes(Map<String, Class<?>> map) throws SQLException {
        return getAttributes();
    }
}
