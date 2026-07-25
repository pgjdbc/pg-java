package org.postgresql.client.core;

import java.util.Iterator;
import java.util.List;

/**
 * A PostgreSQL multirange value (C10.10, PG14+): an ordered set of non-overlapping, non-empty
 * {@link PgRange}s of the same element type.
 *
 * @param <T> the element (subtype) Java type
 */
public record PgMultirange<T>(List<PgRange<T>> ranges) implements Iterable<PgRange<T>> {

    public PgMultirange {
        ranges = List.copyOf(ranges);
    }

    public int size() {
        return ranges.size();
    }

    @Override
    public Iterator<PgRange<T>> iterator() {
        return ranges.iterator();
    }
}
