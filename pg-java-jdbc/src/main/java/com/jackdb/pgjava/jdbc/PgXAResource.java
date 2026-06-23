package com.jackdb.pgjava.jdbc;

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

    PgXAResource(Connection connection) {
        this.connection = connection;
    }

    @Override
    public void start(Xid xid, int flags) throws XAException {
        try {
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw xaException(e);
        }
    }

    @Override
    public void end(Xid xid, int flags) {
        // PostgreSQL keeps the transaction open until prepare/commit; nothing to disassociate here.
    }

    @Override
    public int prepare(Xid xid) throws XAException {
        execute("PREPARE TRANSACTION " + quote(encode(xid)));
        restoreAutoCommit();
        return XA_OK;
    }

    @Override
    public void commit(Xid xid, boolean onePhase) throws XAException {
        try {
            if (onePhase) {
                connection.commit();
                restoreAutoCommit();
            } else {
                execute("COMMIT PREPARED " + quote(encode(xid)));
            }
        } catch (SQLException e) {
            throw xaException(e);
        }
    }

    @Override
    public void rollback(Xid xid) throws XAException {
        try (Statement st = connection.createStatement()) {
            st.execute("ROLLBACK PREPARED " + quote(encode(xid)));
        } catch (SQLException prepared) {
            // Not prepared yet: roll back the still-active local transaction instead.
            try {
                connection.rollback();
                restoreAutoCommit();
            } catch (SQLException e) {
                throw xaException(e);
            }
        }
    }

    @Override
    public Xid[] recover(int flag) throws XAException {
        if ((flag & TMSTARTRSCAN) == 0 && flag != TMNOFLAGS) {
            return new Xid[0];
        }
        List<Xid> xids = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT gid FROM pg_prepared_xacts")) {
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

    private static XAException xaException(SQLException cause) {
        XAException xa = new XAException(XAException.XAER_RMERR);
        xa.initCause(cause);
        return xa;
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
