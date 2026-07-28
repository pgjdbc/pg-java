package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Reads rows of 48 columns, so the per-<em>column</em> costs dominate instead of the per-row and
 * per-round-trip ones. Everything else in the suite reads four to nine columns, which is where a
 * driver's column-lookup strategy, row reuse and lazy decode barely register; a wide row is the
 * shape that separates them, and it is a common one (a SELECT * over a real table, an ORM's
 * generated projection).
 *
 * <p>Columns are int4 and text in equal measure and are synthesized server-side by
 * {@code generate_series}, so no schema is needed and the server's own cost stays a cheap
 * projection. Every column is read, and by index: reading by name would measure name lookup
 * instead, which {@code select-rows} already leaves alone.
 *
 * <p>Honors {@code --rows} (rows per iteration).
 */
public final class WideRowWorkload implements Workload {

    /** Columns per row. Wide enough for per-column cost to dominate, small enough to stay legible. */
    private static final int COLUMNS = 48;

    private PreparedStatement ps;

    @Override
    public String name() {
        return "wide-row";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < COLUMNS; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            // Alternate int4 and text so the row exercises both a fixed-width and a
            // variable-length decode, which is what a real wide row looks like.
            if (i % 2 == 0) {
                sql.append("(g + ").append(i).append(")::int AS c").append(i);
            } else {
                sql.append("('v").append(i).append("-' || g) AS c").append(i);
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
                    if (i % 2 == 1) {
                        rs.getInt(i);
                    } else {
                        rs.getString(i);
                    }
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
