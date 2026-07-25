package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.time.chrono.IsoEra;
import org.junit.jupiter.api.Test;

/**
 * Pins A7-F9: the {@code getDate} text fallback (reached only when the codec yields a non-java.time
 * value) must parse the full PostgreSQL date grammar. The previous fixed 10-char substring silently
 * dropped a trailing " BC" era (turning a BC date into AD) and truncated 5-digit years.
 */
class PgResultSetDateParseTest {

    @Test
    void parsesOrdinaryIsoDate() {
        assertEquals(LocalDate.of(2021, 3, 14), JdbcTemporals.parsePgDate("2021-03-14"));
    }

    @Test
    void takesTheDatePortionOfTimestampText() {
        assertEquals(LocalDate.of(2021, 3, 14), JdbcTemporals.parsePgDate("2021-03-14 12:34:56"));
    }

    @Test
    void honorsBcEraInsteadOfSilentlyDroppingIt() {
        LocalDate bc = JdbcTemporals.parsePgDate("0100-01-01 BC");
        assertEquals(IsoEra.BCE, bc.getEra(), "a BC date must not be read as AD");
        assertEquals(100, bc.get(java.time.temporal.ChronoField.YEAR_OF_ERA));
        assertEquals(1, bc.getMonthValue());
    }

    @Test
    void honorsBcEraOnTimestampText() {
        LocalDate bc = JdbcTemporals.parsePgDate("0044-03-15 12:00:00 BC");
        assertEquals(IsoEra.BCE, bc.getEra());
        assertEquals(44, bc.get(java.time.temporal.ChronoField.YEAR_OF_ERA));
        assertEquals(3, bc.getMonthValue());
    }

    @Test
    void parsesWideFiveDigitYear() {
        assertEquals(LocalDate.of(10000, 1, 1), JdbcTemporals.parsePgDate("10000-01-01"));
    }
}
