package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/** Generated keys via the automatic {@code RETURNING} rewrite against a real server (N3.6). */
class GeneratedKeysIT extends AbstractJdbcPostgresIT {

    @Test
    void insertReturnsGeneratedKey() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table gk (id serial primary key, v text)");
            int updated = st.executeUpdate("insert into gk (v) values ('a')", Statement.RETURN_GENERATED_KEYS);
            assertEquals(1, updated);
            try (ResultSet keys = st.getGeneratedKeys()) {
                assertTrue(keys.next());
                assertEquals(1, keys.getInt("id"));
            }
        }
    }
}
