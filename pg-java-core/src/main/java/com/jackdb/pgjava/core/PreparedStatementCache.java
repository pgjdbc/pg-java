package com.jackdb.pgjava.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private final Map<String, Integer> useCounts = new HashMap<>();
    private final LinkedHashMap<String, CorePreparedStatement> entries =
            new LinkedHashMap<>(16, 0.75f, true); // access-order for LRU

    PreparedStatementCache(int capacity) {
        this.capacity = capacity;
    }

    /** Records one use of {@code key} and returns the running count. */
    int recordUse(String key) {
        return useCounts.merge(key, 1, Integer::sum);
    }

    CorePreparedStatement get(String key) {
        return entries.get(key);
    }

    /** Inserts a statement, returning the LRU statement evicted to stay within capacity, or null. */
    CorePreparedStatement put(String key, CorePreparedStatement statement) {
        entries.put(key, statement);
        if (entries.size() > capacity) {
            Iterator<Map.Entry<String, CorePreparedStatement>> it =
                    entries.entrySet().iterator();
            CorePreparedStatement evicted = it.next().getValue();
            it.remove();
            return evicted;
        }
        return null;
    }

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
