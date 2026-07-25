package org.postgresql.client.bench.db;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Random;

/**
 * Populates {@link SchemaManager#READ_TABLE} with a deterministic data set so
 * read workloads have stable, reproducible rows to fetch. Loads via batched
 * inserts (portable across drivers; no driver-specific COPY API).
 */
public final class DataLoader {

    private static final int LOAD_BATCH = 1000;

    private final ConnectionFactory factory;

    public DataLoader(ConnectionFactory factory) {
        this.factory = factory;
    }

    /**
     * Replace the contents of the read table with exactly {@code rows} rows,
     * generated deterministically from {@code seed}.
     */
    public void load(int rows, long seed) throws SQLException {
        Random random = new Random(seed);
        try (Connection c = factory.open()) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("TRUNCATE TABLE " + SchemaManager.READ_TABLE);
            }
            String sql = "INSERT INTO " + SchemaManager.READ_TABLE + " (id, val1, val2, val3) VALUES (?, ?, ?, ?)";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                int inBatch = 0;
                for (int i = 0; i < rows; i++) {
                    ps.setInt(1, i);
                    ps.setLong(2, random.nextLong());
                    ps.setString(3, randomText(random));
                    ps.setBigDecimal(4, BigDecimal.valueOf(random.nextInt(100_000_000), 2));
                    ps.addBatch();
                    if (++inBatch >= LOAD_BATCH) {
                        ps.executeBatch();
                        inBatch = 0;
                    }
                }
                if (inBatch > 0) {
                    ps.executeBatch();
                }
            }
            c.commit();
        }
    }

    private static String randomText(Random random) {
        // A short, varied string -- enough to exercise text decode without bloat.
        int len = 8 + random.nextInt(24);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append((char) ('a' + random.nextInt(26)));
        }
        return sb.toString();
    }
}
