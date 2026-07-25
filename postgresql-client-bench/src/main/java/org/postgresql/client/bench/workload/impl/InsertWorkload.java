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
 * Single-row inserts into the write table. Isolates the driver's parameter
 * binding and value-encoding path. Requires the schema (run with --setup once).
 */
public final class InsertWorkload implements Workload {

    private PreparedStatement ps;
    private int textLength;

    @Override
    public String name() {
        return "insert";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.textLength = ctx.textLength;
        ps = c.prepareStatement("INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES (?, ?, ?)");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        ps.setLong(1, s.random.nextLong());
        ps.setString(2, WorkloadSupport.text(s.random, textLength));
        ps.setTimestamp(3, new Timestamp(System.currentTimeMillis()));
        ps.executeUpdate();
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
