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
 * Fat vs skinny transactions. With autoCommit off, each timed unit performs
 * {@code --statements-per-tx} inserts and then a single commit. Setting
 * {@code --statements-per-tx 1} makes it a skinny transaction; larger values
 * make it fat, amortizing the commit round-trip over more work. One unit equals
 * one transaction. Requires the schema (run with --setup).
 */
public final class FatTxWorkload implements Workload {

    private PreparedStatement ps;
    private int statementsPerTx;
    private int textLength;

    @Override
    public String name() {
        return "fat-tx";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        c.setAutoCommit(false);
        this.statementsPerTx = Math.max(ctx.statementsPerTx, 1);
        this.textLength = ctx.textLength;
        ps = c.prepareStatement("INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES (?, ?, ?)");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        long now = System.currentTimeMillis();
        for (int i = 0; i < statementsPerTx; i++) {
            ps.setLong(1, s.random.nextLong());
            ps.setString(2, WorkloadSupport.text(s.random, textLength));
            ps.setTimestamp(3, new Timestamp(now));
            ps.executeUpdate();
        }
        c.commit();
        return 1;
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
