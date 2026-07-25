package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * Primary-key point lookup. Binds a random id and fetches a single row,
 * isolating the parameter-bind plus single-row decode path. Requires the read
 * table to be loaded (run with --setup --rows N).
 */
public final class SelectByIdWorkload implements Workload {

    private PreparedStatement ps;
    private int rows;

    @Override
    public String name() {
        return "select-by-id";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.rows = Math.max(ctx.rows, 1);
        ps = c.prepareStatement("SELECT id, val1, val2, val3 FROM " + SchemaManager.READ_TABLE + " WHERE id = ?");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        ps.setInt(1, s.random.nextInt(rows));
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getInt(1);
                rs.getLong(2);
                rs.getString(3);
                rs.getBigDecimal(4);
            }
        }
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
