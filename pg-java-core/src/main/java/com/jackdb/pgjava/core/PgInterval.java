package com.jackdb.pgjava.core;

/**
 * A PostgreSQL {@code interval} value. Postgres intervals carry independent month, day, and
 * microsecond fields (months and days are not normalized to a fixed number of seconds), so no
 * single {@code java.time} type represents them faithfully; this record keeps the fields as the
 * server reports them (ADR-0011).
 *
 * @param years year component
 * @param months month component
 * @param days day component
 * @param hours hour component
 * @param minutes minute component
 * @param seconds whole-second component
 * @param microseconds fractional-second component in microseconds
 */
public record PgInterval(
        int years, int months, int days, int hours, int minutes, int seconds, int microseconds) {

    public static final PgInterval ZERO = new PgInterval(0, 0, 0, 0, 0, 0, 0);
}
