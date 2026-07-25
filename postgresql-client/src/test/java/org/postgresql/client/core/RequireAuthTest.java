package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RequireAuthTest {

    @Test
    void allowListPermitsOnlyListedMethods() {
        RequireAuth policy = RequireAuth.fromString("scram-sha-256,md5");
        assertTrue(policy.allows(AuthMethod.SCRAM));
        assertTrue(policy.allows(AuthMethod.MD5));
        assertFalse(policy.allows(AuthMethod.CLEARTEXT));
        assertFalse(policy.allows(AuthMethod.NONE));
    }

    @Test
    void negatedListForbidsListedMethods() {
        RequireAuth policy = RequireAuth.fromString("!password,!md5");
        assertFalse(policy.allows(AuthMethod.CLEARTEXT));
        assertFalse(policy.allows(AuthMethod.MD5));
        assertTrue(policy.allows(AuthMethod.SCRAM));
        assertTrue(policy.allows(AuthMethod.NONE));
    }

    @Test
    void noneMatchesTrustConnections() {
        assertTrue(RequireAuth.fromString("none").allows(AuthMethod.NONE));
        assertFalse(RequireAuth.fromString("none").allows(AuthMethod.SCRAM));
    }

    @Test
    void mixedNegationIsRejected() {
        assertThrows(PgConfigurationException.class, () -> RequireAuth.fromString("scram-sha-256,!md5"));
    }

    @Test
    void unknownMethodIsRejected() {
        assertThrows(PgConfigurationException.class, () -> RequireAuth.fromString("magic"));
    }
}
