package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * pg-java's native pipeline used as a drop-in for {@code batch-insert}: the same {@code --batch-size}
 * inserts flushed every {@code --batch-execute-every} rows, but queued one statement at a time on
 * {@link org.postgresql.client.bench.db.PgApi.PipelineHandle} with an explicit {@link #sync} per chunk
 * (one implicit transaction, one round trip) instead of {@code PreparedStatement.executeBatch}. The
 * sizing and commit cadence match {@code batch-insert} exactly, so the two are an apples-to-apples
 * comparison of the same logical work over the two APIs; {@code pipeline-bulk} is the third leg
 * (one {@code queueBatch} over all sets).
 *
 * <p>Native-only: the pipeline API has no pgjdbc equivalent, so the runner skips it there (the
 * pgjdbc comparison column for this work is {@code batch-insert}). One unit inserts
 * {@code --batch-size} rows and reports that as its logical op total. Requires the schema (--setup).
 */
public final class PipelineInsertWorkload implements Workload {

    private PgApi.PipelineHandle pipeline;
    private String insertSql;
    private Object[] chunk;
    private int batchSize;
    private int executeEvery;
    private int textLength;

    @Override
    public String name() {
        return "pipeline-insert";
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
        this.executeEvery = Math.max(ctx.batchExecuteEvery, 1);
        this.textLength = ctx.textLength;
        this.pipeline = PgApi.pipelineHandle(c);
        this.insertSql = "INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES ($1, $2, $3)";
        // A chunk never exceeds min(executeEvery, batchSize); batchSize is the safe upper bound.
        this.chunk = new Object[batchSize];
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        OffsetDateTime now = OffsetDateTime.now();
        Object p = pipeline.open();
        try {
            int pending = 0;
            for (int i = 0; i < batchSize; i++) {
                chunk[pending++] = pipeline.queue(
                        p, insertSql, List.of(s.random.nextLong(), WorkloadSupport.text(s.random, textLength), now));
                if (pending >= executeEvery) {
                    flushChunk(p, pending);
                    pending = 0;
                }
            }
            if (pending > 0) {
                flushChunk(p, pending);
            }
        } finally {
            pipeline.close(p);
        }
        return batchSize;
    }

    /** Ends the chunk's section (its implicit-transaction commit, one round trip) and reads its counts. */
    private void flushChunk(Object p, int pending) throws SQLException {
        pipeline.sync(p);
        for (int j = 0; j < pending; j++) {
            pipeline.readCount(chunk[j]);
            chunk[j] = null;
        }
    }
}
