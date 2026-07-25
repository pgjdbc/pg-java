package org.postgresql.client.protocol.message;

/**
 * One column's metadata within a {@link RowDescription}.
 *
 * @param name the column or alias name
 * @param tableOid OID of the source table, or 0 if the column is not a simple table
 *     reference
 * @param columnAttributeNumber the column's attribute number ({@code attnum}) in its
 *     table, or 0 if not applicable
 * @param typeOid OID of the column's data type
 * @param typeSize the type's wire size ({@code typlen}); negative for variable-length
 *     types (-1 varlena, -2 NUL-terminated cstring)
 * @param typeModifier the type modifier ({@code atttypmod}), or -1 if none
 * @param formatCode 0 for text, 1 for binary (see {@code ProtocolConstants})
 */
public record FieldDescription(
        String name,
        int tableOid,
        int columnAttributeNumber,
        int typeOid,
        int typeSize,
        int typeModifier,
        int formatCode) {}
