package org.postgresql.util;

import java.sql.SQLException;

/**
 * pgjdbc-compatible {@code org.postgresql.util.PGmoney} (N4.3): the {@code money} type as a
 * {@code double} plus a null flag. Parsing matches pgjdbc: a leading {@code (} marks a negative
 * amount, the single-character currency symbol is stripped, and grouping commas are removed.
 */
public class PGmoney extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    /** The amount. Public by pgjdbc convention; client code reads it directly. */
    public double val;

    /** Whether this object represents {@code null::money}. */
    public boolean isNull;

    public PGmoney() {
        setType("money");
    }

    public PGmoney(double value) {
        this();
        val = value;
    }

    public PGmoney(String value) throws SQLException {
        this();
        setValue(value);
    }

    @Override
    public void setValue(String s) throws SQLException {
        isNull = s == null;
        if (s == null) {
            return;
        }
        try {
            boolean negative = s.charAt(0) == '(';
            // Strip the negative parens, then the single-character currency symbol, then any
            // grouping commas; what remains is a plain decimal number.
            String digits = PGtokenizer.removePara(s).substring(1).replace(",", "");
            double parsed = Double.parseDouble(digits);
            val = negative ? -parsed : parsed;
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            throw new PSQLException("Conversion of money failed.", PSQLState.NUMERIC_CONSTANT_OUT_OF_RANGE, e);
        }
    }

    @Override
    public String getValue() {
        if (isNull) {
            return null;
        }
        return val < 0 ? "-$" + (-val) : "$" + val;
    }

    /** Two {@code PGmoney}s are equal when both are null money or hold the same amount. */
    @Override
    public boolean equals(Object obj) {
        if (obj instanceof PGmoney other) {
            if (isNull) {
                return other.isNull;
            }
            return !other.isNull && val == other.val;
        }
        return false;
    }

    @Override
    public int hashCode() {
        return isNull ? 0 : Double.hashCode(val);
    }

    @Override
    public Object clone() throws CloneNotSupportedException {
        return super.clone();
    }
}
