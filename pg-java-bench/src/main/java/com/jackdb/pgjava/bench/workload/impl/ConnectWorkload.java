package com.jackdb.pgjava.bench.workload.impl;

import com.jackdb.pgjava.bench.core.BenchmarkContext;
import com.jackdb.pgjava.bench.core.ThreadState;
import com.jackdb.pgjava.bench.workload.Workload;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Measures connection open/close throughput: the driver's handshake, auth, and
 * startup-parameter exchange. This workload manages its own connection per
 * iteration rather than reusing a pooled one.
 */
public final class ConnectWorkload implements Workload {

    private BenchmarkContext ctx;

    @Override
    public String name() {
        return "connect";
    }

    @Override
    public boolean managesOwnConnection() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) {
        // c is null here (manages own connection); stash the context for the factory.
        this.ctx = ctx;
    }

    @Override
    public int runOnce(Connection ignored, ThreadState s) throws SQLException {
        try (Connection c = ctx.connectionFactory.open()) {
            // Opening and closing is the unit of work. Validate it is usable.
            c.isValid(0);
        }
        return 1;
    }
}
