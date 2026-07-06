package com.jackdb.pgjava.bench.workload.impl;

import com.jackdb.pgjava.bench.core.BenchmarkContext;
import com.jackdb.pgjava.bench.core.ThreadState;
import com.jackdb.pgjava.bench.db.SchemaManager;
import com.jackdb.pgjava.bench.workload.Workload;
import com.jackdb.pgjava.bench.workload.WorkloadSupport;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;

/**
 * Insert with a RETURNING clause, reading back the generated key. Exercises the
 * driver's handling of a result set produced by a write statement (distinct from
 * a plain executeUpdate). Requires the schema (run with --setup).
 */
public final class ReturningWorkload implements Workload {

    private PreparedStatement ps;
    private int textLength;

    @Override
    public String name() {
        return "returning";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.textLength = ctx.textLength;
        ps = c.prepareStatement(
                "INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES (?, ?, ?) RETURNING id");
        WorkloadSupport.applyQueryTimeout(ps, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        ps.setLong(1, s.random.nextLong());
        ps.setString(2, WorkloadSupport.text(s.random, textLength));
        ps.setTimestamp(3, new Timestamp(System.currentTimeMillis()));
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getLong(1);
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
