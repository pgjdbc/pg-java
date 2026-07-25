package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * {@code setObject(_, _, Types.BOOLEAN)} boolean coercion (N1.12 F3): the explicit true/false token
 * sets are accepted case-insensitively, Boolean/Number pass through, and any other string is rejected
 * with {@link SQLException} rather than silently binding {@code false}.
 */
class PgPreparedStatementBooleanTest {

    @Test
    void acceptsTrueTokens() throws SQLException {
        for (String token : new String[] {"t", "true", "TRUE", "1", "y", "YES", "on", " On "}) {
            assertTrue(PgPreparedStatement.toBoolean(token), token);
        }
    }

    @Test
    void acceptsFalseTokens() throws SQLException {
        for (String token : new String[] {"f", "false", "FALSE", "0", "n", "NO", "off", " Off "}) {
            assertFalse(PgPreparedStatement.toBoolean(token), token);
        }
    }

    @Test
    void passesThroughBooleanAndNumber() throws SQLException {
        assertTrue(PgPreparedStatement.toBoolean(Boolean.TRUE));
        assertFalse(PgPreparedStatement.toBoolean(Boolean.FALSE));
        assertTrue(PgPreparedStatement.toBoolean(3));
        assertFalse(PgPreparedStatement.toBoolean(0));
    }

    @Test
    void rejectsUnrecognizedStrings() {
        for (String token : new String[] {"maybe", "2", "tru", "", "yesno", "-1x"}) {
            assertThrows(SQLException.class, () -> PgPreparedStatement.toBoolean(token), token);
        }
    }
}
