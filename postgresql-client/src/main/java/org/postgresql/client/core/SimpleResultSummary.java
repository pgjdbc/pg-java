package org.postgresql.client.core;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.OptionalLong;
import org.postgresql.client.protocol.message.CommandComplete;

/** A {@link ResultSummary} derived from a CommandComplete tag (or an empty query). */
final class SimpleResultSummary implements ResultSummary {

    // The common CommandComplete tags are interned singletons (task 9), so their summaries are too:
    // build one per interned tag up front and hand it back from of() instead of allocating a summary
    // (plus its two OptionalLong boxes) per query. The map is populated once at class init and never
    // mutated, so concurrent reads across connections are safe.
    private static final Map<CommandComplete, SimpleResultSummary> CACHE = buildCache();

    private static final SimpleResultSummary EMPTY_QUERY = new SimpleResultSummary("", false, -1, false, -1);

    private final String command;
    private final boolean hasAffectedRows;
    private final long affectedRows;
    private final boolean hasInsertOid;
    private final long insertOid;

    private SimpleResultSummary(
            String command, boolean hasAffectedRows, long affectedRows, boolean hasInsertOid, long insertOid) {
        this.command = command;
        this.hasAffectedRows = hasAffectedRows;
        this.affectedRows = affectedRows;
        this.hasInsertOid = hasInsertOid;
        this.insertOid = insertOid;
    }

    static SimpleResultSummary of(CommandComplete complete) {
        SimpleResultSummary cached = CACHE.get(complete);
        return cached != null ? cached : build(complete);
    }

    static SimpleResultSummary emptyQuery() {
        return EMPTY_QUERY;
    }

    private static SimpleResultSummary build(CommandComplete complete) {
        return new SimpleResultSummary(
                complete.command(),
                complete.hasAffectedRows(),
                complete.affectedRows(),
                complete.insertOid() >= 0,
                complete.insertOid());
    }

    private static Map<CommandComplete, SimpleResultSummary> buildCache() {
        Map<CommandComplete, SimpleResultSummary> cache = new IdentityHashMap<>();
        for (CommandComplete complete : CommandComplete.commonInstances()) {
            cache.put(complete, build(complete));
        }
        return cache;
    }

    @Override
    public String command() {
        return command;
    }

    @Override
    public OptionalLong affectedRows() {
        return hasAffectedRows ? OptionalLong.of(affectedRows) : OptionalLong.empty();
    }

    @Override
    public OptionalLong insertOid() {
        return hasInsertOid ? OptionalLong.of(insertOid) : OptionalLong.empty();
    }

    @Override
    public long affectedRowsOrElse(long other) {
        return hasAffectedRows ? affectedRows : other;
    }
}
