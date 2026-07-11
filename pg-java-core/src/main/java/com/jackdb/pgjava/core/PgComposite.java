package com.jackdb.pgjava.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A bound composite (row-type) parameter: a PostgreSQL type name plus the field values in attribute
 * order. The JDBC layer maps a {@link java.sql.Struct} to this carrier so the parameter encoder can
 * resolve the composite's OID and per-field codecs from the catalog and serialize the record text
 * form {@code (f0,f1,...)} (the write side of {@code UserTypeCodecs.CompositeCodec}).
 *
 * <p>Attributes may contain {@code null} (a SQL NULL field), so they are held in a null-tolerant
 * unmodifiable list rather than {@code List.copyOf}.
 */
public record PgComposite(String typeName, List<Object> attributes) {

    public PgComposite(String typeName, List<Object> attributes) {
        this.typeName = typeName;
        this.attributes = Collections.unmodifiableList(new ArrayList<>(attributes));
    }
}
