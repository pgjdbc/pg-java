package org.postgresql.client.bench.cli;

/** Parses human duration strings like {@code 30s}, {@code 2m}, {@code 1h} into nanoseconds. */
final class Durations {

    private Durations() {}

    static long parseNanos(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("empty duration");
        }
        String t = text.trim().toLowerCase();
        char unit = t.charAt(t.length() - 1);
        long multiplierNanos;
        String number;
        if (Character.isDigit(unit)) {
            // Bare number: treat as seconds.
            multiplierNanos = 1_000_000_000L;
            number = t;
        } else {
            number = t.substring(0, t.length() - 1);
            switch (unit) {
                case 's' -> multiplierNanos = 1_000_000_000L;
                case 'm' -> multiplierNanos = 60L * 1_000_000_000L;
                case 'h' -> multiplierNanos = 3600L * 1_000_000_000L;
                default -> throw new IllegalArgumentException("unknown duration unit: " + text);
            }
        }
        try {
            double value = Double.parseDouble(number);
            return (long) (value * multiplierNanos);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid duration: " + text, e);
        }
    }
}
