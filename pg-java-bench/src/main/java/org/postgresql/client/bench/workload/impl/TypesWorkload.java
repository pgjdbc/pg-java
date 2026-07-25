package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Decodes a wide mix of column types to stress the driver's per-type unmarshal
 * code. Rows are synthesized server-side with generate_series (no table needed),
 * so the timed cost is dominated by client-side decoding of int, bigint,
 * numeric, text, bytea, timestamptz, uuid, array, and json values.
 *
 * <p>Honors {@code --rows} (rows decoded per iteration).
 */
public final class TypesWorkload implements Workload {

    private PreparedStatement ps;

    @Override
    public String name() {
        return "types";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        // gen_random_uuid() is in core PostgreSQL since 13.
        ps = c.prepareStatement("SELECT g::int AS i, "
                + "g::bigint AS bi, "
                + "(g * 1.5)::numeric(20,4) AS num, "
                + "('text-' || g) AS txt, "
                + "decode(md5(g::text), 'hex') AS by, "
                + "now() + (g || ' seconds')::interval AS ts, "
                + "gen_random_uuid() AS u, "
                + "ARRAY[g, g + 1, g + 2] AS arr, "
                + "json_build_object('k', g) AS j "
                + "FROM generate_series(1, ?) g");
        ps.setInt(1, ctx.rows);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        int read = 0;
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getInt(1);
                rs.getLong(2);
                rs.getBigDecimal(3);
                rs.getString(4);
                rs.getBytes(5);
                rs.getTimestamp(6);
                rs.getString(7); // uuid
                rs.getArray(8); // int array
                rs.getString(9); // json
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
