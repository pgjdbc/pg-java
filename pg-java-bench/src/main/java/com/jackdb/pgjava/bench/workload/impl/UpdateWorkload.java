package com.jackdb.pgjava.bench.workload.impl;

import com.jackdb.pgjava.bench.core.BenchmarkContext;
import com.jackdb.pgjava.bench.core.ThreadState;
import com.jackdb.pgjava.bench.db.SchemaManager;
import com.jackdb.pgjava.bench.workload.Workload;
import com.jackdb.pgjava.bench.workload.WorkloadSupport;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Primary-key point update. Updates one column of a random row, isolating the
 * parameter-bind plus update round-trip. Requires the read table to be loaded
 * (run with --setup --rows N).
 */
public final class UpdateWorkload implements Workload {

    private PreparedStatement ps;
    private int rows;

    @Override
    public String name() {
        return "update";
    }

    @Override
    public boolean dirtiesReadTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.rows = Math.max(ctx.rows, 1);
        ps = c.prepareStatement("UPDATE " + SchemaManager.READ_TABLE + " SET val1 = ? WHERE id = ?");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        ps.setLong(1, s.random.nextLong());
        ps.setInt(2, s.random.nextInt(rows));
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
