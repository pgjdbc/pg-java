package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;

/**
 * An {@link XAResource} over a PostgreSQL connection using two-phase commit (C23.16).
 *
 * <p>Maps the XA lifecycle onto PostgreSQL's prepared transactions: {@code start} opens a local
 * transaction (autocommit off), {@code prepare} issues {@code PREPARE TRANSACTION '<gid>'},
 * {@code commit} issues {@code COMMIT PREPARED} (or a one-phase {@code COMMIT}), {@code rollback}
 * issues {@code ROLLBACK PREPARED} (or rolls back the active transaction), and {@code recover} reads
 * {@code pg_prepared_xacts}. An {@link Xid} is encoded into the transaction gid as
 * {@code formatId_base64(gtrid)_base64(bqual)}.
 */
final class PgXAResource implements XAResource {

    private final Connection connection;
    private int transactionTimeout;

    /** The gid of the branch this resource is currently carrying, or {@code null} if idle. */
    private String associatedGid;

    /** Whether {@link #prepare} has run for the associated branch (local tx now a prepared xact). */
    private boolean prepared;

    PgXAResource(Connection connection) {
        this.connection = connection;
    }

    @Override
    public void start(Xid xid, int flags) throws XAException {
        if (xid == null) {
            throw new XAException(XAException.XAER_INVAL);
        }
        String gid = encode(xid);
        if ((flags & (TMJOIN | TMRESUME)) != 0) {
            // Rejoin/resume: must be the branch this resource already carries.
            if (!gid.equals(associatedGid)) {
                throw new XAException(XAException.XAER_NOTA);
            }
            return;
        }
        // TMNOFLAGS: a fresh branch. This single-connection resource can carry only one.
        if (associatedGid != null) {
            throw new XAException(gid.equals(associatedGid) ? XAException.XAER_DUPID : XAException.XAER_PROTO);
        }
        try {
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw xaException(e);
        }
        associatedGid = gid;
        prepared = false;
    }

    @Override
    public void end(Xid xid, int flags) throws XAException {
        // The transaction stays open until prepare/commit; we keep the association (for
        // validation) and only dissociate on prepare/commit/rollback. Reject a foreign xid.
        if (!isAssociated(xid)) {
            throw new XAException(XAException.XAER_NOTA);
        }
    }

    @Override
    public int prepare(Xid xid) throws XAException {
        if (!isAssociated(xid)) {
            throw new XAException(XAException.XAER_NOTA);
        }
        execute("PREPARE TRANSACTION " + quote(encode(xid)));
        prepared = true;
        restoreAutoCommit();
        return XA_OK;
    }

    @Override
    public void commit(Xid xid, boolean onePhase) throws XAException {
        if (onePhase) {
            // One-phase: commit the live local transaction this resource carries.
            if (!isAssociated(xid)) {
                throw new XAException(XAException.XAER_NOTA);
            }
            if (prepared) {
                throw new XAException(XAException.XAER_PROTO); // already prepared -> must be two-phase
            }
            try {
                connection.commit();
            } catch (SQLException e) {
                throw xaException(e);
            }
            restoreAutoCommit();
            reset();
        } else {
            // Two-phase: commit the prepared transaction by gid (may be a recovered xid).
            execute("COMMIT PREPARED " + quote(encode(xid)));
            if (isAssociated(xid)) {
                reset();
            }
        }
    }

    @Override
    public void rollback(Xid xid) throws XAException {
        if (isAssociated(xid) && !prepared) {
            // Still a live local transaction: roll it back directly.
            try {
                connection.rollback();
            } catch (SQLException e) {
                throw xaException(e);
            }
            restoreAutoCommit();
            reset();
            return;
        }
        // Prepared (or a recovered xid): roll back the prepared transaction by gid.
        execute("ROLLBACK PREPARED " + quote(encode(xid)));
        if (isAssociated(xid)) {
            reset();
        }
    }

    @Override
    public Xid[] recover(int flag) throws XAException {
        if ((flag & TMSTARTRSCAN) == 0 && flag != TMNOFLAGS) {
            return new Xid[0];
        }
        List<Xid> xids = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT gid FROM pg_catalog.pg_prepared_xacts WHERE database = pg_catalog.current_database()")) {
            while (rs.next()) {
                Xid xid = decode(rs.getString(1));
                if (xid != null) {
                    xids.add(xid);
                }
            }
        } catch (SQLException e) {
            throw xaException(e);
        }
        return xids.toArray(new Xid[0]);
    }

    @Override
    public void forget(Xid xid) {
        // PostgreSQL has no per-resource heuristic state to forget.
    }

    @Override
    public boolean isSameRM(XAResource other) {
        return other instanceof PgXAResource o && o.connection == this.connection;
    }

    @Override
    public int getTransactionTimeout() {
        return transactionTimeout;
    }

    @Override
    public boolean setTransactionTimeout(int seconds) {
        this.transactionTimeout = Math.max(0, seconds);
        return true;
    }

    private void execute(String sql) throws XAException {
        try (Statement st = connection.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw xaException(e);
        }
    }

    private void restoreAutoCommit() throws XAException {
        try {
            connection.setAutoCommit(true);
        } catch (SQLException e) {
            throw xaException(e);
        }
    }

    // -- Xid <-> transaction gid encoding. --

    private static String encode(Xid xid) {
        Base64.Encoder encoder = Base64.getEncoder();
        return xid.getFormatId()
                + "_" + encoder.encodeToString(xid.getGlobalTransactionId())
                + "_" + encoder.encodeToString(xid.getBranchQualifier());
    }

    private static Xid decode(String gid) {
        String[] parts = gid.split("_", -1);
        if (parts.length != 3) {
            return null; // a gid this resource did not write
        }
        try {
            int formatId = Integer.parseInt(parts[0]);
            byte[] global = Base64.getDecoder().decode(parts[1]);
            byte[] branch = Base64.getDecoder().decode(parts[2]);
            return new RecoveredXid(formatId, global, branch);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String quote(String gid) {
        return "'" + gid.replace("'", "''") + "'";
    }

    private boolean isAssociated(Xid xid) {
        return xid != null && associatedGid != null && associatedGid.equals(encode(xid));
    }

    private void reset() {
        associatedGid = null;
        prepared = false;
    }

    private static XAException xaException(SQLException cause) {
        XAException xa = new XAException(rmErrorCode(cause));
        xa.initCause(cause);
        return xa;
    }

    /**
     * Map a server error to an XA code. SQLSTATE {@code 42704} (undefined_object) is what
     * {@code COMMIT/ROLLBACK PREPARED} raises for a gid that does not exist -- an already
     * completed (or never-prepared) branch -- which XA models as {@code XAER_NOTA}, not a
     * resource failure the TM should retry.
     */
    private static int rmErrorCode(SQLException cause) {
        return "42704".equals(cause.getSQLState()) ? XAException.XAER_NOTA : XAException.XAER_RMERR;
    }

    /** An {@link Xid} reconstructed from a recovered transaction gid. */
    private record RecoveredXid(int formatId, byte[] global, byte[] branch) implements Xid {
        @Override
        public int getFormatId() {
            return formatId;
        }

        @Override
        public byte[] getGlobalTransactionId() {
            return global.clone();
        }

        @Override
        public byte[] getBranchQualifier() {
            return branch.clone();
        }
    }
}
