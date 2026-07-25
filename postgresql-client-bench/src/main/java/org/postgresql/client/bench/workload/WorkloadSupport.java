package org.postgresql.client.bench.workload;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.Random;
import org.postgresql.client.bench.core.BenchmarkContext;

/** Small shared helpers used across workload implementations. */
public final class WorkloadSupport {

    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private WorkloadSupport() {}

    /** Apply the configured query timeout to a statement, if one is set. */
    public static void applyQueryTimeout(Statement st, BenchmarkContext ctx) throws SQLException {
        if (ctx.queryTimeoutSeconds > 0) {
            st.setQueryTimeout(ctx.queryTimeoutSeconds);
        }
    }

    /** Generate a deterministic-per-RNG text value of the given length. */
    public static String text(Random random, int length) {
        char[] buf = new char[Math.max(length, 0)];
        for (int i = 0; i < buf.length; i++) {
            buf[i] = ALPHABET[random.nextInt(ALPHABET.length)];
        }
        return new String(buf);
    }
}
