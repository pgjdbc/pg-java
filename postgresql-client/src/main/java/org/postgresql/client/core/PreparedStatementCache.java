package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A per-connection LRU cache of server-prepared statements with prepareThreshold tracking
 * (ADR-0012). The cache key is the SQL text plus the current {@code search_path} (the same SQL
 * under a different search_path can resolve different objects, so it must not share a plan).
 *
 * <p>Passive data structure: the connection drives Parse/Close. Eviction returns the displaced
 * statement so the connection can deallocate it. Not thread-safe; one per connection, used
 * single-threaded (ADR-0005).
 */
final class PreparedStatementCache {

    private final int capacity;
    private final Map<String, Integer> useCounts;
    private final LinkedHashMap<String, CorePreparedStatement> entries =
            new LinkedHashMap<>(16, 0.75f, true); // access-order for LRU

    PreparedStatementCache(int capacity) {
        this.capacity = capacity;
        // Bound the promotion-counter map so a flood of distinct sub-threshold queries cannot grow
        // memory without limit (ADR-0012 budget). Counters are only held for not-yet-promoted SQL
        // (the caller stops recording once a statement is cached, and put() drops the counter on
        // promotion), so this LRU cap only ever evicts cold, never-promoted keys.
        int counterBudget = Math.max(capacity * 4, 64);
        this.useCounts = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                return size() > counterBudget;
            }
        };
    }

    /** Records one use of an un-cached {@code key} and returns the running count (for promotion). */
    int recordUse(String key) {
        return useCounts.merge(key, 1, Integer::sum);
    }

    @Nullable
    CorePreparedStatement get(String key) {
        return entries.get(key);
    }

    /** Inserts a statement, returning the LRU statement evicted to stay within capacity, or null. */
    @Nullable
    CorePreparedStatement put(String key, CorePreparedStatement statement) {
        entries.put(key, statement);
        // The statement is now cached; its promotion counter is dead weight (presence in `entries`
        // is the cached signal), so drop it to keep the counter map holding only un-cached keys.
        useCounts.remove(key);
        if (entries.size() > capacity) {
            Iterator<Map.Entry<String, CorePreparedStatement>> it =
                    entries.entrySet().iterator();
            CorePreparedStatement evicted = it.next().getValue();
            it.remove();
            return evicted;
        }
        return null;
    }

    @Nullable
    CorePreparedStatement remove(String key) {
        return entries.remove(key);
    }

    /** All cached statements (snapshot), for deallocation on connection close or DISCARD. */
    List<CorePreparedStatement> all() {
        return new ArrayList<>(entries.values());
    }

    void clear() {
        entries.clear();
        useCounts.clear();
    }
}
