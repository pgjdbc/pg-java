package org.postgresql.client.bench.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Image-reference resolution for the managed-server mode (no Docker needed). */
class ManagedPostgresTest {

    @Test
    void bareVersionBecomesOfficialImage() {
        assertEquals("postgres:16", ManagedPostgres.resolveImage("16"));
        assertEquals("postgres:17.2", ManagedPostgres.resolveImage("17.2"));
    }

    @Test
    void fullImageReferencePassesThrough() {
        assertEquals("postgres:16-alpine", ManagedPostgres.resolveImage("postgres:16-alpine"));
        assertEquals("ghcr.io/org/postgres:16", ManagedPostgres.resolveImage("ghcr.io/org/postgres:16"));
    }
}
