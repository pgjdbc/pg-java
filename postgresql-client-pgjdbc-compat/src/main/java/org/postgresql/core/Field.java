package org.postgresql.core;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.Field}. In pgjdbc this carries
 * a result column's full wire description; ported code and pgjdbc's own tests reach it almost
 * exclusively for the two wire-format constants, which is what
 * {@link org.postgresql.PGResultSetMetaData#getFormat(int)} is defined in terms of.
 *
 * <p>Only those constants are surfaced. The rest of pgjdbc's {@code Field} is a mutable view of
 * decoder state with no stable meaning outside pgjdbc's own executor, and pg-java carries the same
 * facts on {@code org.postgresql.client.core.ColumnMetadata}, which the native result-set metadata
 * already unwraps to.
 */
public final class Field {

    private Field() {}

    /** The column's values arrived in the text wire format. */
    public static final int TEXT_FORMAT = 0;

    /** The column's values arrived in the binary wire format. */
    public static final int BINARY_FORMAT = 1;
}
