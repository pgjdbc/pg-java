package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import org.junit.jupiter.api.Test;

/**
 * SNI selection (ADR-0009): a real hostname is sent as the SNI server name, while an IP literal is
 * not. A hostname that merely starts with a digit (1and1.example.com) is a name, not a literal, and
 * must still get SNI -- the bug analysis-013 F14 flagged (the old check looked only at the first
 * character).
 */
class TlsContextsTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("u")
                .database("d")
                .build();
    }

    private static SSLParameters parametersFor(String host) throws Exception {
        return TlsContexts.parameters(SSLContext.getDefault(), config(), host);
    }

    @Test
    void digitLeadingHostnameStillGetsSni() throws Exception {
        SSLParameters parameters = parametersFor("1and1.example.com");
        List<javax.net.ssl.SNIServerName> names = parameters.getServerNames();
        assertEquals(1, names.size(), "a hostname starting with a digit must still send SNI");
        assertEquals("1and1.example.com", ((SNIHostName) names.get(0)).getAsciiName());
    }

    @Test
    void ipv4LiteralGetsNoSni() throws Exception {
        List<javax.net.ssl.SNIServerName> names = parametersFor("192.168.1.1").getServerNames();
        assertTrue(names == null || names.isEmpty(), "an IPv4 literal must not be sent as SNI");
    }

    @Test
    void ipv6LiteralGetsNoSni() throws Exception {
        List<javax.net.ssl.SNIServerName> names = parametersFor("::1").getServerNames();
        assertTrue(names == null || names.isEmpty(), "an IPv6 literal must not be sent as SNI");
    }
}
