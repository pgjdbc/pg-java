package org.postgresql.client.protocol;

import static java.util.stream.Collectors.toSet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Verifies the protocol module descriptor stays dependency-free (ADR-0002): it must
 * require nothing beyond {@code java.base} and export its public packages. Reads the
 * compiled {@code module-info.class} directly so the check holds even though tests run
 * on the classpath.
 */
class ModuleDescriptorTest {

    @Test
    void moduleRequiresOnlyJavaBaseAndExportsPublicPackages() throws IOException {
        try (InputStream in = ModuleDescriptorTest.class.getResourceAsStream("/module-info.class")) {
            assertNotNull(in, "module-info.class should be on the classpath");
            ModuleDescriptor descriptor = ModuleDescriptor.read(in);

            assertEquals("org.postgresql.client.protocol", descriptor.name());

            // The invariant is zero RUNTIME dependencies (ADR-0002). A `requires static` is
            // absent at runtime by definition -- the nullness annotations are CLASS-retention and
            // never loaded -- so it is allowed; anything without the STATIC modifier is not.
            Set<String> runtimeRequires = descriptor.requires().stream()
                    .filter(r -> !r.modifiers().contains(ModuleDescriptor.Requires.Modifier.STATIC))
                    .map(ModuleDescriptor.Requires::name)
                    .filter(name -> !name.equals("java.base"))
                    .collect(toSet());
            assertTrue(runtimeRequires.isEmpty(), () -> "unexpected runtime requires: " + runtimeRequires);

            Set<String> exports = descriptor.exports().stream()
                    .map(ModuleDescriptor.Exports::source)
                    .collect(toSet());
            assertTrue(exports.containsAll(Set.of(
                    "org.postgresql.client.protocol",
                    "org.postgresql.client.protocol.buffer",
                    "org.postgresql.client.protocol.framing",
                    "org.postgresql.client.protocol.message")));
        }
    }
}
