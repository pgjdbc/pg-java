package org.postgresql.client.core;

/**
 * A server error raised while running a pipelined batch ({@link CoreConnection#executeBatch}). It
 * carries the update counts of the parameter sets that completed in fully-committed windows before
 * the failing one, so the JDBC layer can build a {@code java.sql.BatchUpdateException} with the same
 * prefix counts. The batch is executed in windows, each an implicit transaction; the window that
 * failed rolled back, so its items are not counted (N5.2).
 */
public final class PgBatchException extends PgException {

    private static final long serialVersionUID = 1L;

    private final long[] updateCounts;

    PgBatchException(PgServerMessage serverMessage, long[] updateCounts) {
        super(serverMessage);
        this.updateCounts = updateCounts.clone();
    }

    /** The update counts of the parameter sets that committed before the failing window. */
    public long[] updateCounts() {
        return updateCounts.clone();
    }
}
