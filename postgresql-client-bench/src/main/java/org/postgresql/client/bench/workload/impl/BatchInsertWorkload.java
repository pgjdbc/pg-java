package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * Batched inserts into the write table. Exercises the driver's
 * addBatch/executeBatch path; each timed unit adds {@code --batch-size} rows and
 * reports that count as its logical op total. {@code executeBatch()} is called
 * every {@code --batch-execute-every} rows (with a final flush for any
 * remainder), so the flush cadence can be tuned independently of the per-unit
 * row count. Requires the schema (--setup).
 */
public final class BatchInsertWorkload implements Workload {

    private PreparedStatement ps;
    private int batchSize;
    private int executeEvery;
    private int textLength;

    @Override
    public String name() {
        return "batch-insert";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = ctx.batchSize;
        this.executeEvery = ctx.batchExecuteEvery;
        this.textLength = ctx.textLength;
        ps = c.prepareStatement("INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES (?, ?, ?)");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        long now = System.currentTimeMillis();
        int pending = 0;
        for (int i = 0; i < batchSize; i++) {
            ps.setLong(1, s.random.nextLong());
            ps.setString(2, WorkloadSupport.text(s.random, textLength));
            ps.setTimestamp(3, new Timestamp(now));
            ps.addBatch();
            if (++pending >= executeEvery) {
                ps.executeBatch();
                pending = 0;
            }
        }
        if (pending > 0) {
            ps.executeBatch();
        }
        return batchSize;
    }

    @Override
    public void teardown(Connection c) {
        if (ps != null) {
            try {
                ps.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
