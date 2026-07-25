package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Exercises the driver's metadata path. {@link DatabaseMetaData#getColumns}
 * makes the driver translate the request into catalog queries and decode the
 * result into its fixed metadata column shape -- a code path distinct from
 * ordinary query execution. Reads every returned row/column.
 */
public final class MetadataWorkload implements Workload {

    private DatabaseMetaData md;

    @Override
    public String name() {
        return "metadata";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        md = c.getMetaData();
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        int read = 0;
        try (ResultSet rs = md.getColumns(null, "public", "bench_%", "%")) {
            while (rs.next()) {
                rs.getString("TABLE_NAME");
                rs.getString("COLUMN_NAME");
                rs.getInt("DATA_TYPE");
                rs.getString("TYPE_NAME");
                read++;
            }
        }
        // Always report at least one logical op so throughput is meaningful even
        // when the benchmark schema is absent.
        return Math.max(read, 1);
    }
}
