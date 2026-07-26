package org.postgresql.core;

import java.sql.SQLException;
import java.sql.Types;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.TypeInfo}: the per-connection
 * view of PostgreSQL's type catalog that ported code reaches through
 * {@code connection.unwrap(BaseConnection.class).getTypeInfo()} to translate between type OIDs, type
 * names, and JDBC {@link Types} codes.
 *
 * <p>Only the members ported code actually uses are surfaced. pgjdbc's version is also its internal
 * type cache, with mutators ({@code addCoreType}, {@code addDataType}) and iterators over the cache's
 * contents; those describe pgjdbc's cache rather than the database, and pg-java resolves user types
 * through {@code PgConnection.resolveType} instead. Register a codec on the core connection to teach
 * the driver a type.
 *
 * <p>The built-in mappings are answered from the driver's own table with no round trip. A type the
 * table does not know is looked up in the catalog, honoring {@code search_path}, and unknown names
 * resolve to {@code 0} ({@link Oid#UNSPECIFIED}) rather than throwing -- pg-java sends such a value
 * under the unspecified OID and lets the server infer it.
 */
public interface TypeInfo {

    /**
     * The JDBC {@link Types} code for {@code oid}, or {@link Types#OTHER} for a type the driver has
     * no specific mapping for.
     *
     * <p>Unlike pgjdbc this does not query the catalog for an unmapped OID: the query only ever
     * classifies the type as {@code OTHER} anyway, which is what is returned directly.
     */
    int getSQLType(int oid) throws SQLException;

    /** The JDBC {@link Types} code for a type named {@code pgTypeName}; aliases are accepted. */
    int getSQLType(String pgTypeName) throws SQLException;

    /**
     * The OID of the type named {@code pgTypeName}, or {@code 0} when no such type exists. An
     * unqualified name resolves through {@code search_path}, so which type it finds depends on the
     * session's schema search order.
     */
    int getPGType(String pgTypeName) throws SQLException;

    /** The name of the type with this OID, or {@code null} when no such type exists. */
    String getPGType(int oid) throws SQLException;

    /** The element type's OID for an array type, or {@code 0} when {@code oid} is not an array. */
    int getPGArrayElement(int oid) throws SQLException;

    /** The array type's OID for an element type named {@code elementTypeName}, or {@code 0}. */
    int getPGArrayType(String elementTypeName) throws SQLException;

    /** The Java class a value of this type reads as, or {@code null} for an unmapped type. */
    String getJavaClass(int oid) throws SQLException;

    /**
     * The canonical PostgreSQL type name for a SQL alias, matched case-insensitively (for example
     * {@code "boolean"} and {@code "Bool"} both yield {@code "bool"}). An unrecognized name is
     * returned unchanged.
     */
    String getTypeForAlias(String alias);

    /** Whether values of this type are signed numbers. */
    boolean isSigned(int oid);

    /** The column precision for this type and {@code atttypmod}. */
    int getPrecision(int oid, int typmod);

    /** The column scale for this type and {@code atttypmod}. */
    int getScale(int oid, int typmod);

    /**
     * Narrows an OID read as an unsigned 32-bit value to the signed {@code int} the driver uses.
     *
     * @throws SQLException with SQLSTATE 22003 when {@code oid} does not fit in 32 bits
     */
    int longOidToInt(long oid) throws SQLException;

    /** Widens a signed OID back to its unsigned 32-bit value. */
    long intOidToLong(int oid);
}
