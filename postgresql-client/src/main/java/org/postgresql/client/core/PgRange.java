package org.postgresql.client.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A PostgreSQL range value (C10.10): a contiguous interval over an ordered element type, with
 * inclusive/exclusive bounds, optional infinite bounds, and a distinguished empty range.
 *
 * <p>A {@code null} bound denotes an unbounded (infinite) side. The {@code empty} range has no
 * elements; its bound fields are {@code null} and its inclusivity flags are {@code false}.
 *
 * @param <T> the element (subtype) Java type, decoded by the element codec
 */
public final class PgRange<T> {

    private final boolean empty;
    private final @Nullable T lower;
    private final boolean lowerInclusive;
    private final @Nullable T upper;
    private final boolean upperInclusive;

    public PgRange(@Nullable T lower, boolean lowerInclusive, @Nullable T upper, boolean upperInclusive) {
        this.empty = false;
        this.lower = lower;
        this.lowerInclusive = lowerInclusive;
        this.upper = upper;
        this.upperInclusive = upperInclusive;
    }

    private PgRange() {
        this.empty = true;
        this.lower = null;
        this.lowerInclusive = false;
        this.upper = null;
        this.upperInclusive = false;
    }

    /** The empty range (no elements). */
    public static <T> PgRange<T> empty() {
        return new PgRange<>();
    }

    public boolean isEmpty() {
        return empty;
    }

    /** The lower bound, or {@code null} when unbounded below (or empty). */
    public @Nullable T lower() {
        return lower;
    }

    public boolean isLowerInclusive() {
        return lowerInclusive;
    }

    /** The upper bound, or {@code null} when unbounded above (or empty). */
    public @Nullable T upper() {
        return upper;
    }

    public boolean isUpperInclusive() {
        return upperInclusive;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PgRange<?> other)) {
            return false;
        }
        return empty == other.empty
                && lowerInclusive == other.lowerInclusive
                && upperInclusive == other.upperInclusive
                && Objects.equals(lower, other.lower)
                && Objects.equals(upper, other.upper);
    }

    @Override
    public int hashCode() {
        return Objects.hash(empty, lower, lowerInclusive, upper, upperInclusive);
    }

    @Override
    public String toString() {
        if (empty) {
            return "empty";
        }
        return (lowerInclusive ? "[" : "(")
                + (lower == null ? "" : lower)
                + ","
                + (upper == null ? "" : upper)
                + (upperInclusive ? "]" : ")");
    }
}
