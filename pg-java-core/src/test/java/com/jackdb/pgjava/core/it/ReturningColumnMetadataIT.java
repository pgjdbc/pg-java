package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.RowMetadata;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Verifies result-column metadata for the RETURNING clause against a real PostgreSQL (ADR-0006,
 * ADR-0003). A data-modifying statement with RETURNING produces a result set, so RowDescription
 * (and therefore {@code metadata()}) is populated just like a SELECT.
 *
 * <p>Columns in the RETURNING list that are direct table references carry the source table OID and
 * the 1-based column attribute number (attnum), and they keep that source identity even when
 * aliased. Expressions, literals, and computed columns report 0 for both table OID and attnum.
 */
@Timeout(60)
class ReturningColumnMetadataIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
        connection
                .execute("CREATE TEMP TABLE rm1 (id int GENERATED ALWAYS AS IDENTITY, name text)")
                .close();
        connection.execute("CREATE TEMP TABLE rm2 (id int primary key, v text)").close();
        connection.execute("CREATE TEMP TABLE rm3 (a int, b text)").close();
        connection.execute("CREATE TEMP TABLE rm4 (id int)").close();
        connection.execute("CREATE TEMP TABLE rm5 (id int)").close();
        connection
                .execute("CREATE TEMP TABLE rm6 (a int, b text, c bool, d timestamp)")
                .close();
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** The metadata describing the columns produced by {@code sql}. */
    private static RowMetadata meta(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            return rs.metadata();
        }
    }

    /** The pg_class OID of {@code name}, read via regclass. */
    private static long tableOid(String name) {
        try (PgResultStream rs = connection.execute("SELECT '" + name + "'::regclass::oid")) {
            rs.next();
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void insertReturningColumnMetadata() {
        long oid = tableOid("rm1");
        RowMetadata md = meta("INSERT INTO rm1 (name) VALUES ('a') RETURNING id, name");
        assertEquals("id", md.column(1).name());
        assertEquals(23, md.column(1).typeOid());
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(1, md.column(1).columnAttributeNumber());
        assertEquals("name", md.column(2).name());
        assertEquals(25, md.column(2).typeOid());
        assertEquals(2, md.column(2).columnAttributeNumber());
    }

    @Test
    void updateReturningMetadata() {
        long oid = tableOid("rm2");
        RowMetadata md = meta("UPDATE rm2 SET v = v RETURNING id, v");
        assertEquals(2, md.columnCount());
        assertEquals("id", md.column(1).name());
        assertEquals("v", md.column(2).name());
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(2).tableOid()));
    }

    @Test
    void deleteReturningStarMetadata() {
        long oid = tableOid("rm3");
        RowMetadata md = meta("DELETE FROM rm3 RETURNING *");
        assertEquals(2, md.columnCount());
        assertEquals("a", md.column(1).name());
        assertEquals("b", md.column(2).name());
        assertEquals(1, md.column(1).columnAttributeNumber());
        assertEquals(2, md.column(2).columnAttributeNumber());
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(oid, Integer.toUnsignedLong(md.column(2).tableOid()));
    }

    @Test
    void returningExpressionHasZeroTableOid() {
        RowMetadata md = meta("INSERT INTO rm4 (id) VALUES (1) RETURNING id + 100 AS bumped");
        assertEquals("bumped", md.column(1).name());
        assertEquals(0, md.column(1).tableOid());
        assertEquals(0, md.column(1).columnAttributeNumber());
    }

    @Test
    void returningAliasKeepsSource() {
        long oid = tableOid("rm5");
        RowMetadata md = meta("INSERT INTO rm5 (id) VALUES (1) RETURNING id AS the_id");
        assertEquals("the_id", md.column(1).name());
        assertEquals(oid, Integer.toUnsignedLong(md.column(1).tableOid()));
        assertEquals(1, md.column(1).columnAttributeNumber());
    }

    @Test
    void returningTypeOids() {
        RowMetadata md = meta("INSERT INTO rm6 (a,b,c,d) VALUES (1,'x',true,now()) RETURNING a,b,c,d");
        assertEquals(23, md.column(1).typeOid());
        assertEquals(25, md.column(2).typeOid());
        assertEquals(16, md.column(3).typeOid());
        assertEquals(1114, md.column(4).typeOid());
    }
}
