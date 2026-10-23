package org.postgresql;

import java.lang.reflect.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.postgresql.client.compat.internal.PSQLExceptions;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgNotification;
import org.postgresql.copy.CopyManager;
import org.postgresql.largeobject.LargeObjectManager;
import org.postgresql.util.PGobject;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * The concrete {@link PGConnection} vendor view over a pg-java connection (N4.3). Installed by the
 * compat {@link Driver} behind the connection proxy ({@link CompatConnections}); reachable through
 * {@code connection.unwrap(PGConnection.class)}.
 *
 * <p>The core-backed accessors ({@link #getBackendPID()}, {@link #getCopyAPI()},
 * {@link #getLargeObjectAPI()}, {@link #getNotifications()}, {@link #createArrayOf(String, Object)},
 * {@link #getParameterStatuses()}, {@link #getParameterStatus(String)}) delegate to the underlying
 * {@link PgConnection}. The remaining pgjdbc methods are stubbed and throw until the corresponding
 * core knob is wired.
 */
final class CompatConnectionView implements PGConnection {

    private final Connection delegate;
    private final VendorSettings settings;

    /** The unwrapped core connection, resolved lazily on first core-backed call. */
    private PgConnection core;

    CompatConnectionView(Connection delegate, VendorSettings settings) {
        this.delegate = delegate;
        this.settings = settings;
    }

    /** The underlying core connection, unwrapped and cached on first use. */
    private PgConnection core() throws SQLException {
        PgConnection resolved = core;
        if (resolved == null) {
            resolved = delegate.unwrap(PgConnection.class);
            core = resolved;
        }
        return resolved;
    }

    // -- Supported vendor surface. -------------------------------------------------------------

    /**
     * Whether the server is at least {@code version}, compared on the numeric XXYYZZ form so the
     * pre-10 two-part scheme and the modern one-part scheme order correctly against each other.
     */
    boolean haveMinimumServerVersion(int version) throws SQLException {
        org.postgresql.client.core.ServerVersion server = core().capabilities().serverVersion();
        int serverNum = server.major() >= 10
                ? server.major() * 10000 + server.minor()
                : server.major() * 10000 + server.minor() * 100;
        return serverNum >= version;
    }

    boolean haveMinimumServerVersion(org.postgresql.core.Version version) throws SQLException {
        return haveMinimumServerVersion(version.getVersionNum());
    }

    /** The server's version in the numeric XXYYZZ form pgjdbc's internals report. */
    int serverVersionNum() throws SQLException {
        org.postgresql.client.core.ServerVersion server = core().capabilities().serverVersion();
        return server.major() >= 10
                ? server.major() * 10000 + server.minor()
                : server.major() * 10000 + server.minor() * 100;
    }

    /** The negotiated protocol version's minor number: 0 for 3.0, 2 for 3.2. */
    int negotiatedProtocolMinorVersion() throws SQLException {
        return core().negotiatedProtocolVersion() & 0xFFFF;
    }

    @Override
    public org.postgresql.jdbc.AutoSave getAutosave() {
        try {
            return switch (core().autosave()) {
                case ALWAYS -> org.postgresql.jdbc.AutoSave.ALWAYS;
                case NEVER -> org.postgresql.jdbc.AutoSave.NEVER;
            };
        } catch (SQLException e) {
            // No core connection to ask (a wrapper over something else): report the default rather
            // than failing a getter whose pgjdbc signature declares no checked exception.
            return org.postgresql.jdbc.AutoSave.NEVER;
        }
    }

    @Override
    public void setAutosave(org.postgresql.jdbc.AutoSave autoSave) {
        if (autoSave == getAutosave()) {
            return; // already in that mode; ported code often re-sets the current value
        }
        throw CompatProxies.unsupported(
                "setAutosave", "the autosave mode is fixed at connect time (set the autosave connection property)");
    }

    @Override
    public int getBackendPID() {
        try {
            return core().backendProcessId();
        } catch (SQLException e) {
            return 0; // no core / not yet negotiated: PID unknown
        }
    }

    @Override
    public PGNotification[] getNotifications() throws SQLException {
        PgConnection core = core();
        return PSQLExceptions.call(() -> {
            List<PgNotification> pending = core.pollNotifications();
            PGNotification[] out = new PGNotification[pending.size()];
            for (int i = 0; i < out.length; i++) {
                PgNotification n = pending.get(i);
                out[i] = new Notification(n.channel(), n.processId(), n.payload());
            }
            return out;
        });
    }

    @Override
    public PGNotification[] getNotifications(int timeoutMillis) throws SQLException {
        // Delivery is best-effort; the timeout is accepted for pgjdbc source compatibility only.
        return getNotifications();
    }

    @Override
    public CopyManager getCopyAPI() throws SQLException {
        return new CopyManager(delegate);
    }

    @Override
    public LargeObjectManager getLargeObjectAPI() throws SQLException {
        return new LargeObjectManager(delegate);
    }

    @Override
    public java.sql.Array createArrayOf(String typeName, Object elements) throws SQLException {
        return delegate.createArrayOf(typeName, widen(elements));
    }

    /** See {@link org.postgresql.core.BaseConnection#isColumnSanitiserDisabled()}: always false. */
    public boolean isColumnSanitiserDisabled() {
        return false;
    }

    /** Maps the backend's transaction status code to pgjdbc's {@link org.postgresql.core.TransactionState}. */
    public org.postgresql.core.TransactionState getTransactionState() throws SQLException {
        return switch (core().transactionStatusCode()) {
            case 'T' -> org.postgresql.core.TransactionState.OPEN;
            case 'E' -> org.postgresql.core.TransactionState.FAILED;
            default -> org.postgresql.core.TransactionState.IDLE;
        };
    }

    @Override
    public Map<String, String> getParameterStatuses() {
        try {
            return new HashMap<>(core().parameters());
        } catch (SQLException e) {
            return Map.of();
        }
    }

    @Override
    public String getParameterStatus(String parameterName) {
        try {
            return core().parameters().get(parameterName);
        } catch (SQLException e) {
            return null;
        }
    }

    /**
     * Widens the pgjdbc {@code Object} element argument to the {@code Object[]} the native
     * {@link Connection#createArrayOf(String, Object[])} expects: an {@code Object[]} passes through,
     * a primitive array is boxed element-by-element, and {@code null} is forwarded so the native
     * layer reports the same rejection pgjdbc does.
     */
    private static Object[] widen(Object elements) throws SQLException {
        if (elements == null) {
            return null;
        }
        if (elements instanceof Object[] array) {
            return array;
        }
        if (elements.getClass().isArray()) {
            int length = Array.getLength(elements);
            Object[] boxed = new Object[length];
            for (int i = 0; i < length; i++) {
                boxed[i] = Array.get(elements, i);
            }
            return boxed;
        }
        throw new SQLException("createArrayOf elements must be an array");
    }

    // -- pgjdbc source-compat surface: escapeIdentifier/escapeLiteral are wired below; the rest
    // throw until the corresponding core knob exists. ------------------------------------------

    @Override
    @Deprecated
    public void addDataType(String type, String className) {
        throw CompatProxies.unsupported("addDataType");
    }

    @Override
    public void addDataType(String type, Class<? extends PGobject> klass) {
        throw CompatProxies.unsupported("addDataType");
    }

    @Override
    public void setPrepareThreshold(int threshold) {
        // Read-back state inherited by new statement wrappers; the core prepared-statement cache
        // (the prepareThreshold connection property) governs actual server-side preparation.
        settings.prepareThreshold = VendorSettings.normalizePrepareThreshold(threshold);
    }

    @Override
    public int getPrepareThreshold() {
        return settings.prepareThreshold;
    }

    @Override
    public void setDefaultFetchSize(int fetchSize) throws SQLException {
        if (fetchSize < 0) {
            throw new PSQLException(
                    "Fetch size must be a value greater than or equal to 0.", PSQLState.INVALID_PARAMETER_VALUE);
        }
        settings.defaultFetchSize = fetchSize;
    }

    @Override
    public int getDefaultFetchSize() {
        return settings.defaultFetchSize;
    }

    @Override
    public org.postgresql.jdbc.PreferQueryMode getPreferQueryMode() {
        return settings.preferQueryMode;
    }

    @Override
    public void setAdaptiveFetch(boolean adaptiveFetch) {
        throw CompatProxies.unsupported("setAdaptiveFetch");
    }

    @Override
    public boolean getAdaptiveFetch() {
        return false;
    }

    @Override
    public String escapeIdentifier(String identifier) throws SQLException {
        // Mirrors pgjdbc org.postgresql.core.Utils.escapeIdentifier: wrap in double quotes and
        // double any internal double quote; a NUL byte cannot appear in an identifier.
        StringBuilder out = new StringBuilder(2 + identifier.length() + identifier.length() / 8);
        out.append('"');
        for (int i = 0; i < identifier.length(); i++) {
            char ch = identifier.charAt(i);
            if (ch == '\0') {
                throw new PSQLException("Zero bytes may not occur in identifiers.", PSQLState.INVALID_PARAMETER_VALUE);
            }
            if (ch == '"') {
                out.append('"');
            }
            out.append(ch);
        }
        out.append('"');
        return out.toString();
    }

    @Override
    public String escapeLiteral(String literal) throws SQLException {
        // Mirrors pgjdbc org.postgresql.core.Utils.escapeLiteral: double any single quote, and any
        // backslash while standard_conforming_strings is off; a NUL byte cannot appear. The setting
        // is read per call: SessionBootstrap refuses "off" only at connect time, and a later SET, a
        // function or a role default can still turn it off. Note pgjdbc does NOT add surrounding
        // quotes here -- the caller supplies them.
        boolean doubleBackslashes = !standardConformingStrings();
        StringBuilder out = new StringBuilder(literal.length() + literal.length() / 8);
        for (int i = 0; i < literal.length(); i++) {
            char ch = literal.charAt(i);
            if (ch == '\0') {
                throw new PSQLException(
                        "Zero bytes may not occur in string parameters.", PSQLState.INVALID_PARAMETER_VALUE);
            }
            if (ch == '\'' || (ch == '\\' && doubleBackslashes)) {
                out.append(ch);
            }
            out.append(ch);
        }
        return out.toString();
    }

    private boolean standardConformingStrings() {
        try {
            return core().sessionState().standardConformingStrings();
        } catch (SQLException e) {
            return true; // no core: the bootstrap's guarantee is all there is to go on
        }
    }

    @Override
    public void cancelQuery() throws SQLException {
        // Out-of-band cancel on a fresh side connection; safe to call from another thread while this
        // connection is blocked in a query (the cancelled query fails with SQLSTATE 57014).
        core().cancel();
    }

    /** A {@link PGNotification} view over a core {@link PgNotification}. */
    private record Notification(String name, int pid, String parameter) implements PGNotification {

        @Override
        public String getName() {
            return name;
        }

        @Override
        public int getPID() {
            return pid;
        }

        @Override
        public String getParameter() {
            return parameter;
        }
    }
}
