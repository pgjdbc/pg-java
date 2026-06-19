package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.CommandComplete;
import java.util.OptionalLong;

/** A {@link ResultSummary} derived from a CommandComplete tag (or an empty query). */
record SimpleResultSummary(String command, OptionalLong affectedRows, OptionalLong insertOid) implements ResultSummary {

    static SimpleResultSummary of(CommandComplete complete) {
        OptionalLong rows =
                complete.hasAffectedRows() ? OptionalLong.of(complete.affectedRows()) : OptionalLong.empty();
        OptionalLong oid = complete.insertOid() >= 0 ? OptionalLong.of(complete.insertOid()) : OptionalLong.empty();
        return new SimpleResultSummary(complete.command(), rows, oid);
    }

    static SimpleResultSummary emptyQuery() {
        return new SimpleResultSummary("", OptionalLong.empty(), OptionalLong.empty());
    }
}
