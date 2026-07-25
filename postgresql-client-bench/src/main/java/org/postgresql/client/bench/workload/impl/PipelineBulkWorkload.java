package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * pg-java's bulk-bind pipeline form (ADR-0019 step 4, {@code PgPipeline.queueBatch}): each timed
 * unit binds one INSERT over {@code --batch-size} parameter sets streamed as window-sized chunks,
 * places one Sync, and reads the per-set update counts. Unlike {@code batch-insert} (a JDBC
 * {@code executeBatch} that materializes a {@code Bind} object per row), the bulk-bind form encodes
 * each set write-through with zero per-set allocation (N5.7), so this workload isolates that
 * allocation win -- run 007 flagged batch allocation (~2-3x pgjdbc bytes/op) as pg-java's one
 * structural batch deficit, and this is the path meant to close it.
 *
 * <p>Native-only: {@code queueBatch} has no pgjdbc equivalent, so the runner skips it there (the
 * pgjdbc comparison column for this capability is {@code batch-insert}). One unit equals one batch;
 * its logical op total is the batch size. Requires the schema (--setup).
 */
public final class PipelineBulkWorkload implements Workload {

    private PgApi.PipelineHandle pipeline;
    private String insertSql;
    private int batchSize;
    private int textLength;

    @Override
    public String name() {
        return "pipeline-bulk";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsPipeline(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = Math.max(ctx.batchSize, 1);
        this.textLength = ctx.textLength;
        this.pipeline = PgApi.pipelineHandle(c);
        this.insertSql = "INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES ($1, $2, $3)";
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        OffsetDateTime now = OffsetDateTime.now();
        // A fresh set list per unit: the bulk form reads the sets once (write-through), so the list
        // itself is the only per-unit allocation -- the point of the workload is that the driver
        // adds no per-set Bind object on top of it.
        List<Object[]> sets = new ArrayList<>(batchSize);
        for (int i = 0; i < batchSize; i++) {
            sets.add(new Object[] {s.random.nextLong(), WorkloadSupport.text(s.random, textLength), now});
        }
        Object p = pipeline.open();
        try {
            Object batch = pipeline.queueBatch(p, insertSql, sets);
            pipeline.sync(p);
            pipeline.readBatchCounts(batch);
        } finally {
            pipeline.close(p);
        }
        return batchSize;
    }
}
