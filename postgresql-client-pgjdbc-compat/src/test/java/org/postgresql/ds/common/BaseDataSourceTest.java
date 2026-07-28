package org.postgresql.ds.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import javax.naming.Reference;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** Covers the common DataSource JavaBean: URL round-trips, the property bag, JNDI, serialization. */
class BaseDataSourceTest {

    @Test
    void urlReflectsBeanConfiguration() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerName("db.example.com");
        ds.setPortNumber(5433);
        ds.setDatabaseName("app");
        assertEquals("jdbc:postgresql://db.example.com:5433/app", ds.getUrl());
        assertEquals(ds.getUrl(), ds.getURL());
    }

    @Test
    void urlRoundTripsThroughSetUrl() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql://h1:5433,h2/app?ApplicationName=demo&currentSchema=s1");
        assertArrayEquals(new String[] {"h1", "h2"}, ds.getServerNames());
        assertArrayEquals(new int[] {5433, 0}, ds.getPortNumbers());
        assertEquals("app", ds.getDatabaseName());
        assertEquals("demo", ds.getApplicationName());
        assertEquals("s1", ds.getCurrentSchema());
        assertEquals(ds.getUrl(), copyViaSetUrl(ds).getUrl());
    }

    @Test
    void rejectedUrlIsRedactedInTheMessage() {
        // The rejection quotes the URL back, and a URL that missed the scheme check is still a URL:
        // it can carry a password, which must not reach an exception message or a log (ADR-0010).
        PGSimpleDataSource ds = new PGSimpleDataSource();
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> ds.setUrl("postgresql://app:s3cret@db.example.com/app?password=hunter2"));
        assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
        assertFalse(e.getMessage().contains("hunter2"), e.getMessage());
        assertTrue(e.getMessage().contains("db.example.com"), e.getMessage());
    }

    @Test
    void shortFormUrlTargetsLocalhost() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql:app");
        assertEquals("localhost", ds.getServerName());
        assertEquals(0, ds.getPortNumber());
        assertEquals("app", ds.getDatabaseName());
    }

    @Test
    void identityPropertiesRouteToFields() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setProperty("user", "alice");
        ds.setProperty("password", "secret");
        ds.setProperty("serverName", "h");
        ds.setProperty("portNumber", "5444");
        ds.setProperty("databaseName", "d");
        assertEquals("alice", ds.getUser());
        assertEquals("secret", ds.getPassword());
        assertEquals("h", ds.getServerName());
        assertEquals(5444, ds.getPortNumber());
        assertEquals("d", ds.getDatabaseName());
        // Identity fields never leak into the URL query string.
        assertEquals("jdbc:postgresql://h:5444/d", ds.getUrl());
    }

    @Test
    void bagPropertiesRoundTripWithDefaults() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        assertEquals(5, ds.getPrepareThreshold());
        ds.setPrepareThreshold(1);
        assertEquals(1, ds.getPrepareThreshold());
        assertEquals(0, ds.getDefaultRowFetchSize());
        ds.setDefaultRowFetchSize(100);
        assertEquals(100, ds.getDefaultRowFetchSize());
    }

    @Test
    void jndiReferenceRoundTrips() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerName("h");
        ds.setPortNumber(5433);
        ds.setDatabaseName("d");
        ds.setUser("u");
        ds.setPassword("p");

        Reference ref = ds.getReference();
        Object restored = new PGObjectFactory().getObjectInstance(ref, null, null, null);
        PGSimpleDataSource copy = assertInstanceOf(PGSimpleDataSource.class, restored);
        assertEquals(ds.getUrl(), copy.getUrl());
        assertEquals("u", copy.getUser());
        assertEquals("p", copy.getPassword());
    }

    @Test
    void serializationRoundTrips() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql://h:5433/d?ApplicationName=demo");
        ds.setUser("u");

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(ds);
        }
        PGSimpleDataSource copy;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (PGSimpleDataSource) in.readObject();
        }
        assertEquals(ds.getUrl(), copy.getUrl());
        assertEquals("u", copy.getUser());
    }

    private static PGSimpleDataSource copyViaSetUrl(PGSimpleDataSource source) {
        PGSimpleDataSource copy = new PGSimpleDataSource();
        copy.setUrl(source.getUrl());
        return copy;
    }
}
