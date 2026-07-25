package org.postgresql.client.bench.core;

import org.postgresql.client.bench.db.ConnectionFactory;

/**
 * Immutable, resolved run configuration shared by all workers. Built once by the
 * CLI layer after argument validation.
 */
public final class BenchmarkContext {

    public final ConnectionFactory connectionFactory;

    public final int threads;
    public final int connections;

    /** Whether workers run on virtual threads (pg-java's non-pinning advantage). */
    public final boolean virtualThreads;

    /** Measured run length. Exactly one of durationNanos / count is active. */
    public final long durationNanos;

    public final long count;
    public final boolean durationBased;

    public final long warmupNanos;

    public final int rows;
    public final int batchSize;
    public final int batchExecuteEvery;
    public final int fetchSize;
    public final int prepareThreshold;
    public final long seed;

    public final double readRatio;
    public final int statementsPerTx;
    public final int queryTimeoutSeconds;
    public final int textLength;

    /** Target ops/sec across all workers; 0 = closed-loop (unlimited). */
    public final double ratePerSec;

    /** Number of back-to-back measured phases per workload (>= 1). */
    public final int repeat;

    private BenchmarkContext(Builder b) {
        this.connectionFactory = b.connectionFactory;
        this.threads = b.threads;
        this.connections = b.connections;
        this.virtualThreads = b.virtualThreads;
        this.durationNanos = b.durationNanos;
        this.count = b.count;
        this.durationBased = b.durationBased;
        this.warmupNanos = b.warmupNanos;
        this.rows = b.rows;
        this.batchSize = b.batchSize;
        this.batchExecuteEvery = b.batchExecuteEvery;
        this.fetchSize = b.fetchSize;
        this.prepareThreshold = b.prepareThreshold;
        this.seed = b.seed;
        this.readRatio = b.readRatio;
        this.statementsPerTx = b.statementsPerTx;
        this.queryTimeoutSeconds = b.queryTimeoutSeconds;
        this.textLength = b.textLength;
        this.ratePerSec = b.ratePerSec;
        this.repeat = b.repeat;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private ConnectionFactory connectionFactory;
        private int threads = 1;
        private int connections = 1;
        private boolean virtualThreads = false;
        private long durationNanos;
        private long count;
        private boolean durationBased = true;
        private long warmupNanos;
        private int rows = 1000;
        private int batchSize = 100;
        private int batchExecuteEvery = 100;
        private int fetchSize = 0;
        private int prepareThreshold = 5;
        private long seed = 1L;
        private double readRatio = 0.8;
        private int statementsPerTx = 10;
        private int queryTimeoutSeconds = 0;
        private int textLength = 16;
        private double ratePerSec = 0.0;
        private int repeat = 1;

        public Builder connectionFactory(ConnectionFactory v) {
            this.connectionFactory = v;
            return this;
        }

        public Builder threads(int v) {
            this.threads = v;
            return this;
        }

        public Builder connections(int v) {
            this.connections = v;
            return this;
        }

        public Builder virtualThreads(boolean v) {
            this.virtualThreads = v;
            return this;
        }

        public Builder durationNanos(long v) {
            this.durationNanos = v;
            this.durationBased = true;
            return this;
        }

        public Builder count(long v) {
            this.count = v;
            this.durationBased = false;
            return this;
        }

        public Builder warmupNanos(long v) {
            this.warmupNanos = v;
            return this;
        }

        public Builder rows(int v) {
            this.rows = v;
            return this;
        }

        public Builder batchSize(int v) {
            this.batchSize = v;
            return this;
        }

        public Builder batchExecuteEvery(int v) {
            this.batchExecuteEvery = v;
            return this;
        }

        public Builder fetchSize(int v) {
            this.fetchSize = v;
            return this;
        }

        public Builder prepareThreshold(int v) {
            this.prepareThreshold = v;
            return this;
        }

        public Builder seed(long v) {
            this.seed = v;
            return this;
        }

        public Builder readRatio(double v) {
            this.readRatio = v;
            return this;
        }

        public Builder statementsPerTx(int v) {
            this.statementsPerTx = v;
            return this;
        }

        public Builder queryTimeoutSeconds(int v) {
            this.queryTimeoutSeconds = v;
            return this;
        }

        public Builder textLength(int v) {
            this.textLength = v;
            return this;
        }

        public Builder ratePerSec(double v) {
            this.ratePerSec = v;
            return this;
        }

        public Builder repeat(int v) {
            this.repeat = v;
            return this;
        }

        public BenchmarkContext build() {
            return new BenchmarkContext(this);
        }
    }
}
