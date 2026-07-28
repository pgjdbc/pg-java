package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Reads rows where three columns in four are SQL NULL, and calls {@code wasNull} on each. A NULL is
 * a different path from a value -- a -1 length on the wire, no codec call, and for a driver that
 * boxes, no boxed object either -- and no other workload in the suite reads one, so the NULL path
 * has never been compared against pgjdbc at all. Sparse rows are ordinary in practice: a wide table
 * where a query populates a few columns, an outer join, an optional-attribute schema.
 *
 * <p>The shape is the same 16 columns every iteration, alternating typed NULLs and values, so the
 * comparison is about NULL handling and not about row width; {@code wide-row} covers width.
 *
 * <p>Honors {@code --rows} (rows per iteration).
 */
public final class NullHeavyWorkload implements Workload {

    private static final int COLUMNS = 16;

    private PreparedStatement ps;

    @Override
    public String name() {
        return "null-heavy";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < COLUMNS; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            // Three NULLs to every value. The NULLs are typed casts, not bare NULL, so the server
            // reports a real column type and the driver takes its normal per-type path to the
            // NULL check rather than an unknown-type shortcut.
            if (i % 4 == 3) {
                sql.append("(g + ").append(i).append(")::int AS c").append(i);
            } else {
                sql.append("NULL::int AS c").append(i);
            }
        }
        sql.append(" FROM generate_series(1, ?) g");
        ps = c.prepareStatement(sql.toString());
        ps.setInt(1, ctx.rows);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        int read = 0;
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                for (int i = 1; i <= COLUMNS; i++) {
                    rs.getInt(i);
                    rs.wasNull();
                }
                read++;
            }
        }
        return read;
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
