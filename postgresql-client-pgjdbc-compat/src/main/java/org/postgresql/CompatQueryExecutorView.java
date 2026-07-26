package org.postgresql;

import java.sql.SQLException;
import org.postgresql.core.QueryExecutor;
import org.postgresql.core.TransactionState;
import org.postgresql.jdbc.AutoSave;

/**
 * The {@link QueryExecutor} handed out by {@code BaseConnection.getQueryExecutor()}: a view onto the
 * same connection {@link CompatConnectionView} serves, not a protocol engine. See
 * {@link QueryExecutor} for why there is nothing else to hand out.
 */
final class CompatQueryExecutorView implements QueryExecutor {

    private static final String UNSUPPORTED_SUFFIX = " is not supported by the pg-java pgjdbc compat layer";

    private final CompatConnectionView connection;

    CompatQueryExecutorView(CompatConnectionView connection) {
        this.connection = connection;
    }

    @Override
    public AutoSave getAutoSave() {
        return connection.getAutosave();
    }

    @Override
    public void setAutoSave(AutoSave autoSave) {
        connection.setAutosave(autoSave);
    }

    @Override
    public TransactionState getTransactionState() throws SQLException {
        return connection.getTransactionState();
    }

    @Override
    public void setFlushCacheOnDdl(boolean flushCacheOnDdl) {
        requireAlwaysFlushing(flushCacheOnDdl, "setFlushCacheOnDdl");
    }

    @Override
    public void setFlushCacheOnDeallocate(boolean flushCacheOnDeallocate) {
        requireAlwaysFlushing(flushCacheOnDeallocate, "setFlushCacheOnDeallocate");
    }

    private static void requireAlwaysFlushing(boolean requested, String method) {
        if (requested) {
            return; // already what the driver does
        }
        throw new UnsupportedOperationException(method + "(false)" + UNSUPPORTED_SUFFIX
                + ": the prepared-statement cache is always invalidated, because a stale server-side"
                + " plan is a wrong answer rather than a slow one");
    }

    @Override
    public void removeBinarySendOid(int oid) {
        throw binaryFormatIsPerCodec("removeBinarySendOid", oid);
    }

    @Override
    public void removeBinaryReceiveOid(int oid) {
        throw binaryFormatIsPerCodec("removeBinaryReceiveOid", oid);
    }

    private static UnsupportedOperationException binaryFormatIsPerCodec(String method, int oid) {
        return new UnsupportedOperationException(method + "(" + oid + ")" + UNSUPPORTED_SUFFIX
                + ": the wire format is chosen by the registered codec for the type, not from a"
                + " per-OID list; register a codec to change it");
    }

    @Override
    public int getServerVersionNum() throws SQLException {
        return connection.serverVersionNum();
    }

    @Override
    public int getProtocolVersion() throws SQLException {
        return connection.negotiatedProtocolMinorVersion();
    }
}
