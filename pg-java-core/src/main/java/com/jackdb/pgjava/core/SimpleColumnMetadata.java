package com.jackdb.pgjava.core;

/** A {@link ColumnMetadata} backed by a RowDescription field. */
record SimpleColumnMetadata(
        String name, int typeOid, int typeModifier, int tableOid, int columnAttributeNumber)
        implements ColumnMetadata {}
