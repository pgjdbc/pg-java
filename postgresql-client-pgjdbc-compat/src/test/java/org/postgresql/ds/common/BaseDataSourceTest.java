package org.postgresql.ds.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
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
    void serverNameThatWouldEndTheHostIsRefused() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        for (String bad : new String[] {
            "h/realdb?sslmode=disable&x=", "h?sslmode=disable", "user@h", "a,b", "h#x", "h x", "h%2f", "h=x"
        }) {
            assertThrows(IllegalArgumentException.class, () -> ds.setServerName(bad), bad);
            assertThrows(IllegalArgumentException.class, () -> ds.setServerNames(new String[] {"ok", bad}), bad);
        }
        assertEquals("localhost", ds.getServerName());
        ds.setServerNames(new String[] {"[::1]", "db-1.example.com"});
        assertArrayEquals(new String[] {"[::1]", "db-1.example.com"}, ds.getServerNames());
    }

    @Test
    void bagKeysAreEncodedInTheUrl() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setDatabaseName("app");
        ds.setSslMode("verify-full");
        ds.setProperty("x&sslmode", "disable");
        String url = ds.getUrl();
        assertFalse(url.contains("x&sslmode"), url);
        assertEquals("verify-full", copyViaSetUrl(ds).getSslMode());
        assertEquals("disable", copyViaSetUrl(ds).getProperty("x&sslmode"));
    }

    @Test
    void urlUserinfoSetsTheCredentialsNotTheServerName() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql://alice:s3cret%40p+w@db.example.com:5433/app");
        assertEquals("db.example.com", ds.getServerName());
        assertEquals(5433, ds.getPortNumber());
        assertEquals("alice", ds.getUser());
        assertEquals("s3cret@p+w", ds.getPassword());
        assertFalse(ds.getUrl().contains("s3cret"), ds.getUrl());

        PGSimpleDataSource noPort = new PGSimpleDataSource();
        noPort.setUrl("jdbc:postgresql://bob:pw@db.example.com/app");
        assertEquals("db.example.com", noPort.getServerName());
        assertEquals("bob", noPort.getUser());
    }

    @Test
    void badPortIsReportedWithoutTheRestOfTheUrl() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> ds.setUrl("jdbc:postgresql://db:54x2/app?password=s3cret"));
        assertTrue(e.getMessage().contains("54x2"), e.getMessage());
        assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
    }

    @Test
    void spacesRoundTripWithoutPlusSigns() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setDatabaseName("my db");
        ds.setOptions("-c statement_timeout=5s");
        ds.setApplicationName("a+b c");
        String url = ds.getUrl();
        // The compat driver decodes %XX only, so a '+' for a space would arrive as a '+'.
        assertFalse(url.contains("+"), url);
        PGSimpleDataSource copy = copyViaSetUrl(ds);
        assertEquals("my db", copy.getDatabaseName());
        assertEquals("-c statement_timeout=5s", copy.getOptions());
        assertEquals("a+b c", copy.getApplicationName());
    }

    static final AtomicBoolean STATIC_INIT_RAN = new AtomicBoolean();

    /** Not a BaseDataSource, with a static initializer; named only by string so nothing else loads it. */
    public static class StaticInitProbe {
        static {
            STATIC_INIT_RAN.set(true);
        }
    }

    @Test
    void objectFactoryDoesNotInitializeAClassOutsideTheFamily() throws Exception {
        Reference ref = new Reference(
                BaseDataSourceTest.class.getName() + "$StaticInitProbe", PGObjectFactory.class.getName(), null);

        assertNull(new PGObjectFactory().getObjectInstance(ref, null, null, null));
        assertFalse(STATIC_INIT_RAN.get(), "the named class's static initializer must not have run");
    }

    @Test
    void setUrlKeepsALiteralPlusAsTheDriversDo() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql://h/my+db?ApplicationName=a+b%20c&options=-c%20x%3D1");
        assertEquals("my+db", ds.getDatabaseName());
        assertEquals("a+b c", ds.getApplicationName());
        assertEquals("-c x=1", ds.getOptions());
        assertThrows(IllegalArgumentException.class, () -> ds.setUrl("jdbc:postgresql://h/db?x=%zz"));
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
