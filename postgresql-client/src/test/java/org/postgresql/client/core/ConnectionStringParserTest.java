package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.jdbc.ConnectionStringParser;

class ConnectionStringParserTest {

    private static PgConnectionConfig parse(String url) {
        return ConnectionStringParser.parse(url, Map.of());
    }

    @Test
    void prepareThresholdIsStrictlyNonNegative() {
        // Core stays sane: a threshold is a count. pgjdbc's "-1 means force-binary/prepare-first"
        // sentinel is a dialect quirk translated by the pgjdbc-compat layer, never by core.
        assertEquals(0, parse("postgresql://h/db?user=app&prepareThreshold=0").prepareThreshold());
        assertEquals(7, parse("postgresql://h/db?user=app&prepareThreshold=7").prepareThreshold());
        assertThrows(PgConfigurationException.class, () -> parse("postgresql://h/db?user=app&prepareThreshold=-1"));
    }

    @Test
    void parsesFullUri() {
        PgConnectionConfig c =
                parse("postgresql://app:s3cret@db.example.com:5432/appdb?sslmode=require&application_name=svc");
        assertEquals("db.example.com", c.firstHost().host());
        assertEquals(5432, c.firstHost().port());
        assertEquals("app", c.user());
        assertEquals("appdb", c.database());
        assertEquals(SslMode.REQUIRE, c.sslMode());
        assertEquals("svc", c.applicationName());
    }

    @Test
    void parsesNativePgScheme() {
        // ADR-0015: the pg:// scheme uses the same grammar as postgresql://.
        PgConnectionConfig c = parse("pg://app:s3cret@db.example.com:5432/appdb?sslmode=require");
        assertEquals("db.example.com", c.firstHost().host());
        assertEquals(5432, c.firstHost().port());
        assertEquals("app", c.user());
        assertEquals("appdb", c.database());
        assertEquals(SslMode.REQUIRE, c.sslMode());
    }

    @Test
    void parsesMultipleHostsWithPorts() {
        PgConnectionConfig c = parse("postgresql://h1:5432,h2:5433,h3/db?user=app");
        assertTrue(c.isMultiHost());
        assertEquals(3, c.hosts().size());
        assertEquals(5432, c.hosts().get(0).port());
        assertEquals(5433, c.hosts().get(1).port());
        assertEquals(HostAndPort.DEFAULT_PORT, c.hosts().get(2).port());
    }

    @Test
    void parsesIpv6HostsWithAndWithoutPort() {
        PgConnectionConfig withPort = parse("postgresql://[2001:db8::1]:6432/db?user=app");
        assertEquals("2001:db8::1", withPort.firstHost().host());
        assertEquals(6432, withPort.firstHost().port());

        PgConnectionConfig noPort = parse("postgresql://[::1]/db?user=app");
        assertEquals("::1", noPort.firstHost().host());
        assertEquals(HostAndPort.DEFAULT_PORT, noPort.firstHost().port());
    }

    @Test
    void uriWithoutPassword() {
        PgConnectionConfig c = parse("postgresql://app@host/db");
        assertEquals("app", c.user());
        assertEquals(null, c.password());
    }

    @Test
    void percentDecodesUserInfoAndParams() {
        PgConnectionConfig c = parse("postgresql://foo%40bar@host/db?application_name=my%20app");
        assertEquals("foo@bar", c.user());
        assertEquals("my app", c.applicationName());
    }

    @Test
    void parsesKeyValueForm() {
        PgConnectionConfig c = ConnectionStringParser.parse(
                "host=localhost port=5433 dbname=test user=app password=secret sslmode=disable", Map.of());
        assertEquals("localhost", c.firstHost().host());
        assertEquals(5433, c.firstHost().port());
        assertEquals("test", c.database());
        assertEquals("app", c.user());
        assertEquals(SslMode.DISABLE, c.sslMode());
    }

    @Test
    void keyValueSupportsQuotedValues() {
        PgConnectionConfig c =
                ConnectionStringParser.parse("host=h user=app options='-c statement_timeout=1000'", Map.of());
        assertEquals("-c statement_timeout=1000", c.options());
    }

    @Test
    void keyValueSupportsEscapedQuoteInsideQuotedValue() {
        // A backslash-escaped quote is a literal, not the terminator: this value is well-formed.
        PgConnectionConfig c = ConnectionStringParser.parse("host=h user=app application_name='a\\'b'", Map.of());
        assertEquals("a'b", c.applicationName());
    }

    @Test
    void rejectsUnterminatedQuotedValue() {
        // The opening quote is never closed, so the rest of the string was previously swallowed
        // whole as one host value instead of being rejected.
        assertThrows(
                PgConfigurationException.class,
                () -> ConnectionStringParser.parse("host='localhost port=5432 user=x", Map.of()));
    }

    @Test
    void rejectsTrailingBackslashInQuotedValue() {
        // The trailing backslash escapes the closing quote, leaving the value unterminated.
        assertThrows(
                PgConfigurationException.class, () -> ConnectionStringParser.parse("host='localhost\\'", Map.of()));
    }

    @Test
    void environmentVariablesProvideDefaults() {
        Map<String, String> env = Map.of(
                "PGHOST", "envhost",
                "PGPORT", "5400",
                "PGUSER", "enviro",
                "PGDATABASE", "envdb",
                "PGSSLMODE", "verify-full");
        PgConnectionConfig c = ConnectionStringParser.parse("postgresql:///", env);
        assertEquals("envhost", c.firstHost().host());
        assertEquals(5400, c.firstHost().port());
        assertEquals("enviro", c.user());
        assertEquals("envdb", c.database());
        assertEquals(SslMode.VERIFY_FULL, c.sslMode());
    }

    @Test
    void explicitSslTrueOutranksTheEnvironmentSslMode() {
        // PGSSLMODE is a default, not an override: it must not turn an explicit ssl=true into a
        // cleartext session. ssl=true means verify-full (ADR-0009).
        Map<String, String> env = Map.of("PGSSLMODE", "disable");
        PgConnectionConfig c = ConnectionStringParser.parse("postgresql://h/db?user=app&ssl=true", env);
        assertEquals(SslMode.VERIFY_FULL, c.sslMode());
    }

    @Test
    void anSslModeParameterStillOutranksSslTrue() {
        // An explicit sslmode parameter is the more specific statement of intent; ssl=true does
        // not override it (and the environment plays no part when both are in the URL).
        Map<String, String> env = Map.of("PGSSLMODE", "verify-full");
        PgConnectionConfig c = ConnectionStringParser.parse("postgresql://h/db?user=app&ssl=true&sslmode=require", env);
        assertEquals(SslMode.REQUIRE, c.sslMode());
    }

    @Test
    void anUnrecognisedSslValueIsRefused() {
        for (String value : new String[] {"require", "verify-full", "y", "enabled"}) {
            assertThrows(
                    PgConfigurationException.class,
                    () -> parse("postgresql://h/db?user=app&ssl=" + value),
                    "ssl=" + value);
        }
    }

    @Test
    void sslFalseKeepsTheDefaultMode() {
        for (String value : new String[] {"false", "0", "no", "off", "FALSE"}) {
            assertEquals(
                    SslMode.PREFER,
                    parse("postgresql://h/db?user=app&ssl=" + value).sslMode(),
                    value);
        }
    }

    @Test
    void anSslModeParameterMakesTheSslValueIrrelevant() {
        // As in pgjdbc, ssl is ignored when sslmode is set, so its value is not checked either.
        PgConnectionConfig c = parse("postgresql://h/db?user=app&ssl=require&sslmode=verify-ca");
        assertEquals(SslMode.VERIFY_CA, c.sslMode());
    }

    @Test
    void ignoreEnvironmentDropsEveryPgVariable() {
        // One switch rather than a list of variables to distrust: the set grows, and what the
        // caller means is "configure me from this string and nothing else".
        Map<String, String> env = Map.of(
                "PGHOST", "envhost",
                "PGPORT", "5400",
                "PGUSER", "enviro",
                "PGDATABASE", "envdb",
                "PGPASSWORD", "envsecret",
                "PGSSLMODE", "disable",
                "PGAPPNAME", "envapp");

        PgConnectionConfig c = ConnectionStringParser.parse("postgresql:///?user=app&ignoreEnvironment=true", env);

        assertEquals("localhost", c.firstHost().host());
        assertEquals(HostAndPort.DEFAULT_PORT, c.firstHost().port());
        assertEquals("app", c.user());
        assertEquals(null, c.password());
        assertEquals(SslMode.PREFER, c.sslMode(), "PGSSLMODE=disable must not reach the config");
    }

    @Test
    void ignoreEnvironmentIsNotForwardedAsARuntimeParameter() {
        PgConnectionConfig c =
                ConnectionStringParser.parse("postgresql://h/db?user=app&ignoreEnvironment=true", Map.of());
        assertFalse(c.runtimeParameters().containsKey("ignoreEnvironment"));
    }

    @Test
    void theEnvironmentIsStillReadByDefault() {
        // Core keeps libpq parity: the opt-out is opt-in. (The compat driver flips the default,
        // because pgjdbc reads no environment at all.)
        Map<String, String> env = Map.of("PGUSER", "enviro", "PGSSLMODE", "disable");
        PgConnectionConfig c = ConnectionStringParser.parse("postgresql://h/db", env);
        assertEquals("enviro", c.user());
        assertEquals(SslMode.DISABLE, c.sslMode());
    }

    @Test
    void connectionStringOverridesEnvironment() {
        Map<String, String> env = Map.of("PGUSER", "enviro", "PGHOST", "envhost");
        PgConnectionConfig c = ConnectionStringParser.parse("postgresql://urlhost/db?user=urluser", env);
        assertEquals("urlhost", c.firstHost().host());
        assertEquals("urluser", c.user());
    }

    @Test
    void hostParamSuppliesHostWhenAuthorityEmpty() {
        PgConnectionConfig c = parse("postgresql:///appdb?host=/var/run/postgresql&user=app");
        assertEquals("/var/run/postgresql", c.firstHost().host());
        assertEquals("appdb", c.database());
    }

    @Test
    void connectTimeoutParsedAsSeconds() {
        PgConnectionConfig c = parse("postgresql://h/db?user=app&connect_timeout=15");
        assertEquals(Duration.ofSeconds(15), c.connectTimeout());
    }

    @Test
    void loginSocketAndCancelTimeoutsParsedAsSeconds() {
        PgConnectionConfig c =
                parse("postgresql://h/db?user=app&loginTimeout=20&socketTimeout=30&cancelSignalTimeout=5");
        assertEquals(Duration.ofSeconds(20), c.loginTimeout());
        assertEquals(Duration.ofSeconds(30), c.socketTimeout());
        assertEquals(Duration.ofSeconds(5), c.cancelTimeout());
    }

    @Test
    void rejectsNegativeTimeout() {
        assertThrows(
                PgConfigurationException.class,
                () -> ConnectionStringParser.parse("postgresql://h/db?user=app&socketTimeout=-1", Map.of()));
    }

    @Test
    void unrecognizedParamsBecomeRuntimeParameters() {
        PgConnectionConfig c = parse("postgresql://h/db?user=app&search_path=public,extensions");
        assertEquals("public,extensions", c.runtimeParameters().get("search_path"));
    }

    @Test
    void rejectsNullAndMalformed() {
        assertThrows(PgConfigurationException.class, () -> ConnectionStringParser.parse(null, Map.of()));
        assertThrows(PgConfigurationException.class, () -> ConnectionStringParser.parse("host user=app", Map.of()));
    }

    @Test
    void malformedPercentEscapeIsAConfigurationError() {
        for (String url :
                new String[] {"postgresql://h/db?user=app&password=a%zzb", "postgresql://h/d%4", "postgresql://h/db%"
                }) {
            PgConfigurationException e = assertThrows(
                    PgConfigurationException.class, () -> ConnectionStringParser.parse(url, Map.of()), url);
            assertFalse(e.getMessage().contains("a%zzb"), e.getMessage());
        }
    }

    @Test
    void nonAsciiCharactersSurviveAlongsideEscapes() {
        PgConnectionConfig c = ConnectionStringParser.parse(
                "postgresql://h/caf\u00e9%20db?user=\u00fcser%2B1&application_name=\u65e5%41", Map.of());
        assertEquals("caf\u00e9 db", c.database());
        assertEquals("\u00fcser+1", c.user());
        assertEquals("\u65e5A", c.applicationName());
    }

    @Test
    void repeatedQueryKeyKeepsItsLastValue() {
        PgConnectionConfig c = parse("postgresql://h/db?user=app&sslmode=disable&application_name=a&sslmode=require");
        assertEquals(SslMode.REQUIRE, c.sslMode());
        assertEquals("a", c.applicationName());
    }

    @Test
    void userinfoAndPathStillOutrankTheQuery() {
        PgConnectionConfig c = parse("postgresql://alice@h/db?user=mallory&dbname=other&user=eve");
        assertEquals("alice", c.user());
        assertEquals("db", c.database());
    }

    @Test
    void repeatedKeyValueKeyKeepsItsLastValue() {
        PgConnectionConfig c =
                ConnectionStringParser.parse("host=h user=app sslmode=disable sslmode=require", Map.of());
        assertEquals(SslMode.REQUIRE, c.sslMode());
    }
}
