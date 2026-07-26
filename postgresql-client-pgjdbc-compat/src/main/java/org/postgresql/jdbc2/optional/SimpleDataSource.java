package org.postgresql.jdbc2.optional;

import org.postgresql.ds.PGSimpleDataSource;

/**
 * pgjdbc-compatible legacy alias for {@link PGSimpleDataSource} (N4.3). pgjdbc has shipped this
 * deprecated subclass since the classes moved to {@code org.postgresql.ds}, and old JNDI and
 * app-server configurations still reference it by name, so a drop-in replacement must too.
 *
 * @deprecated use {@link PGSimpleDataSource}
 */
@Deprecated
public class SimpleDataSource extends PGSimpleDataSource {

    /** Serialization identity; see the superclass. */
    private static final long serialVersionUID = 1L;

    /** Public no-arg constructor, required by the DataSource contract. */
    public SimpleDataSource() {}
}
