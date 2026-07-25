package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A composite (row-type) value: a PostgreSQL type name plus the field values in attribute order.
 * It is both directions of {@code UserTypeCodecs.CompositeCodec}: a composite column decodes to
 * this shape (the type name comes from the catalog), and a bound parameter of this shape resolves
 * the composite's OID and per-field codecs by name to serialize the record text form
 * {@code (f0,f1,...)} -- so a decoded value can be re-bound unchanged. The JDBC layer maps it to
 * and from {@link java.sql.Struct}.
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
