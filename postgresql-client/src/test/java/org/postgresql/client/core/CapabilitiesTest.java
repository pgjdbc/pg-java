package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolConstants;

class CapabilitiesTest {

    @Test
    void serverVersionFromVersionNum() {
        assertEquals(new ServerVersion(18, 0), ServerVersion.fromVersionNum(180000));
        assertEquals(new ServerVersion(14, 5), ServerVersion.fromVersionNum(140005));
        assertEquals(9, ServerVersion.fromVersionNum(90605).major());
        assertEquals(6, ServerVersion.fromVersionNum(90605).minor());
    }

    @Test
    void serverVersionParsesStrings() {
        assertEquals(new ServerVersion(18, 0), ServerVersion.parse("18.0"));
        assertEquals(new ServerVersion(16, 3), ServerVersion.parse("16.3"));
        assertEquals(14, ServerVersion.parse("14.10 (Debian 14.10-1.pgdg120+1)").major());
        assertEquals(10, ServerVersion.parse("14.10 (Debian 14.10-1.pgdg120+1)").minor());
        assertEquals(9, ServerVersion.parse("9.6.5").major());
    }

    @Test
    void serverVersionAtLeastComparesMajorAndMinor() {
        assertTrue(new ServerVersion(9, 4).atLeast(9, 4));
        assertTrue(new ServerVersion(9, 6).atLeast(9, 4));
        assertTrue(new ServerVersion(10, 0).atLeast(9, 4));
        assertFalse(new ServerVersion(9, 3).atLeast(9, 4));
        assertFalse(new ServerVersion(8, 4).atLeast(9, 4));
    }

    @Test
    void serverVersionRejectsGarbage() {
        assertThrows(PgConfigurationException.class, () -> ServerVersion.parse(""));
        assertThrows(PgConfigurationException.class, () -> ServerVersion.parse("not-a-version"));
    }

    @Test
    void protocolVersionPolicyParsing() {
        assertEquals(ProtocolVersionPolicy.V3_0, ProtocolVersionPolicy.fromString("3.0"));
        assertEquals(ProtocolVersionPolicy.V3_2, ProtocolVersionPolicy.fromString("3.2"));
        assertEquals(ProtocolVersionPolicy.LATEST, ProtocolVersionPolicy.fromString("LATEST"));
        assertThrows(PgConfigurationException.class, () -> ProtocolVersionPolicy.fromString("4.0"));
    }

    @Test
    void protocolVersionPolicyBehavior() {
        assertEquals(ProtocolConstants.PROTOCOL_3_0, ProtocolVersionPolicy.V3_0.requestedVersionCode());
        assertFalse(ProtocolVersionPolicy.V3_0.allowsNegotiationFallback());
        assertEquals(ProtocolConstants.PROTOCOL_3_2, ProtocolVersionPolicy.LATEST.requestedVersionCode());
        assertTrue(ProtocolVersionPolicy.LATEST.allowsNegotiationFallback());
        assertFalse(ProtocolVersionPolicy.V3_2.allowsNegotiationFallback());
    }

    @Test
    void capabilitiesGateByMajorVersion() {
        Capabilities pg13 = new Capabilities(new ServerVersion(13, 0), ProtocolConstants.PROTOCOL_3_0);
        assertTrue(pg13.supportsScram());
        assertFalse(pg13.supportsMultirange());
        assertFalse(pg13.supportsMergeCommandTag());

        Capabilities pg14 = new Capabilities(new ServerVersion(14, 0), ProtocolConstants.PROTOCOL_3_0);
        assertTrue(pg14.supportsMultirange());
        assertTrue(pg14.supportsNumericInfinity());
        assertFalse(pg14.supportsMergeCommandTag());

        Capabilities pg15 = new Capabilities(new ServerVersion(15, 0), ProtocolConstants.PROTOCOL_3_0);
        assertTrue(pg15.supportsMergeCommandTag());
        assertFalse(pg15.supportsDirectSslNegotiation());

        Capabilities pg17 = new Capabilities(new ServerVersion(17, 0), ProtocolConstants.PROTOCOL_3_0);
        assertTrue(pg17.supportsDirectSslNegotiation());
    }

    @Test
    void protocol32CapabilityFollowsNegotiatedVersion() {
        Capabilities pg18_30 = new Capabilities(new ServerVersion(18, 0), ProtocolConstants.PROTOCOL_3_0);
        assertFalse(pg18_30.supportsProtocol32());

        Capabilities pg18_32 = new Capabilities(new ServerVersion(18, 0), ProtocolConstants.PROTOCOL_3_2);
        assertTrue(pg18_32.supportsProtocol32());
    }
}
