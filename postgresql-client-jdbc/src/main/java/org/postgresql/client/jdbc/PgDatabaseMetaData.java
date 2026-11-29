package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.RowIdLifetime;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.core.HostAndPort;
import org.postgresql.client.core.Oids;
import org.postgresql.client.jdbc.internal.JdbcTypes;

/**
 * {@link DatabaseMetaData} (C23.12): product/driver identification, identifier handling, capability
 * flags, and transaction support. The primary catalog query methods -- {@code getTables},
 * {@code getColumns}, {@code getSchemas}, {@code getCatalogs}, {@code getPrimaryKeys},
 * {@code getImportedKeys}/{@code getExportedKeys}/{@code getCrossReference}, {@code getIndexInfo},
 * {@code getProcedures}, {@code getFunctions}, {@code getProcedureColumns},
 * {@code getFunctionColumns}, {@code getBestRowIdentifier}, {@code getVersionColumns},
 * {@code getAttributes}, the {@code *Privileges}, and the UDT queries -- run real
 * {@code pg_catalog} queries (N3.3, N3.11).
 *
 * <p>Three methods return a correctly-shaped but empty result set, because PostgreSQL has nothing
 * to put in them rather than because the query is unwritten:
 * {@code getSuperTypes}/{@code getSuperTables} describe SQL:1999 typed-table inheritance, which
 * PostgreSQL does not have (its table inheritance is a different feature, not a type hierarchy),
 * and {@code getPseudoColumns} is for columns usable as row identifiers that {@code getColumns}
 * omits -- PostgreSQL's system columns are not that. pgjdbc throws
 * {@code SQLFeatureNotSupported} for all three; an empty result is the same answer without
 * breaking a caller that is only surveying. See {@code docs/jdbc-conformance-matrix.md}.
 */
final class PgDatabaseMetaData implements DatabaseMetaData {

    private final PgConnection connection;

    PgDatabaseMetaData(PgConnection connection) {
        this.connection = connection;
    }

    private String serverVersion() {
        String version = connection.core().parameters().get("server_version");
        return version == null ? "" : version;
    }

    private int versionPart(int index) {
        String[] parts = serverVersion().split("[. ]");
        if (index < parts.length) {
            try {
                return Integer.parseInt(parts[index]);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    // -- Product / driver identification. --

    @Override
    public String getDatabaseProductName() {
        return "PostgreSQL";
    }

    @Override
    public String getDatabaseProductVersion() {
        return serverVersion();
    }

    @Override
    public int getDatabaseMajorVersion() {
        return versionPart(0);
    }

    @Override
    public int getDatabaseMinorVersion() {
        return versionPart(1);
    }

    @Override
    public String getDriverName() {
        // pgjdbc-identical (org.postgresql.util.DriverInfo.DRIVER_NAME) so driver-name-based
        // dialect autodetection (Flyway and similar tooling) and pgjdbc drop-in parity match.
        return "PostgreSQL JDBC Driver";
    }

    @Override
    public String getDriverVersion() {
        return getDriverMajorVersion() + "." + getDriverMinorVersion();
    }

    @Override
    public int getDriverMajorVersion() {
        return 0;
    }

    @Override
    public int getDriverMinorVersion() {
        return 1;
    }

    @Override
    public int getJDBCMajorVersion() {
        return 4;
    }

    @Override
    public int getJDBCMinorVersion() {
        return 3;
    }

    @Override
    public Connection getConnection() {
        return connection;
    }

    /**
     * The URL this connection's coordinates reconstruct to, as
     * {@code jdbc:postgresql://host[:port][,host2...]/database}. Every configured host is listed, in
     * order, because a caller reconnecting from this URL should follow the same failover policy the
     * original connection did -- not pin itself to whichever host happened to answer.
     *
     * <p>Connection properties are deliberately not reproduced: the credentials among them must not
     * be handed out through a metadata getter (ADR-0010), and a partial property list would be worse
     * than none. A caller reconnecting from this URL supplies its own properties, which is what
     * pgjdbc's own test utilities do.
     */
    @Override
    public String getURL() {
        StringBuilder url = new StringBuilder("jdbc:postgresql://");
        String separator = "";
        for (HostAndPort target : connection.config().hosts()) {
            url.append(separator).append(target.host());
            if (target.port() != HostAndPort.DEFAULT_PORT) {
                url.append(':').append(target.port());
            }
            separator = ",";
        }
        return url.append('/').append(connection.config().database()).toString();
    }

    @Override
    public String getUserName() {
        return connection.config().user();
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        return connection.isReadOnly();
    }

    // -- Identifiers and syntax. --

    @Override
    public String getIdentifierQuoteString() {
        return "\"";
    }

    @Override
    public String getSearchStringEscape() {
        return "\\";
    }

    @Override
    public String getExtraNameCharacters() {
        return "";
    }

    @Override
    public String getSQLKeywords() {
        // pgjdbc's curated list: PostgreSQL keywords that are not SQL:2003 keywords (its suite
        // checks uniqueness, the SQL:2003 exclusion, and the presence of e.g. "reindex").
        return "abort,access,aggregate,also,analyse,analyze,backward,bit,cache,checkpoint,class,"
                + "cluster,comment,comments,concurrently,connection,conversion,copy,csv,"
                + "database,delimiter,delimiters,disable,do,enable,encoding,encrypted,exclusive,"
                + "explain,force,forward,freeze,greatest,handler,header,ilike,immutable,"
                + "implicit,index,indexes,inherit,inherits,instead,isnull,least,limit,listen,"
                + "load,location,lock,mode,move,nothing,notify,notnull,nowait,off,offset,oids,"
                + "operator,owned,owner,password,prepared,procedural,quote,reassign,recheck,"
                + "reindex,rename,replace,reset,restrict,returning,rule,setof,share,show,stable,"
                + "statistics,stdin,stdout,storage,strict,sysid,tablespace,temp,template,"
                + "truncate,trusted,unencrypted,unlisten,until,vacuum,valid,validator,verbose,"
                + "volatile";
    }

    @Override
    public String getNumericFunctions() {
        return "abs,ceil,floor,round,sqrt,power,random,mod,trunc";
    }

    @Override
    public String getStringFunctions() {
        return "length,lower,upper,substring,trim,replace,position,concat";
    }

    @Override
    public String getSystemFunctions() {
        return "current_database,current_schema,current_user,version";
    }

    @Override
    public String getTimeDateFunctions() {
        return "now,current_date,current_time,current_timestamp,extract,date_part,age";
    }

    @Override
    public boolean supportsMixedCaseIdentifiers() {
        return false;
    }

    @Override
    public boolean storesUpperCaseIdentifiers() {
        return false;
    }

    @Override
    public boolean storesLowerCaseIdentifiers() {
        return true;
    }

    @Override
    public boolean storesMixedCaseIdentifiers() {
        return false;
    }

    @Override
    public boolean supportsMixedCaseQuotedIdentifiers() {
        return true;
    }

    @Override
    public boolean storesUpperCaseQuotedIdentifiers() {
        return false;
    }

    @Override
    public boolean storesLowerCaseQuotedIdentifiers() {
        return false;
    }

    @Override
    public boolean storesMixedCaseQuotedIdentifiers() {
        return true;
    }

    // -- Catalog / schema terminology. --

    @Override
    public String getCatalogTerm() {
        return "database";
    }

    @Override
    public String getSchemaTerm() {
        return "schema";
    }

    @Override
    public String getProcedureTerm() {
        return "function";
    }

    @Override
    public String getCatalogSeparator() {
        return ".";
    }

    @Override
    public boolean isCatalogAtStart() {
        return true;
    }

    @Override
    public boolean supportsSchemasInDataManipulation() {
        return true;
    }

    @Override
    public boolean supportsSchemasInProcedureCalls() {
        return true;
    }

    @Override
    public boolean supportsSchemasInTableDefinitions() {
        return true;
    }

    @Override
    public boolean supportsSchemasInIndexDefinitions() {
        return true;
    }

    @Override
    public boolean supportsSchemasInPrivilegeDefinitions() {
        return true;
    }

    @Override
    public boolean supportsCatalogsInDataManipulation() {
        return false;
    }

    @Override
    public boolean supportsCatalogsInProcedureCalls() {
        return false;
    }

    @Override
    public boolean supportsCatalogsInTableDefinitions() {
        return false;
    }

    @Override
    public boolean supportsCatalogsInIndexDefinitions() {
        return false;
    }

    @Override
    public boolean supportsCatalogsInPrivilegeDefinitions() {
        return false;
    }

    // -- Feature support flags. --

    @Override
    public boolean allProceduresAreCallable() {
        return true;
    }

    @Override
    public boolean allTablesAreSelectable() {
        return true;
    }

    @Override
    public boolean nullsAreSortedHigh() {
        return true;
    }

    @Override
    public boolean nullsAreSortedLow() {
        return false;
    }

    @Override
    public boolean nullsAreSortedAtStart() {
        return false;
    }

    @Override
    public boolean nullsAreSortedAtEnd() {
        return false;
    }

    @Override
    public boolean usesLocalFiles() {
        return false;
    }

    @Override
    public boolean usesLocalFilePerTable() {
        return false;
    }

    @Override
    public boolean supportsAlterTableWithAddColumn() {
        return true;
    }

    @Override
    public boolean supportsAlterTableWithDropColumn() {
        return true;
    }

    @Override
    public boolean supportsColumnAliasing() {
        return true;
    }

    @Override
    public boolean nullPlusNonNullIsNull() {
        return true;
    }

    @Override
    public boolean supportsConvert() {
        return false;
    }

    @Override
    public boolean supportsConvert(int fromType, int toType) {
        return false;
    }

    @Override
    public boolean supportsTableCorrelationNames() {
        return true;
    }

    @Override
    public boolean supportsDifferentTableCorrelationNames() {
        return false;
    }

    @Override
    public boolean supportsExpressionsInOrderBy() {
        return true;
    }

    @Override
    public boolean supportsOrderByUnrelated() {
        return true;
    }

    @Override
    public boolean supportsGroupBy() {
        return true;
    }

    @Override
    public boolean supportsGroupByUnrelated() {
        return true;
    }

    @Override
    public boolean supportsGroupByBeyondSelect() {
        return true;
    }

    @Override
    public boolean supportsLikeEscapeClause() {
        return true;
    }

    @Override
    public boolean supportsMultipleResultSets() {
        return false;
    }

    @Override
    public boolean supportsMultipleTransactions() {
        return true;
    }

    @Override
    public boolean supportsNonNullableColumns() {
        return true;
    }

    @Override
    public boolean supportsMinimumSQLGrammar() {
        return true;
    }

    @Override
    public boolean supportsCoreSQLGrammar() {
        return false;
    }

    @Override
    public boolean supportsExtendedSQLGrammar() {
        return false;
    }

    @Override
    public boolean supportsANSI92EntryLevelSQL() {
        return true;
    }

    @Override
    public boolean supportsANSI92IntermediateSQL() {
        return false;
    }

    @Override
    public boolean supportsANSI92FullSQL() {
        return false;
    }

    @Override
    public boolean supportsIntegrityEnhancementFacility() {
        return true;
    }

    @Override
    public boolean supportsOuterJoins() {
        return true;
    }

    @Override
    public boolean supportsFullOuterJoins() {
        return true;
    }

    @Override
    public boolean supportsLimitedOuterJoins() {
        return true;
    }

    @Override
    public boolean supportsPositionedDelete() {
        return false;
    }

    @Override
    public boolean supportsPositionedUpdate() {
        return false;
    }

    @Override
    public boolean supportsSelectForUpdate() {
        return true;
    }

    @Override
    public boolean supportsStoredProcedures() {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInComparisons() {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInExists() {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInIns() {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInQuantifieds() {
        return true;
    }

    @Override
    public boolean supportsCorrelatedSubqueries() {
        return true;
    }

    @Override
    public boolean supportsUnion() {
        return true;
    }

    @Override
    public boolean supportsUnionAll() {
        return true;
    }

    @Override
    public boolean supportsOpenCursorsAcrossCommit() {
        return false;
    }

    @Override
    public boolean supportsOpenCursorsAcrossRollback() {
        return false;
    }

    @Override
    public boolean supportsOpenStatementsAcrossCommit() {
        return true;
    }

    @Override
    public boolean supportsOpenStatementsAcrossRollback() {
        return true;
    }

    @Override
    public boolean supportsStoredFunctionsUsingCallSyntax() {
        return false;
    }

    @Override
    public boolean supportsSavepoints() {
        return true;
    }

    @Override
    public boolean supportsNamedParameters() {
        return false;
    }

    @Override
    public boolean supportsBatchUpdates() {
        return true;
    }

    @Override
    public boolean locatorsUpdateCopy() {
        return false;
    }

    @Override
    public boolean supportsStatementPooling() {
        return false;
    }

    @Override
    public boolean autoCommitFailureClosesAllResultSets() {
        return false;
    }

    @Override
    public boolean generatedKeyAlwaysReturned() {
        return false;
    }

    // -- Limits (0 = no known limit). --

    @Override
    public int getMaxBinaryLiteralLength() {
        return 0;
    }

    @Override
    public int getMaxCharLiteralLength() {
        return 0;
    }

    @Override
    public int getMaxColumnNameLength() {
        return 63;
    }

    @Override
    public int getMaxColumnsInGroupBy() {
        return 0;
    }

    @Override
    public int getMaxColumnsInIndex() {
        return 32;
    }

    @Override
    public int getMaxColumnsInOrderBy() {
        return 0;
    }

    @Override
    public int getMaxColumnsInSelect() {
        return 0;
    }

    @Override
    public int getMaxColumnsInTable() {
        return 1600;
    }

    @Override
    public int getMaxConnections() {
        return 0;
    }

    @Override
    public int getMaxCursorNameLength() {
        return 63;
    }

    @Override
    public int getMaxIndexLength() {
        return 0;
    }

    @Override
    public int getMaxSchemaNameLength() {
        return 63;
    }

    @Override
    public int getMaxProcedureNameLength() {
        return 63;
    }

    @Override
    public int getMaxCatalogNameLength() {
        return 63;
    }

    @Override
    public int getMaxRowSize() {
        return 0;
    }

    @Override
    public boolean doesMaxRowSizeIncludeBlobs() {
        return false;
    }

    @Override
    public int getMaxStatementLength() {
        return 0;
    }

    @Override
    public int getMaxStatements() {
        return 0;
    }

    @Override
    public int getMaxTableNameLength() {
        return 63;
    }

    @Override
    public int getMaxTablesInSelect() {
        return 0;
    }

    @Override
    public int getMaxUserNameLength() {
        return 63;
    }

    // -- Transactions. --

    @Override
    public boolean supportsTransactions() {
        return true;
    }

    @Override
    public int getDefaultTransactionIsolation() {
        return Connection.TRANSACTION_READ_COMMITTED;
    }

    @Override
    public boolean supportsTransactionIsolationLevel(int level) {
        return level == Connection.TRANSACTION_READ_UNCOMMITTED
                || level == Connection.TRANSACTION_READ_COMMITTED
                || level == Connection.TRANSACTION_REPEATABLE_READ
                || level == Connection.TRANSACTION_SERIALIZABLE;
    }

    @Override
    public boolean supportsDataDefinitionAndDataManipulationTransactions() {
        return true;
    }

    @Override
    public boolean supportsDataManipulationTransactionsOnly() {
        return false;
    }

    @Override
    public boolean dataDefinitionCausesTransactionCommit() {
        return false;
    }

    @Override
    public boolean dataDefinitionIgnoredInTransactions() {
        return false;
    }

    // -- Result set support. --

    @Override
    public boolean supportsResultSetType(int type) {
        return type == ResultSet.TYPE_FORWARD_ONLY || type == ResultSet.TYPE_SCROLL_INSENSITIVE;
    }

    @Override
    public boolean supportsResultSetConcurrency(int type, int concurrency) {
        return (type == ResultSet.TYPE_FORWARD_ONLY || type == ResultSet.TYPE_SCROLL_INSENSITIVE)
                && concurrency == ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public boolean ownUpdatesAreVisible(int type) {
        return false;
    }

    @Override
    public boolean ownDeletesAreVisible(int type) {
        return false;
    }

    @Override
    public boolean ownInsertsAreVisible(int type) {
        return false;
    }

    @Override
    public boolean othersUpdatesAreVisible(int type) {
        return false;
    }

    @Override
    public boolean othersDeletesAreVisible(int type) {
        return false;
    }

    @Override
    public boolean othersInsertsAreVisible(int type) {
        return false;
    }

    @Override
    public boolean updatesAreDetected(int type) {
        return false;
    }

    @Override
    public boolean deletesAreDetected(int type) {
        return false;
    }

    @Override
    public boolean insertsAreDetected(int type) {
        return false;
    }

    @Override
    public boolean supportsResultSetHoldability(int holdability) {
        return holdability == ResultSet.HOLD_CURSORS_OVER_COMMIT || holdability == ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public int getResultSetHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public RowIdLifetime getRowIdLifetime() {
        return RowIdLifetime.ROWID_UNSUPPORTED;
    }

    @Override
    public int getSQLStateType() {
        return sqlStateSQL;
    }

    @Override
    public boolean supportsGetGeneratedKeys() {
        return true;
    }

    @Override
    public boolean supportsMultipleOpenResults() {
        return false;
    }

    // -- Catalog query plumbing (C23.16). --

    /** Maps one row of a catalog query result into the JDBC column shape. */
    private interface RowMapper {
        Object[] map(ResultSet rs) throws SQLException;
    }

    /** Runs a parameterized catalog query and materializes its rows via {@code mapper}. */
    private List<Object[]> query(String sql, List<Object> params, RowMapper mapper) throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapper.map(rs));
                }
            }
        }
        return rows;
    }

    /** A null pattern matches everything; otherwise it is used as a SQL LIKE pattern. */
    private static String pattern(String value) {
        return value == null ? "%" : value;
    }

    /**
     * Whether the catalog argument selects this database (pgjdbc parity): null means "any", and
     * only the current database name matches otherwise -- the argument is not a pattern, and JDBC's
     * empty string means "entities without a catalog", which PostgreSQL has none of. Methods return
     * an empty result for a non-selecting catalog.
     */
    private boolean catalogSelects(String catalog) {
        return catalog == null || catalog.equals(catalogName());
    }

    private String catalogName() {
        return connection.config().database();
    }

    // -- Catalog result sets (C23.16). --

    /**
     * The {@code pg_description} text of an object, as obj_description/col_description return it.
     * Those are SQL-language functions before PostgreSQL 14, parsed with the caller's search_path,
     * and their bodies compare oid = int4 and oid = regclass, so a search_path schema could supply
     * either operator. This reads the catalog directly with pg_catalog's operators.
     */
    private static String description(String objectOid, String catalog, String subId) {
        return "(SELECT d.description FROM pg_catalog.pg_description d WHERE d.objoid OPERATOR(pg_catalog.=) "
                + objectOid + " AND d.classoid OPERATOR(pg_catalog.=) 'pg_catalog." + catalog
                + "'::pg_catalog.regclass AND d.objsubid OPERATOR(pg_catalog.=) " + subId + ")";
    }

    @Override
    public ResultSet getTables(String catalog, String schemaPattern, String tableNamePattern, String[] types)
            throws SQLException {
        // Operators with no exact pg_catalog match for their argument types (name LIKE varchar,
        // oid = int4, ...) are written OPERATOR(pg_catalog.op): otherwise an exact match from any
        // search_path schema would win.
        String sql = "SELECT n.nspname AS schem, c.relname AS name, c.relkind AS kind, "
                + description("c.oid", "pg_class", "0") + " AS remarks "
                + "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE c.relkind IN ('r','p','v','m','f','i','I','S','c') AND n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY c.relkind, n.nspname, c.relname";
        List<String> wanted = types == null ? null : List.of(types);
        List<Object[]> rows = new ArrayList<>();
        List<Object[]> found = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schemaPattern), pattern(tableNamePattern)), rs -> {
                    String type = tableType(rs.getString("kind"), rs.getString("schem"));
                    return new Object[] {
                        catalogName(),
                        rs.getString("schem"),
                        rs.getString("name"),
                        type,
                        rs.getString("remarks"),
                        null,
                        null,
                        null,
                        null,
                        null
                    };
                });
        for (Object[] row : found) {
            if (wanted == null || wanted.contains((String) row[3])) {
                rows.add(row);
            }
        }
        return ResultSets.of(
                rows,
                "TABLE_CAT",
                "TABLE_SCHEM",
                "TABLE_NAME",
                "TABLE_TYPE",
                "REMARKS",
                "TYPE_CAT",
                "TYPE_SCHEM",
                "TYPE_NAME",
                "SELF_REFERENCING_COL_NAME",
                "REF_GENERATION");
    }

    /**
     * pgjdbc's TABLE_TYPE classification: the relkind picks the base kind and the schema decides
     * the SYSTEM/TEMPORARY variants ({@code pg_catalog}/{@code information_schema} are system,
     * {@code pg_toast} is toast, {@code pg_temp_*} are temporary).
     */
    static String tableType(String relkind, String schema) {
        boolean system = "pg_catalog".equals(schema) || "information_schema".equals(schema);
        boolean toast = schema != null && schema.startsWith("pg_toast");
        boolean temp = schema != null && schema.startsWith("pg_temp_");
        return switch (relkind) {
            case null -> "TABLE";
            case "r" -> toast ? "SYSTEM TOAST TABLE" : system ? "SYSTEM TABLE" : temp ? "TEMPORARY TABLE" : "TABLE";
            case "p" -> temp ? "TEMPORARY TABLE" : "PARTITIONED TABLE";
            case "v" -> system ? "SYSTEM VIEW" : temp ? "TEMPORARY VIEW" : "VIEW";
            case "m" -> "MATERIALIZED VIEW";
            case "f" -> "FOREIGN TABLE";
            case "i" -> toast ? "SYSTEM TOAST INDEX" : system ? "SYSTEM INDEX" : temp ? "TEMPORARY INDEX" : "INDEX";
            case "I" -> "PARTITIONED INDEX";
            case "S" -> temp ? "TEMPORARY SEQUENCE" : "SEQUENCE";
            case "c" -> "TYPE";
            default -> "TABLE";
        };
    }

    @Override
    public ResultSet getColumns(String catalog, String schemaPattern, String tableNamePattern, String columnNamePattern)
            throws SQLException {
        // pg_attribute.attidentity appeared in PostgreSQL 10 and attgenerated in 12; selecting
        // them unconditionally errored the whole method on older supported servers (N1.18
        // residual). Below each floor the feature cannot exist, so select an empty literal.
        int major = getDatabaseMajorVersion();
        String identityExpr = major >= 10 ? "a.attidentity" : "''";
        String generatedExpr = major >= 12 ? "a.attgenerated" : "''";
        String sql = "SELECT n.nspname AS schem, c.relname AS tbl, a.attname AS col, a.atttypid AS typid, "
                + "pg_catalog.row_number() OVER (PARTITION BY c.oid ORDER BY a.attnum) AS ord, "
                + "a.attnotnull AS notnull, a.atttypmod AS typmod, "
                + "t.typtype AS typtype, t.typbasetype AS basetype, t.typtypmod AS domtypmod, "
                + "t.typnotnull AS domnotnull, "
                + "t.typname AS typname, "
                + "pg_catalog.pg_get_expr(ad.adbin, ad.adrelid) AS def, "
                + description("c.oid", "pg_class", "a.attnum") + " AS remarks, "
                + identityExpr + " AS identity, " + generatedExpr + " AS generated "
                + "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid "
                + "JOIN pg_catalog.pg_type t ON t.oid = a.atttypid "
                + "LEFT JOIN pg_catalog.pg_attrdef ad ON ad.adrelid = c.oid AND ad.adnum = a.attnum "
                + "WHERE a.attnum > 0 AND NOT a.attisdropped AND c.relkind IN ('r','p','v','m','f') "
                + "AND n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY n.nspname, c.relname, a.attnum";
        // ORDINAL_POSITION renumbers over the table's live columns; the column-name filter must
        // not affect it, so it applies outside the window (getColumns(..., "quest") still reports
        // the column's real ordinal).
        sql = "SELECT * FROM (" + sql.replace(" ORDER BY n.nspname, c.relname, a.attnum", "") + ") cols "
                + "WHERE cols.col OPERATOR(pg_catalog.~~) ? ORDER BY cols.schem, cols.tbl, cols.ord";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(
                        sql,
                        List.of(pattern(schemaPattern), pattern(tableNamePattern), pattern(columnNamePattern)),
                        rs -> {
                            int oid = rs.getInt("typid");
                            int typmod = rs.getInt("typmod");
                            // A domain column carries the domain's OID and no column typmod; its size, scale and
                            // NOT NULL come from the domain's base type and the domain's own typtypmod/typnotnull,
                            // matching pgjdbc. A base type is its own base with the column typmod.
                            boolean domain = "d".equals(rs.getString("typtype"));
                            int baseOid = domain ? rs.getInt("basetype") : oid;
                            Integer columnSize;
                            Integer decimalDigits;
                            if (domain) {
                                int domTypmod = rs.getInt("domtypmod");
                                decimalDigits = JdbcTypes.scale(baseOid, typmod);
                                if (domTypmod == -1) {
                                    columnSize = JdbcTypes.precision(baseOid, typmod);
                                } else if (baseOid == Oids.NUMERIC) {
                                    decimalDigits = JdbcTypes.scale(baseOid, domTypmod);
                                    columnSize = JdbcTypes.precision(baseOid, domTypmod);
                                } else {
                                    columnSize = domTypmod;
                                }
                            } else {
                                // An array column reports its element type's size/scale for the
                                // column typmod (numeric(5,2)[] -> 5/2), matching pgjdbc.
                                int elementOid = JdbcTypes.arrayElementOid(oid);
                                int sizeOid = elementOid != Oids.UNSPECIFIED ? elementOid : oid;
                                columnSize = JdbcTypes.precision(sizeOid, typmod);
                                decimalDigits = JdbcTypes.scale(sizeOid, typmod);
                            }
                            boolean notNull = rs.getBoolean("notnull") || (domain && rs.getBoolean("domnotnull"));
                            boolean identity = !rs.getString("identity").isEmpty();
                            boolean generated = !rs.getString("generated").isEmpty();
                            // TYPE_NAME is pg_type.typname (pgjdbc parity: arrays as "_int4", not the
                            // format_type spelling), with a nextval() default promoting the integer types
                            // to their serial spellings and marking the column auto-increment, as pgjdbc
                            // does (DatabaseMetaDataTest serialColumns/arrayTypeInfo).
                            String typeName = rs.getString("typname");
                            String def = rs.getString("def");
                            boolean autoIncrement = identity;
                            if (def != null && def.contains("nextval(")) {
                                autoIncrement = true;
                                typeName = switch (typeName) {
                                    case "int2" -> "smallserial";
                                    case "int4" -> "serial";
                                    case "int8" -> "bigserial";
                                    default -> typeName;
                                };
                            }
                            // Character and binary types report CHAR_OCTET_LENGTH equal to COLUMN_SIZE.
                            // A domain column's DATA_TYPE is DISTINCT (pgjdbc parity); its TYPE_NAME
                            // stays the domain's name.
                            int sqlType = domain ? java.sql.Types.DISTINCT : JdbcTypes.sqlType(oid);
                            Integer charOctetLength =
                                    switch (sqlType) {
                                        case java.sql.Types.CHAR,
                                                java.sql.Types.VARCHAR,
                                                java.sql.Types.LONGVARCHAR,
                                                java.sql.Types.BINARY,
                                                java.sql.Types.VARBINARY,
                                                java.sql.Types.LONGVARBINARY -> columnSize;
                                        default -> null;
                                    };
                            return new Object[] {
                                catalogName(),
                                rs.getString("schem"),
                                rs.getString("tbl"),
                                rs.getString("col"),
                                sqlType,
                                typeName,
                                columnSize,
                                null,
                                decimalDigits,
                                10,
                                notNull ? columnNoNulls : columnNullable,
                                rs.getString("remarks"),
                                def,
                                0,
                                0,
                                charOctetLength,
                                rs.getInt("ord"),
                                notNull ? "NO" : "YES",
                                null,
                                null,
                                null,
                                // SOURCE_DATA_TYPE: the domain's base-type JDBC code for a
                                // DISTINCT column (pgjdbc parity), null otherwise.
                                domain ? (short) JdbcTypes.sqlType(baseOid) : null,
                                autoIncrement ? "YES" : "NO",
                                generated ? "YES" : "NO"
                            };
                        });
        return ResultSets.of(
                rows,
                "TABLE_CAT",
                "TABLE_SCHEM",
                "TABLE_NAME",
                "COLUMN_NAME",
                "DATA_TYPE",
                "TYPE_NAME",
                "COLUMN_SIZE",
                "BUFFER_LENGTH",
                "DECIMAL_DIGITS",
                "NUM_PREC_RADIX",
                "NULLABLE",
                "REMARKS",
                "COLUMN_DEF",
                "SQL_DATA_TYPE",
                "SQL_DATETIME_SUB",
                "CHAR_OCTET_LENGTH",
                "ORDINAL_POSITION",
                "IS_NULLABLE",
                "SCOPE_CATALOG",
                "SCOPE_SCHEMA",
                "SCOPE_TABLE",
                "SOURCE_DATA_TYPE",
                "IS_AUTOINCREMENT",
                "IS_GENERATEDCOLUMN");
    }

    @Override
    public ResultSet getSchemas() throws SQLException {
        return getSchemas(null, null);
    }

    @Override
    public ResultSet getSchemas(String catalog, String schemaPattern) throws SQLException {
        String sql = "SELECT nspname AS schem FROM pg_catalog.pg_namespace "
                + "WHERE nspname OPERATOR(pg_catalog.~~) ? AND nspname OPERATOR(pg_catalog.!~~) 'pg\\_toast%' AND nspname OPERATOR(pg_catalog.!~~) 'pg\\_temp%' "
                + "ORDER BY nspname";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schemaPattern)), rs ->
                        new Object[] {rs.getString("schem"), catalogName()});
        return ResultSets.of(rows, "TABLE_SCHEM", "TABLE_CATALOG");
    }

    @Override
    public ResultSet getCatalogs() throws SQLException {
        String sql = "SELECT datname FROM pg_catalog.pg_database "
                + "WHERE datallowconn AND NOT datistemplate ORDER BY datname";
        List<Object[]> rows = query(sql, List.of(), rs -> new Object[] {rs.getString("datname")});
        return ResultSets.of(rows, "TABLE_CAT");
    }

    /** pgjdbc's table-type vocabulary, alphabetical: the classifications {@link #tableType} produces. */
    private static final String[] TABLE_TYPES = {
        "FOREIGN TABLE",
        "INDEX",
        "MATERIALIZED VIEW",
        "PARTITIONED INDEX",
        "PARTITIONED TABLE",
        "SEQUENCE",
        "SYSTEM INDEX",
        "SYSTEM TABLE",
        "SYSTEM TOAST INDEX",
        "SYSTEM TOAST TABLE",
        "SYSTEM VIEW",
        "TABLE",
        "TEMPORARY INDEX",
        "TEMPORARY SEQUENCE",
        "TEMPORARY TABLE",
        "TEMPORARY VIEW",
        "TYPE",
        "VIEW"
    };

    @Override
    public ResultSet getTableTypes() {
        List<Object[]> rows = new ArrayList<>();
        for (String type : TABLE_TYPES) {
            rows.add(new Object[] {type});
        }
        return ResultSets.of(rows, "TABLE_TYPE");
    }

    // -- Portable index/constraint key expansion (pre-9.4 servers). ---------------------------
    //
    // `unnest(...) WITH ORDINALITY` needs PostgreSQL 9.4 and `LATERAL` needs 9.3, so the obvious
    // spelling of "expand indkey into (column, position) pairs" fails on the older half of the
    // supported range (ADR-0004: 9.1-18). `information_schema._pg_expandarray` has returned exactly
    // that pair -- (x, n), n being 1-based -- since 8.x, and a set-returning function in a subquery's
    // target list is valid everywhere. pgjdbc uses the same construct for the same reason.
    //
    // One formulation for every server rather than a version branch: metadata queries are not hot,
    // and two spellings of the same query is two things to keep correct. The cost is that the SRF is
    // evaluated before the outer predicates filter, which pgjdbc has shipped with for years.

    /** {@code FROM} clause exposing pg_index as {@code ix} with the expanded key pair {@code ix.k}. */
    private static final String EXPANDED_INDKEY =
            "(SELECT i.*, information_schema._pg_expandarray(i.indkey) AS k FROM pg_catalog.pg_index i) ix ";

    /** The 1-based position of the current key column within {@link #EXPANDED_INDKEY}. */
    private static final String INDKEY_ORD = "(ix.k).n";

    /** The {@code pg_attribute.attnum} of the current key column (0 for an expression index). */
    private static final String INDKEY_ATTNUM = "(ix.k).x";

    /** The 1-based position of the current key column within an expanded {@code pg_constraint.conkey}. */
    private static final String CONKEY_ORD = "(con.k).n";

    /** The {@code pg_attribute.attnum} of the current constrained column. */
    private static final String CONKEY_ATTNUM = "(con.k).x";

    @Override
    public ResultSet getPrimaryKeys(String catalog, String schema, String table) throws SQLException {
        // An INCLUDE column (PG 11+) is part of indkey but not of the key proper; JDBC's primary
        // key is only the first indnkeyatts entries, as pgjdbc reports.
        String keyOnly = getDatabaseMajorVersion() >= 11 ? "AND " + INDKEY_ORD + " <= ix.indnkeyatts " : "";
        String sql = "SELECT n.nspname AS schem, c.relname AS tbl, a.attname AS col, " + INDKEY_ORD + " AS seq, "
                + "ci.relname AS pk "
                + "FROM " + EXPANDED_INDKEY
                + "JOIN pg_catalog.pg_class c ON c.oid = ix.indrelid "
                + "JOIN pg_catalog.pg_class ci ON ci.oid = ix.indexrelid "
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = " + INDKEY_ATTNUM + " "
                + "WHERE ix.indisprimary AND n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.=) ? "
                + keyOnly
                + "ORDER BY a.attname";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schema), table == null ? "" : table), rs -> new Object[] {
                    catalogName(),
                    rs.getString("schem"),
                    rs.getString("tbl"),
                    rs.getString("col"),
                    (short) rs.getInt("seq"),
                    rs.getString("pk")
                });
        return ResultSets.of(rows, "TABLE_CAT", "TABLE_SCHEM", "TABLE_NAME", "COLUMN_NAME", "KEY_SEQ", "PK_NAME");
    }

    @Override
    public ResultSet getImportedKeys(String catalog, String schema, String table) throws SQLException {
        return foreignKeys(
                "fc.relname OPERATOR(pg_catalog.=) ? AND fn.nspname OPERATOR(pg_catalog.~~) ?",
                List.of(nullToEmpty(table), pattern(schema)),
                // The constraint name before the ordinal keeps multiple foreign keys to the same
                // parent contiguous (KEY_SEQ restarts per FK_NAME), as pgjdbc orders them.
                "pn.nspname, pc.relname, con.conname, seq");
    }

    @Override
    public ResultSet getExportedKeys(String catalog, String schema, String table) throws SQLException {
        return foreignKeys(
                "pc.relname OPERATOR(pg_catalog.=) ? AND pn.nspname OPERATOR(pg_catalog.~~) ?",
                List.of(nullToEmpty(table), pattern(schema)),
                "fn.nspname, fc.relname, con.conname, seq");
    }

    @Override
    public ResultSet getCrossReference(
            String parentCatalog,
            String parentSchema,
            String parentTable,
            String foreignCatalog,
            String foreignSchema,
            String foreignTable)
            throws SQLException {
        return foreignKeys(
                "pc.relname OPERATOR(pg_catalog.=) ? AND pn.nspname OPERATOR(pg_catalog.~~) ? AND fc.relname OPERATOR(pg_catalog.=) ? AND fn.nspname OPERATOR(pg_catalog.~~) ?",
                List.of(
                        nullToEmpty(parentTable),
                        pattern(parentSchema),
                        nullToEmpty(foreignTable),
                        pattern(foreignSchema)),
                "fn.nspname, fc.relname, seq");
    }

    private ResultSet foreignKeys(String where, List<Object> params, String orderBy) throws SQLException {
        String sql = "SELECT pn.nspname AS pkschem, pc.relname AS pktbl, pa.attname AS pkcol, "
                + "fn.nspname AS fkschem, fc.relname AS fktbl, fa.attname AS fkcol, " + CONKEY_ORD + " AS seq, "
                + "con.confupdtype AS upd, con.confdeltype AS del, con.conname AS fkname, "
                // PK_NAME is the name of the unique index the foreign key references -- which may back a PRIMARY
                // KEY or a plain UNIQUE constraint. A foreign key has a normal ('n') pg_depend edge to that index,
                // so resolve it there rather than assuming the parent's primary key. A correlated scalar
                // subquery, not a LATERAL join, so this runs on pre-9.3 servers too.
                + "(SELECT ic.relname FROM pg_catalog.pg_depend dep "
                + "JOIN pg_catalog.pg_class ic ON ic.oid = dep.refobjid AND ic.relkind = 'i' "
                + "WHERE dep.classid OPERATOR(pg_catalog.=) 'pg_catalog.pg_constraint'::regclass AND dep.objid = con.oid "
                + "AND dep.refclassid OPERATOR(pg_catalog.=) 'pg_catalog.pg_class'::regclass AND dep.deptype = 'n' LIMIT 1) AS pkname, "
                + "con.condeferrable AS deferrable, con.condeferred AS deferred "
                // Columns listed explicitly rather than `c.*`: before PostgreSQL 12 `oid` was a hidden
                // system column that a wildcard does not expand to, and the PK_NAME subquery needs it.
                // Naming it alongside `c.*` is not an option either -- from 12 on the wildcard supplies
                // `oid` too, and the duplicate makes `con.oid` ambiguous.
                + "FROM (SELECT c.oid, c.conrelid, c.confrelid, c.confkey, c.conname, c.confupdtype, "
                + "c.confdeltype, c.condeferrable, c.condeferred, "
                + "information_schema._pg_expandarray(c.conkey) AS k "
                + "FROM pg_catalog.pg_constraint c WHERE c.contype = 'f') con "
                + "JOIN pg_catalog.pg_class fc ON fc.oid = con.conrelid "
                + "JOIN pg_catalog.pg_namespace fn ON fn.oid = fc.relnamespace "
                + "JOIN pg_catalog.pg_class pc ON pc.oid = con.confrelid "
                + "JOIN pg_catalog.pg_namespace pn ON pn.oid = pc.relnamespace "
                + "JOIN pg_catalog.pg_attribute fa ON fa.attrelid = fc.oid AND fa.attnum = " + CONKEY_ATTNUM + " "
                // confkey is parallel to conkey, so the matching parent column is at the same 1-based
                // ordinal -- a subscript, which avoids a second set-returning call in the same target list.
                + "JOIN pg_catalog.pg_attribute pa ON pa.attrelid = pc.oid "
                + "AND pa.attnum = con.confkey[" + CONKEY_ORD + "] "
                // contype is filtered in the subquery above, so it is not selected out here.
                + "WHERE " + where + " ORDER BY " + orderBy;
        List<Object[]> rows = query(sql, params, rs -> new Object[] {
            catalogName(),
            rs.getString("pkschem"),
            rs.getString("pktbl"),
            rs.getString("pkcol"),
            catalogName(),
            rs.getString("fkschem"),
            rs.getString("fktbl"),
            rs.getString("fkcol"),
            (short) rs.getInt("seq"),
            foreignKeyRule(rs.getString("upd")),
            foreignKeyRule(rs.getString("del")),
            rs.getString("fkname"),
            rs.getString("pkname"),
            deferrability(rs.getBoolean("deferrable"), rs.getBoolean("deferred"))
        });
        return ResultSets.of(
                rows,
                "PKTABLE_CAT",
                "PKTABLE_SCHEM",
                "PKTABLE_NAME",
                "PKCOLUMN_NAME",
                "FKTABLE_CAT",
                "FKTABLE_SCHEM",
                "FKTABLE_NAME",
                "FKCOLUMN_NAME",
                "KEY_SEQ",
                "UPDATE_RULE",
                "DELETE_RULE",
                "FK_NAME",
                "PK_NAME",
                "DEFERRABILITY");
    }

    static short foreignKeyRule(String pgType) {
        return (short)
                switch (pgType) {
                    case null -> importedKeyNoAction;
                    case "c" -> importedKeyCascade;
                    case "r" -> importedKeyRestrict;
                    case "n" -> importedKeySetNull;
                    case "d" -> importedKeySetDefault;
                    default -> importedKeyNoAction;
                };
    }

    private static short deferrability(boolean deferrable, boolean deferred) {
        if (deferred) {
            return importedKeyInitiallyDeferred;
        }
        return (short) (deferrable ? importedKeyInitiallyImmediate : importedKeyNotDeferrable);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    @Override
    public ResultSet getIndexInfo(String catalog, String schema, String table, boolean unique, boolean approximate)
            throws SQLException {
        // For an expression (functional) index column, indkey is 0 and no pg_attribute row exists; report the
        // expression text from pg_get_indexdef for that position, exactly as pgjdbc does, so COLUMN_NAME is never
        // null. Plain columns still report their attname.
        String sql = "SELECT n.nspname AS schem, ct.relname AS tbl, NOT ix.indisunique AS nonuniq, "
                + "ci.relname AS idx, " + INDKEY_ORD + " AS ord, "
                + "CASE WHEN " + INDKEY_ATTNUM + " = 0 "
                + "THEN pg_catalog.pg_get_indexdef(ci.oid, (" + INDKEY_ORD + ")::int, false) "
                + "ELSE a.attname END AS col, "
                + "CASE WHEN (ix.indoption[(" + INDKEY_ORD + " - 1)::int]::int & 1) = 1 THEN 'D' ELSE 'A' END AS dir, "
                + "pg_catalog.pg_get_expr(ix.indpred, ix.indrelid) AS filter, "
                + description("ci.oid", "pg_class", "0") + " AS remarks "
                + "FROM " + EXPANDED_INDKEY
                + "JOIN pg_catalog.pg_class ct ON ct.oid = ix.indrelid "
                + "JOIN pg_catalog.pg_class ci ON ci.oid = ix.indexrelid "
                + "JOIN pg_catalog.pg_namespace n ON n.oid = ct.relnamespace "
                + "LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid = ct.oid AND a.attnum = " + INDKEY_ATTNUM + " "
                + "WHERE n.nspname OPERATOR(pg_catalog.~~) ? AND ct.relname OPERATOR(pg_catalog.=) ? AND (NOT ? OR ix.indisunique) "
                + "ORDER BY nonuniq, ci.relname, " + INDKEY_ORD;
        List<Object[]> rows = query(sql, List.of(pattern(schema), nullToEmpty(table), unique), rs -> new Object[] {
            catalogName(),
            rs.getString("schem"),
            rs.getString("tbl"),
            rs.getBoolean("nonuniq"),
            null,
            rs.getString("idx"),
            tableIndexOther,
            (short) rs.getInt("ord"),
            rs.getString("col"),
            rs.getString("dir"),
            0L,
            0L,
            rs.getString("filter"),
            rs.getString("remarks")
        });
        // REMARKS (the index's comment) is pgjdbc's extra 14th column beyond the JDBC shape.
        return ResultSets.of(
                rows,
                "TABLE_CAT",
                "TABLE_SCHEM",
                "TABLE_NAME",
                "NON_UNIQUE",
                "INDEX_QUALIFIER",
                "INDEX_NAME",
                "TYPE",
                "ORDINAL_POSITION",
                "COLUMN_NAME",
                "ASC_OR_DESC",
                "CARDINALITY",
                "PAGES",
                "FILTER_CONDITION",
                "REMARKS");
    }

    @Override
    public ResultSet getTypeInfo() throws SQLException {
        // The full catalog of base and enum types, as pgjdbc reports (its suite checks for the
        // presence of dozens of built-ins -- tsvector, pg_lsn, the geometric types, ...). Types the
        // static tables know keep their JDBC type code; the rest report OTHER.
        String sql = "SELECT t.typname AS name, t.oid AS oid FROM pg_catalog.pg_type t "
                + "JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace "
                + "WHERE t.typtype IN ('b','e') AND n.nspname OPERATOR(pg_catalog.!~~) 'pg\\_toast%' "
                + "AND t.typinput OPERATOR(pg_catalog.<>) 'pg_catalog.array_in'::regproc "
                + "ORDER BY t.typname";
        List<Object[]> rows = query(sql, List.of(), rs -> {
            int oid = rs.getInt("oid");
            int sqlType = JdbcTypes.sqlType(oid);
            boolean text = sqlType == java.sql.Types.VARCHAR || sqlType == java.sql.Types.CHAR;
            return new Object[] {
                rs.getString("name"),
                sqlType,
                JdbcTypes.precision(oid, -1),
                text ? "'" : null,
                text ? "'" : null,
                null,
                (short) typeNullable,
                text,
                (short) typeSearchable,
                !JdbcTypes.isSigned(oid),
                false,
                false,
                null,
                (short) 0,
                (short) 0,
                0,
                0,
                10
            };
        });
        // The JDBC contract orders getTypeInfo by DATA_TYPE (then by closeness of the mapping);
        // the sort is stable, so declaration order breaks ties within one DATA_TYPE.
        rows.sort(java.util.Comparator.comparingInt(row -> (Integer) row[1]));
        return ResultSets.of(
                rows,
                "TYPE_NAME",
                "DATA_TYPE",
                "PRECISION",
                "LITERAL_PREFIX",
                "LITERAL_SUFFIX",
                "CREATE_PARAMS",
                "NULLABLE",
                "CASE_SENSITIVE",
                "SEARCHABLE",
                "UNSIGNED_ATTRIBUTE",
                "FIXED_PREC_SCALE",
                "AUTO_INCREMENT",
                "LOCAL_TYPE_NAME",
                "MINIMUM_SCALE",
                "MAXIMUM_SCALE",
                "SQL_DATA_TYPE",
                "SQL_DATETIME_SUB",
                "NUM_PREC_RADIX");
    }

    @Override
    public ResultSet getProcedures(String catalog, String schemaPattern, String procedureNamePattern)
            throws SQLException {
        // pg_proc.prokind is PG 11+, as are procedures: before it there is nothing to list.
        String isProcedure = getDatabaseMajorVersion() >= 11 ? "p.prokind = 'p'" : "false";
        String sql = "SELECT n.nspname AS schem, p.proname AS name, p.oid AS oid, "
                + description("p.oid", "pg_proc", "0") + " AS remarks "
                + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
                + "WHERE " + isProcedure
                + " AND n.nspname OPERATOR(pg_catalog.~~) ? AND p.proname OPERATOR(pg_catalog.~~) ? "
                // SPECIFIC_NAME is proname_oid; JDBC orders by it as text, so sort the same way.
                + "ORDER BY n.nspname, p.proname, p.proname OPERATOR(pg_catalog.||) '_' OPERATOR(pg_catalog.||) p.oid";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schemaPattern), pattern(procedureNamePattern)), rs -> new Object[] {
                    catalogName(),
                    rs.getString("schem"),
                    rs.getString("name"),
                    null,
                    null,
                    null,
                    rs.getString("remarks"),
                    (short) procedureResultUnknown,
                    rs.getString("name") + "_" + rs.getString("oid")
                });
        return ResultSets.of(
                rows,
                "PROCEDURE_CAT",
                "PROCEDURE_SCHEM",
                "PROCEDURE_NAME",
                "RESERVED1",
                "RESERVED2",
                "RESERVED3",
                "REMARKS",
                "PROCEDURE_TYPE",
                "SPECIFIC_NAME");
    }

    @Override
    public ResultSet getProcedureColumns(
            String catalog, String schemaPattern, String procedureNamePattern, String columnNamePattern)
            throws SQLException {
        // Introspect each function's signature: a return-value column for a scalar/base return, one column
        // per argument (name from proargnames or $n, mode from proargmodes), and -- for a composite return
        // -- one procedureColumnResult column per attribute of the return type. Array-valued catalog columns
        // are cast to text and parsed here rather than decoded through the array codecs.
        String sql = "SELECT n.nspname AS schem, p.proname AS name, p.oid AS oid, p.prorettype AS rettype, "
                + "t.typtype AS rettyptype, t.typrelid AS rettyprelid, p.proargtypes::text AS argtypes, "
                + "p.proallargtypes::text AS allargtypes, p.proargmodes::text AS argmodes, "
                + "p.proargnames::text AS argnames "
                + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
                + "JOIN pg_catalog.pg_type t ON t.oid = p.prorettype "
                + "WHERE n.nspname OPERATOR(pg_catalog.~~) ? AND p.proname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY n.nspname, p.proname, p.oid";
        List<Object[]> rows = new ArrayList<>();
        if (!catalogSelects(catalog)) {
            return procedureColumnsResult(rows);
        }
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setObject(1, pattern(schemaPattern));
            ps.setObject(2, pattern(procedureNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String schem = rs.getString("schem");
                    String name = rs.getString("name");
                    String specific = name + "_" + rs.getInt("oid");
                    int retType = rs.getInt("rettype");
                    String retKind = rs.getString("rettyptype");
                    int retRelid = rs.getInt("rettyprelid");
                    int[] inArgs = parseOidVector(rs.getString("argtypes"));
                    int[] allArgs = parseIntArrayLiteral(rs.getString("allargtypes"));
                    String[] modes = parseTextArrayLiteral(rs.getString("argmodes"));
                    String[] names = parseTextArrayLiteral(rs.getString("argnames"));
                    int[] argOids = allArgs != null ? allArgs : inArgs;

                    // A scalar/base/domain/enum return (or a pseudo return with no OUT params) is one
                    // returnValue column; a composite return is expanded into result columns below.
                    boolean singleColumnReturn = "b".equals(retKind)
                            || "d".equals(retKind)
                            || "e".equals(retKind)
                            || ("p".equals(retKind) && modes == null);
                    if (singleColumnReturn) {
                        rows.add(procedureColumnRow(
                                schem,
                                name,
                                "returnValue",
                                DatabaseMetaData.procedureColumnReturn,
                                retType,
                                0,
                                specific));
                    }
                    for (int i = 0; i < argOids.length; i++) {
                        String colName = names != null && i < names.length ? names[i] : "$" + (i + 1);
                        int mode = DatabaseMetaData.procedureColumnIn;
                        if (modes != null && i < modes.length) {
                            mode = switch (modes[i]) {
                                case "o" -> DatabaseMetaData.procedureColumnOut;
                                case "b" -> DatabaseMetaData.procedureColumnInOut;
                                case "t" -> DatabaseMetaData.procedureColumnReturn;
                                default -> DatabaseMetaData.procedureColumnIn; // i (in), v (variadic)
                            };
                        }
                        rows.add(procedureColumnRow(schem, name, colName, mode, argOids[i], i + 1, specific));
                    }
                    boolean compositeReturn = "c".equals(retKind) || ("p".equals(retKind) && modes != null);
                    if (compositeReturn && retRelid != 0) {
                        for (Object[] attr : compositeAttributes(retRelid)) {
                            rows.add(procedureColumnRow(
                                    schem,
                                    name,
                                    (String) attr[0],
                                    DatabaseMetaData.procedureColumnResult,
                                    (int) attr[1],
                                    0,
                                    specific));
                        }
                    }
                }
            }
        }
        return procedureColumnsResult(rows);
    }

    /** The getProcedureColumns result-set shape over {@code rows}. */
    private static ResultSet procedureColumnsResult(List<Object[]> rows) {
        return ResultSets.of(
                rows,
                "PROCEDURE_CAT",
                "PROCEDURE_SCHEM",
                "PROCEDURE_NAME",
                "COLUMN_NAME",
                "COLUMN_TYPE",
                "DATA_TYPE",
                "TYPE_NAME",
                "PRECISION",
                "LENGTH",
                "SCALE",
                "RADIX",
                "NULLABLE",
                "REMARKS",
                "COLUMN_DEF",
                "SQL_DATA_TYPE",
                "SQL_DATETIME_SUB",
                "CHAR_OCTET_LENGTH",
                "ORDINAL_POSITION",
                "IS_NULLABLE",
                "SPECIFIC_NAME");
    }

    /** One getProcedureColumns row for a column of type {@code typeOid}. */
    private Object[] procedureColumnRow(
            String schem, String procName, String colName, int columnType, int typeOid, int ordinal, String specific) {
        return new Object[] {
            catalogName(),
            schem,
            procName,
            colName,
            (short) columnType,
            JdbcTypes.sqlType(typeOid),
            JdbcTypes.typeName(typeOid),
            null,
            null,
            null,
            null,
            (short) DatabaseMetaData.procedureNullableUnknown,
            null,
            null,
            null,
            null,
            null,
            ordinal,
            "",
            specific
        };
    }

    /** The (attname, atttypid) attributes of a composite type's relation, in column order. */
    private List<Object[]> compositeAttributes(int relid) throws SQLException {
        return query(
                "SELECT a.attname AS nm, a.atttypid AS tid FROM pg_catalog.pg_attribute a "
                        + "WHERE a.attrelid OPERATOR(pg_catalog.=) ? AND a.attnum > 0 AND NOT a.attisdropped ORDER BY a.attnum",
                List.of(relid),
                rs -> new Object[] {rs.getString("nm"), rs.getInt("tid")});
    }

    /** Parses an {@code oidvector} rendered as text ({@code "23 1043"}) into its OIDs. */
    static int[] parseOidVector(String text) throws SQLException {
        if (text == null || text.isBlank()) {
            return new int[0];
        }
        String[] parts = text.trim().split("\\s+");
        int[] oids = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            oids[i] = parseCatalogOid(parts[i]);
        }
        return oids;
    }

    /** Parses an {@code oid[]} array literal ({@code "{23,1043}"}), or null when the source was null/empty. */
    static int[] parseIntArrayLiteral(String text) throws SQLException {
        String[] parts = parseTextArrayLiteral(text);
        if (parts == null) {
            return null;
        }
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = parseCatalogOid(parts[i]);
        }
        return out;
    }

    /**
     * An OID from catalog text. OIDs are unsigned, so one above 2^31 - 1 is legitimate and wraps to a
     * negative int as the driver stores OIDs everywhere; anything not a number is a server answering
     * something impossible, reported as an SQLException rather than a NumberFormatException.
     */
    private static int parseCatalogOid(String text) throws SQLException {
        try {
            return (int) Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            throw new SQLException("malformed OID in the catalog: " + text, e);
        }
    }

    /**
     * Parses a one-dimensional array literal ({@code "{a,b}"}) into its unquoted elements, or null when the
     * source was null. Sufficient for the identifier/mode/OID arrays here, which never contain commas.
     */
    private static String[] parseTextArrayLiteral(String text) {
        if (text == null) {
            return null;
        }
        String body = text.trim();
        if (body.startsWith("{") && body.endsWith("}")) {
            body = body.substring(1, body.length() - 1);
        }
        if (body.isEmpty()) {
            return new String[0];
        }
        String[] parts = body.split(",");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.length() >= 2 && p.startsWith("\"") && p.endsWith("\"")) {
                p = p.substring(1, p.length() - 1);
            }
            parts[i] = p;
        }
        return parts;
    }

    @Override
    public ResultSet getFunctions(String catalog, String schemaPattern, String functionNamePattern)
            throws SQLException {
        // Before PG 11 (no prokind) every pg_proc row is a function, aggregate or window function.
        String isFunction = getDatabaseMajorVersion() >= 11 ? "p.prokind IN ('f','a','w')" : "true";
        String sql = "SELECT n.nspname AS schem, p.proname AS name, p.oid AS oid, p.proretset AS retset, "
                + description("p.oid", "pg_proc", "0") + " AS remarks "
                + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
                + "WHERE " + isFunction
                + " AND n.nspname OPERATOR(pg_catalog.~~) ? AND p.proname OPERATOR(pg_catalog.~~) ? "
                // SPECIFIC_NAME is proname_oid; JDBC orders by it as text, so sort the same way.
                + "ORDER BY n.nspname, p.proname, p.proname OPERATOR(pg_catalog.||) '_' OPERATOR(pg_catalog.||) p.oid";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schemaPattern), pattern(functionNamePattern)), rs -> new Object[] {
                    catalogName(),
                    rs.getString("schem"),
                    rs.getString("name"),
                    rs.getString("remarks"),
                    (short) (rs.getBoolean("retset") ? functionReturnsTable : functionNoTable),
                    rs.getString("name") + "_" + rs.getString("oid")
                });
        return ResultSets.of(
                rows, "FUNCTION_CAT", "FUNCTION_SCHEM", "FUNCTION_NAME", "REMARKS", "FUNCTION_TYPE", "SPECIFIC_NAME");
    }

    @Override
    public ResultSet getFunctionColumns(
            String catalog, String schemaPattern, String functionNamePattern, String columnNamePattern)
            throws SQLException {
        // Same signature introspection as getProcedureColumns, in the JDBC 4.0 function shape (17 columns,
        // functionColumn* constants): a functionReturn column for a scalar return, one column per argument,
        // and functionColumnResult columns for a composite return type's attributes.
        String sql = "SELECT n.nspname AS schem, p.proname AS name, p.oid AS oid, p.prorettype AS rettype, "
                + "t.typtype AS rettyptype, t.typrelid AS rettyprelid, p.proargtypes::text AS argtypes, "
                + "p.proallargtypes::text AS allargtypes, p.proargmodes::text AS argmodes, "
                + "p.proargnames::text AS argnames "
                + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
                + "JOIN pg_catalog.pg_type t ON t.oid = p.prorettype "
                + "WHERE n.nspname OPERATOR(pg_catalog.~~) ? AND p.proname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY n.nspname, p.proname, p.oid";
        List<Object[]> rows = new ArrayList<>();
        if (!catalogSelects(catalog)) {
            return functionColumnsResult(rows);
        }
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setObject(1, pattern(schemaPattern));
            ps.setObject(2, pattern(functionNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String schem = rs.getString("schem");
                    String name = rs.getString("name");
                    String specific = name + "_" + rs.getInt("oid");
                    int retType = rs.getInt("rettype");
                    String retKind = rs.getString("rettyptype");
                    int retRelid = rs.getInt("rettyprelid");
                    int[] inArgs = parseOidVector(rs.getString("argtypes"));
                    int[] allArgs = parseIntArrayLiteral(rs.getString("allargtypes"));
                    String[] modes = parseTextArrayLiteral(rs.getString("argmodes"));
                    String[] names = parseTextArrayLiteral(rs.getString("argnames"));
                    int[] argOids = allArgs != null ? allArgs : inArgs;

                    boolean singleColumnReturn = "b".equals(retKind)
                            || "d".equals(retKind)
                            || "e".equals(retKind)
                            || ("p".equals(retKind) && modes == null);
                    if (singleColumnReturn) {
                        rows.add(functionColumnRow(
                                schem, name, "returnValue", DatabaseMetaData.functionReturn, retType, 0, specific));
                    }
                    for (int i = 0; i < argOids.length; i++) {
                        String colName = names != null && i < names.length ? names[i] : "$" + (i + 1);
                        int mode = DatabaseMetaData.functionColumnIn;
                        if (modes != null && i < modes.length) {
                            mode = switch (modes[i]) {
                                case "o" -> DatabaseMetaData.functionColumnOut;
                                case "b" -> DatabaseMetaData.functionColumnInOut;
                                case "t" -> DatabaseMetaData.functionColumnResult;
                                default -> DatabaseMetaData.functionColumnIn; // i (in), v (variadic)
                            };
                        }
                        rows.add(functionColumnRow(schem, name, colName, mode, argOids[i], i + 1, specific));
                    }
                    boolean compositeReturn = "c".equals(retKind) || ("p".equals(retKind) && modes != null);
                    if (compositeReturn && retRelid != 0) {
                        for (Object[] attr : compositeAttributes(retRelid)) {
                            rows.add(functionColumnRow(
                                    schem,
                                    name,
                                    (String) attr[0],
                                    DatabaseMetaData.functionColumnResult,
                                    (int) attr[1],
                                    0,
                                    specific));
                        }
                    }
                }
            }
        }
        return functionColumnsResult(rows);
    }

    /** The getFunctionColumns result-set shape over {@code rows}. */
    private static ResultSet functionColumnsResult(List<Object[]> rows) {
        return ResultSets.of(
                rows,
                "FUNCTION_CAT",
                "FUNCTION_SCHEM",
                "FUNCTION_NAME",
                "COLUMN_NAME",
                "COLUMN_TYPE",
                "DATA_TYPE",
                "TYPE_NAME",
                "PRECISION",
                "LENGTH",
                "SCALE",
                "RADIX",
                "NULLABLE",
                "REMARKS",
                "CHAR_OCTET_LENGTH",
                "ORDINAL_POSITION",
                "IS_NULLABLE",
                "SPECIFIC_NAME");
    }

    /** One getFunctionColumns row (17-column JDBC 4.0 shape) for a column of type {@code typeOid}. */
    private Object[] functionColumnRow(
            String schem, String funcName, String colName, int columnType, int typeOid, int ordinal, String specific) {
        return new Object[] {
            catalogName(),
            schem,
            funcName,
            colName,
            (short) columnType,
            JdbcTypes.sqlType(typeOid),
            JdbcTypes.typeName(typeOid),
            null,
            null,
            null,
            null,
            (short) DatabaseMetaData.functionNullableUnknown,
            null,
            null,
            ordinal,
            "",
            specific
        };
    }

    /**
     * The JDBC privilege columns of the {@code aclexplode} row {@code x.g}. The privilege queries call
     * aclexplode in a subquery's select list rather than through CROSS JOIN LATERAL, which PostgreSQL
     * 9.1 and 9.2 lack.
     */
    private static final String EXPLODED_ACL_COLUMNS = "pg_catalog.pg_get_userbyid((x.g).grantor) AS grantor, "
            + "CASE WHEN (x.g).grantee OPERATOR(pg_catalog.=) 0 THEN 'PUBLIC' "
            + "ELSE pg_catalog.pg_get_userbyid((x.g).grantee) END AS grantee, "
            + "(x.g).privilege_type AS priv, "
            + "CASE WHEN (x.g).is_grantable THEN 'YES' ELSE 'NO' END AS grantable ";

    /**
     * The ACL a relation with no relacl has: every table privilege for its owner. acldefault is 9.2+;
     * on 9.1 the same owner entry is built as text.
     */
    private String ownerDefaultAcl() throws SQLException {
        int major = getDatabaseMajorVersion();
        if (major > 9 || (major == 9 && getDatabaseMinorVersion() >= 2)) {
            return "pg_catalog.acldefault('r'::\"char\", c.relowner)";
        }
        String owner = "pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(c.relowner))";
        return "ARRAY[(" + owner + " OPERATOR(pg_catalog.||) '=arwdDxt/' OPERATOR(pg_catalog.||) " + owner
                + ")::pg_catalog.aclitem]";
    }

    @Override
    public ResultSet getColumnPrivileges(String catalog, String schema, String table, String columnNamePattern)
            throws SQLException {
        // A column's privileges are the column-grantable subset (SELECT/INSERT/UPDATE/REFERENCES) of its
        // effective ACL: the column's own attacl when set, else the table's relacl, else the owner's default
        // grants (acldefault). One row per (column, grantee, privilege); grantee 0 is PUBLIC.
        String sql = "SELECT x.schem, x.tbl, x.col, " + EXPLODED_ACL_COLUMNS
                + "FROM (SELECT n.nspname AS schem, c.relname AS tbl, a.attname AS col, "
                + "pg_catalog.aclexplode(COALESCE(a.attacl, c.relacl, " + ownerDefaultAcl() + ")) AS g "
                + "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped "
                + "WHERE n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.=) ? AND a.attname OPERATOR(pg_catalog.~~) ?) x "
                + "WHERE (x.g).privilege_type IN ('SELECT','INSERT','UPDATE','REFERENCES') "
                + "ORDER BY x.col, (x.g).privilege_type";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(
                        sql,
                        List.of(pattern(schema), nullToEmpty(table), pattern(columnNamePattern)),
                        rs -> new Object[] {
                            catalogName(),
                            rs.getString("schem"),
                            rs.getString("tbl"),
                            rs.getString("col"),
                            rs.getString("grantor"),
                            rs.getString("grantee"),
                            rs.getString("priv"),
                            rs.getString("grantable")
                        });
        return ResultSets.of(
                rows,
                "TABLE_CAT",
                "TABLE_SCHEM",
                "TABLE_NAME",
                "COLUMN_NAME",
                "GRANTOR",
                "GRANTEE",
                "PRIVILEGE",
                "IS_GRANTABLE");
    }

    @Override
    public ResultSet getTablePrivileges(String catalog, String schemaPattern, String tableNamePattern)
            throws SQLException {
        // Expand each relation's ACL into one JDBC row per (grantee, privilege). A relation with no explicit
        // relacl still grants the owner every privilege: acldefault(...) synthesizes that default ACL, so
        // the owner's grants are reported (matching pgjdbc). aclexplode's privilege_type is already the JDBC
        // privilege name; grantee 0 is PUBLIC.
        String sql = "SELECT x.schem, x.tbl, " + EXPLODED_ACL_COLUMNS
                + "FROM (SELECT n.nspname AS schem, c.relname AS tbl, "
                + "pg_catalog.aclexplode(COALESCE(c.relacl, " + ownerDefaultAcl() + ")) AS g "
                + "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                + "WHERE c.relkind IN ('r','p','v','m','f') AND n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.~~) ?) x "
                + "ORDER BY x.schem, x.tbl, (x.g).privilege_type";
        List<Object[]> rows =
                query(sql, List.of(pattern(schemaPattern), pattern(tableNamePattern)), rs -> new Object[] {
                    catalogName(),
                    rs.getString("schem"),
                    rs.getString("tbl"),
                    rs.getString("grantor"),
                    rs.getString("grantee"),
                    rs.getString("priv"),
                    rs.getString("grantable")
                });
        return ResultSets.of(
                rows, "TABLE_CAT", "TABLE_SCHEM", "TABLE_NAME", "GRANTOR", "GRANTEE", "PRIVILEGE", "IS_GRANTABLE");
    }

    @Override
    public ResultSet getBestRowIdentifier(String catalog, String schema, String table, int scope, boolean nullable)
            throws SQLException {
        // The best row identifier is the primary key: its columns are inherently NOT NULL and stable, so the
        // requested scope and nullable arguments do not narrow the result. A catalog naming a different database
        // yields nothing (we only see the connected one).
        List<Object[]> rows;
        if (catalog != null && !catalog.equals(catalogName())) {
            rows = new ArrayList<>();
        } else {
            String sql = "SELECT a.attname AS col, a.atttypid AS tid, a.atttypmod AS tmod "
                    + "FROM " + EXPANDED_INDKEY
                    + "JOIN pg_catalog.pg_class c ON c.oid = ix.indrelid "
                    + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
                    + "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = " + INDKEY_ATTNUM + " "
                    + "WHERE ix.indisprimary AND n.nspname OPERATOR(pg_catalog.~~) ? AND c.relname OPERATOR(pg_catalog.=) ? "
                    + "ORDER BY " + INDKEY_ORD;
            rows = query(sql, List.of(pattern(schema), table == null ? "" : table), rs -> {
                int oid = rs.getInt("tid");
                int typmod = rs.getInt("tmod");
                return new Object[] {
                    (short) scope,
                    rs.getString("col"),
                    JdbcTypes.sqlType(oid),
                    JdbcTypes.typeName(oid),
                    JdbcTypes.precision(oid, typmod),
                    null,
                    null,
                    (short) bestRowNotPseudo
                };
            });
        }
        return ResultSets.of(
                rows,
                "SCOPE",
                "COLUMN_NAME",
                "DATA_TYPE",
                "TYPE_NAME",
                "COLUMN_SIZE",
                "BUFFER_LENGTH",
                "DECIMAL_DIGITS",
                "PSEUDO_COLUMN");
    }

    @Override
    public ResultSet getVersionColumns(String catalog, String schema, String table) {
        // PostgreSQL has no column type that updates itself, and what a trigger or rule might touch is
        // not knowable from the catalog. What is knowable is the system columns an UPDATE moves, and of
        // those only ctid is guaranteed to change regardless of transaction outcome -- so ctid is the
        // answer, as it is in pgjdbc. It is a pseudo column: it identifies the row version, and is not
        // one of the table's own columns. The row does not depend on the table existing, and pgjdbc
        // does not check either; a catalog naming another database yields nothing.
        List<Object[]> rows = catalogSelects(catalog)
                ? List.<Object[]>of(new Object[] {
                    null,
                    "ctid",
                    // tid has no JDBC type of its own, so OTHER, which is what pgjdbc reports too.
                    java.sql.Types.OTHER,
                    "tid",
                    null,
                    null,
                    null,
                    (short) versionColumnPseudo
                })
                : List.<Object[]>of();
        return ResultSets.of(
                rows,
                "SCOPE",
                "COLUMN_NAME",
                "DATA_TYPE",
                "TYPE_NAME",
                "COLUMN_SIZE",
                "BUFFER_LENGTH",
                "DECIMAL_DIGITS",
                "PSEUDO_COLUMN");
    }

    @Override
    public ResultSet getUDTs(String catalog, String schemaPattern, String typeNamePattern, int[] types)
            throws SQLException {
        // A qualified type-name pattern carries its own schema (and optionally a catalog part,
        // which is ignored): "jdbc.testint8" and "cat.jdbc.testint8" both select schema jdbc,
        // name testint8, as pgjdbc parses them.
        if (typeNamePattern != null && typeNamePattern.contains(".")) {
            String[] parts = typeNamePattern.split("\\.");
            if (parts.length >= 2) {
                schemaPattern = parts[parts.length - 2];
                typeNamePattern = parts[parts.length - 1];
            }
        }
        String sql = "SELECT n.nspname AS schem, t.typname AS name, t.typtype AS kind, t.typbasetype AS basetype, "
                + description("t.oid", "pg_type", "0") + " AS remarks "
                + "FROM pg_catalog.pg_type t JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace "
                + "WHERE t.typtype IN ('c','d','e') AND n.nspname OPERATOR(pg_catalog.~~) ? AND t.typname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY n.nspname, t.typname";
        List<Object[]> rows = new ArrayList<>();
        List<Object[]> found = !catalogSelects(catalog)
                ? List.of()
                : query(sql, List.of(pattern(schemaPattern), pattern(typeNamePattern)), rs -> {
                    String kind = rs.getString("kind");
                    int dataType =
                            switch (kind) {
                                case "c" -> java.sql.Types.STRUCT;
                                case "d" -> java.sql.Types.DISTINCT;
                                default -> java.sql.Types.VARCHAR;
                            };
                    String className = "c".equals(kind) ? java.sql.Struct.class.getName() : String.class.getName();
                    // BASE_TYPE (JDBC SMALLINT): for a DISTINCT type (a DOMAIN) it is the JDBC type of the domain's
                    // underlying base type; null for composites and enums (matching pgjdbc).
                    int baseTypeOid = rs.getInt("basetype");
                    Short baseType =
                            "d".equals(kind) && baseTypeOid != 0 ? (short) JdbcTypes.sqlType(baseTypeOid) : null;
                    return new Object[] {
                        catalogName(),
                        rs.getString("schem"),
                        rs.getString("name"),
                        className,
                        dataType,
                        rs.getString("remarks"),
                        baseType
                    };
                });
        for (Object[] row : found) {
            if (types == null || containsInt(types, (Integer) row[4])) {
                rows.add(row);
            }
        }
        return ResultSets.of(
                rows, "TYPE_CAT", "TYPE_SCHEM", "TYPE_NAME", "CLASS_NAME", "DATA_TYPE", "REMARKS", "BASE_TYPE");
    }

    private static boolean containsInt(int[] values, int target) {
        for (int value : values) {
            if (value == target) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ResultSet getSuperTypes(String catalog, String schemaPattern, String typeNamePattern) {
        return ResultSets.empty(
                "TYPE_CAT", "TYPE_SCHEM", "TYPE_NAME", "SUPERTYPE_CAT", "SUPERTYPE_SCHEM", "SUPERTYPE_NAME");
    }

    @Override
    public ResultSet getSuperTables(String catalog, String schemaPattern, String tableNamePattern) {
        return ResultSets.empty("TABLE_CAT", "TABLE_SCHEM", "TABLE_NAME", "SUPERTABLE_NAME");
    }

    @Override
    public ResultSet getAttributes(
            String catalog, String schemaPattern, String typeNamePattern, String attributeNamePattern)
            throws SQLException {
        // The attributes of a standalone composite type, which is what getUDTs reports as a STRUCT.
        // relkind 'c' excludes the rowtype every table has, so a table does not turn up here as a type.
        // pgjdbc throws SQLFeatureNotSupported for this method; the query is a plain pg_attribute read
        // and the shape is the one getColumns already builds, so answering costs little and beats both
        // throwing and an empty result.
        String sql = "SELECT n.nspname AS schem, t.typname AS tname, a.attname AS aname, "
                + "a.atttypid AS typid, a.atttypmod AS typmod, a.attnotnull AS notnull, "
                + "pg_catalog.row_number() OVER (PARTITION BY c.oid ORDER BY a.attnum) AS ord, "
                + "pg_catalog.pg_get_expr(ad.adbin, ad.adrelid) AS def, "
                + description("c.oid", "pg_class", "a.attnum") + " AS remarks "
                + "FROM pg_catalog.pg_type t "
                + "JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace "
                + "JOIN pg_catalog.pg_class c ON c.oid = t.typrelid "
                + "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 "
                + "AND NOT a.attisdropped "
                + "LEFT JOIN pg_catalog.pg_attrdef ad ON ad.adrelid = c.oid AND ad.adnum = a.attnum "
                + "WHERE t.typtype = 'c' AND c.relkind = 'c' "
                + "AND n.nspname OPERATOR(pg_catalog.~~) ? AND t.typname OPERATOR(pg_catalog.~~) ?";
        // The attribute-name filter applies outside the window so it cannot renumber
        // ORDINAL_POSITION, the same way getColumns keeps a column's real ordinal.
        sql = "SELECT * FROM (" + sql + ") attrs WHERE attrs.aname OPERATOR(pg_catalog.~~) ? "
                + "ORDER BY attrs.schem, attrs.tname, attrs.ord";
        List<Object[]> rows = !catalogSelects(catalog)
                ? List.of()
                : query(
                        sql,
                        List.of(pattern(schemaPattern), pattern(typeNamePattern), pattern(attributeNamePattern)),
                        rs -> {
                            int oid = rs.getInt("typid");
                            int typmod = rs.getInt("typmod");
                            int elementOid = JdbcTypes.arrayElementOid(oid);
                            int sizeOid = elementOid != Oids.UNSPECIFIED ? elementOid : oid;
                            Integer attrSize = JdbcTypes.precision(sizeOid, typmod);
                            boolean notNull = rs.getBoolean("notnull");
                            int sqlType = JdbcTypes.sqlType(oid);
                            Integer charOctetLength =
                                    switch (sqlType) {
                                        case java.sql.Types.CHAR,
                                                java.sql.Types.VARCHAR,
                                                java.sql.Types.LONGVARCHAR,
                                                java.sql.Types.BINARY,
                                                java.sql.Types.VARBINARY,
                                                java.sql.Types.LONGVARBINARY -> attrSize;
                                        default -> null;
                                    };
                            return new Object[] {
                                catalogName(),
                                rs.getString("schem"),
                                rs.getString("tname"),
                                rs.getString("aname"),
                                sqlType,
                                JdbcTypes.typeName(oid),
                                attrSize,
                                JdbcTypes.scale(sizeOid, typmod),
                                10,
                                notNull ? columnNoNulls : columnNullable,
                                rs.getString("remarks"),
                                rs.getString("def"),
                                0,
                                0,
                                charOctetLength,
                                rs.getInt("ord"),
                                notNull ? "NO" : "YES",
                                null,
                                null,
                                null,
                                null
                            };
                        });
        return ResultSets.of(
                rows,
                "TYPE_CAT",
                "TYPE_SCHEM",
                "TYPE_NAME",
                "ATTR_NAME",
                "DATA_TYPE",
                "ATTR_TYPE_NAME",
                "ATTR_SIZE",
                "DECIMAL_DIGITS",
                "NUM_PREC_RADIX",
                "NULLABLE",
                "REMARKS",
                "ATTR_DEF",
                "SQL_DATA_TYPE",
                "SQL_DATETIME_SUB",
                "CHAR_OCTET_LENGTH",
                "ORDINAL_POSITION",
                "IS_NULLABLE",
                "SCOPE_CATALOG",
                "SCOPE_SCHEMA",
                "SCOPE_TABLE",
                "SOURCE_DATA_TYPE");
    }

    @Override
    public ResultSet getClientInfoProperties() {
        // ApplicationName is the one client-info property the driver supports (pgjdbc parity).
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {
            "ApplicationName", 63, "", "The name of the application currently utilizing the connection."
        });
        return ResultSets.of(rows, "NAME", "MAX_LEN", "DEFAULT_VALUE", "DESCRIPTION");
    }

    @Override
    public ResultSet getPseudoColumns(
            String catalog, String schemaPattern, String tableNamePattern, String columnNamePattern) {
        return ResultSets.empty(
                "TABLE_CAT",
                "TABLE_SCHEM",
                "TABLE_NAME",
                "COLUMN_NAME",
                "DATA_TYPE",
                "COLUMN_SIZE",
                "DECIMAL_DIGITS",
                "NUM_PREC_RADIX",
                "COLUMN_USAGE",
                "REMARKS",
                "CHAR_OCTET_LENGTH",
                "IS_NULLABLE");
    }

    // -- Wrapping. --

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
