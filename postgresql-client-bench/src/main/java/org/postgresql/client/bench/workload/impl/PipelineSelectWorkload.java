package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;

/**
 * The read side of the pipeline: each timed unit pipelines {@code --batch-size} primary-key point
 * lookups against the pre-loaded read table, one {@link #sync} per {@code --batch-execute-every}
 * chunk, and streams every row of every result (decoding all columns). It is {@code select-by-id}
 * pipelined -- the same point-lookup and per-row decode, but the round trips collapse from one per
 * lookup to one per chunk -- so comparing the two isolates the read-pipelining win, and exercises
 * the windowed row-buffering path (the pipelining deadlock guard, ADR-0019) that the count-only
 * {@code pipeline-tx}/{@code pipeline-insert} legs never touch.
 *
 * <p>Native-only: the pipeline API has no pgjdbc equivalent, so the runner skips it there (the
 * pgjdbc comparison column is {@code select-by-id}). One unit performs {@code --batch-size} lookups
 * and reports that as its logical op total. Requires the read table (run with --setup --rows N).
 */
public final class PipelineSelectWorkload implements Workload {

    private PgApi.PipelineHandle pipeline;
    private String selectSql;
    private Object[] chunk;
    private int batchSize;
    private int executeEvery;
    private int rows;

    @Override
    public String name() {
        return "pipeline-select";
    }

    @Override
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsPipeline(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = Math.max(ctx.batchSize, 1);
        this.executeEvery = Math.max(ctx.batchExecuteEvery, 1);
        this.rows = Math.max(ctx.rows, 1);
        this.pipeline = PgApi.pipelineHandle(c);
        this.selectSql = "SELECT id, val1, val2, val3 FROM " + SchemaManager.READ_TABLE + " WHERE id = $1";
        this.chunk = new Object[batchSize];
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        Object p = pipeline.open();
        try {
            int pending = 0;
            for (int i = 0; i < batchSize; i++) {
                chunk[pending++] = pipeline.queue(p, selectSql, List.of(s.random.nextInt(rows)));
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

    /** Ends the chunk's section (one round trip) and streams every row of each result. */
    private void flushChunk(Object p, int pending) throws SQLException {
        pipeline.sync(p);
        for (int j = 0; j < pending; j++) {
            pipeline.readRows(chunk[j]);
            chunk[j] = null;
        }
    }
}
