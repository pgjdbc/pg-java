package org.postgresql.client.jdbc;

import java.sql.SQLException;
import java.sql.Struct;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.postgresql.client.core.PgComposite;

/**
 * A simple {@link Struct} (C23.16) over a composite value's attributes. The core composite codec
 * decodes a row type to a {@link PgComposite} (type name plus ordered field values); this adapts
 * that to the JDBC interface, and is what {@code Connection.createStruct} returns for binding.
 */
final class PgStruct implements Struct {

    private final String typeName;
    private final Object[] attributes;

    PgStruct(String typeName, Object[] attributes) {
        this.typeName = typeName;
        this.attributes = attributes.clone();
    }

    /** Adapts a decoded core composite (nested ones included) to the JDBC {@link Struct} shape. */
    static PgStruct of(PgComposite composite) {
        List<Object> values = composite.attributes();
        Object[] attributes = new Object[values.size()];
        for (int i = 0; i < attributes.length; i++) {
            attributes[i] = convertComposites(values.get(i));
        }
        return new PgStruct(composite.typeName(), attributes);
    }

    /**
     * Converts every decoded {@link PgComposite} in {@code value} (a scalar, or nested {@code List}s
     * from an array column) to a {@link Struct}, so the core carrier type never leaks through the
     * JDBC API. Returns {@code value} itself when nothing needed converting, so the common
     * composite-free read allocates nothing.
     */
    static Object convertComposites(Object value) {
        if (value instanceof PgComposite composite) {
            return of(composite);
        }
        if (value instanceof List<?> list) {
            Object[] converted = null;
            for (int i = 0; i < list.size(); i++) {
                Object element = list.get(i);
                Object convertedElement = convertComposites(element);
                if (converted == null && convertedElement != element) {
                    converted = list.toArray();
                }
                if (converted != null) {
                    converted[i] = convertedElement;
                }
            }
            return converted != null ? Arrays.asList(converted) : value;
        }
        return value;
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
