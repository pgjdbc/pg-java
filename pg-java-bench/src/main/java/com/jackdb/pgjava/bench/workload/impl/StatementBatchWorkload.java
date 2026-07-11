package com.jackdb.pgjava.bench.workload.impl;

import com.jackdb.pgjava.bench.core.BenchmarkContext;
import com.jackdb.pgjava.bench.core.ThreadState;
import com.jackdb.pgjava.bench.db.SchemaManager;
import com.jackdb.pgjava.bench.workload.Workload;
import com.jackdb.pgjava.bench.workload.WorkloadSupport;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Heterogeneous plain-statement batches: {@code Statement.addBatch(String)} with alternating
 * INSERT and UPDATE literals -- the shape neither batch rewrite nor the prepared pipelined batch
 * can cover, exercised via pg-java's window-atomic statement-batch pipelining (ADR-0019) and
 * pgjdbc's chunked batches alike. Each timed unit adds {@code --batch-size} entries and executes
 * them once, reporting the entry count as its logical op total. Requires the schema (--setup).
 */
public final class StatementBatchWorkload implements Workload {

    private Statement st;
    private int batchSize;
    private int textLength;

    @Override
    public String name() {
        return "statement-batch";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = ctx.batchSize;
        this.textLength = ctx.textLength;
        st = c.createStatement();
        WorkloadSupport.applyQueryTimeout(st, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        for (int i = 0; i < batchSize; i++) {
            if ((i & 1) == 0) {
                st.addBatch("INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES ("
                        + s.random.nextLong() + ", '" + WorkloadSupport.text(s.random, textLength) + "', now())");
            } else {
                st.addBatch("UPDATE " + SchemaManager.WRITE_TABLE + " SET val1 = val1 + 1 WHERE id = "
                        + s.random.nextLong(1, 1000));
            }
        }
        st.executeBatch();
        return batchSize;
    }

    @Override
    public void teardown(Connection c) {
        if (st != null) {
            try {
                st.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
