package org.postgresql.client.core;

/**
 * Parses base-10 integers directly from a byte range without allocating a String. Matches the
 * semantics of {@code Integer.valueOf(s.trim())} / {@code Long.valueOf(s.trim())} exactly:
 * leading/trailing ASCII whitespace (bytes {@code <= 0x20}, per {@link String#trim()}) is skipped,
 * an optional leading '+'/'-' is honored, and any malformed or overflowing input throws
 * {@link NumberFormatException} (the caller rewraps it as a PgException with the same text the
 * former String path produced). Only used for FORMAT_TEXT columns, whose numeric values are pure
 * ASCII, so byte-wise whitespace/sign/digit tests are equivalent to the char-wise String parse.
 */
final class AsciiNumbers {

    private AsciiNumbers() {}

    static int parseInt(byte[] a, int offset, int length) {
        int end = offset + length;
        int i = offset;
        while (i < end && (a[i] & 0xFF) <= ' ') {
            i++;
        }
        while (end > i && (a[end - 1] & 0xFF) <= ' ') {
            end--;
        }
        if (i >= end) {
            throw new NumberFormatException();
        }
        boolean negative = false;
        if (a[i] == '-') {
            negative = true;
            i++;
        } else if (a[i] == '+') {
            i++;
        }
        if (i >= end) {
            throw new NumberFormatException();
        }
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multmin = limit / 10;
        int result = 0;
        while (i < end) {
            int digit = a[i++] - '0';
            if (digit < 0 || digit > 9) {
                throw new NumberFormatException();
            }
            if (result < multmin) {
                throw new NumberFormatException();
            }
            result *= 10;
            if (result < limit + digit) {
                throw new NumberFormatException();
            }
            result -= digit;
        }
        return negative ? result : -result;
    }

    static long parseLong(byte[] a, int offset, int length) {
        int end = offset + length;
        int i = offset;
        while (i < end && (a[i] & 0xFF) <= ' ') {
            i++;
        }
        while (end > i && (a[end - 1] & 0xFF) <= ' ') {
            end--;
        }
        if (i >= end) {
            throw new NumberFormatException();
        }
        boolean negative = false;
        if (a[i] == '-') {
            negative = true;
            i++;
        } else if (a[i] == '+') {
            i++;
        }
        if (i >= end) {
            throw new NumberFormatException();
        }
        long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        long multmin = limit / 10;
        long result = 0;
        while (i < end) {
            int digit = a[i++] - '0';
            if (digit < 0 || digit > 9) {
                throw new NumberFormatException();
            }
            if (result < multmin) {
                throw new NumberFormatException();
            }
            result *= 10;
            if (result < limit + digit) {
                throw new NumberFormatException();
            }
            result -= digit;
        }
        return negative ? result : -result;
    }
}
