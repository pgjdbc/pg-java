package com.jackdb.pgjava.protocol;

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

            assertEquals("com.jackdb.pgjava.protocol", descriptor.name());

            Set<String> nonBaseRequires = descriptor.requires().stream()
                    .map(ModuleDescriptor.Requires::name)
                    .filter(name -> !name.equals("java.base"))
                    .collect(toSet());
            assertTrue(nonBaseRequires.isEmpty(), () -> "unexpected requires: " + nonBaseRequires);

            Set<String> exports = descriptor.exports().stream()
                    .map(ModuleDescriptor.Exports::source)
                    .collect(toSet());
            assertTrue(exports.containsAll(Set.of(
                    "com.jackdb.pgjava.protocol",
                    "com.jackdb.pgjava.protocol.buffer",
                    "com.jackdb.pgjava.protocol.framing",
                    "com.jackdb.pgjava.protocol.message")));
        }
    }
}
