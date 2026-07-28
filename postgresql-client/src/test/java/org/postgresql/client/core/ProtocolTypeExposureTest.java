package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Locks down which {@code org.postgresql.client.protocol} types cross onto core's public surface
 * (N7.3). Core declares {@code requires transitive} on the protocol module, so every one of these is
 * a type a consumer must be able to name -- the layering is part of the published contract, not an
 * implementation detail.
 *
 * <p>The set is small and deliberate, and this test is what keeps it that way: adding a protocol
 * type to a public signature fails the build until someone decides it belongs in {@link #ALLOWED}.
 * That decision is the whole point. It is easy to widen this seam by accident (a codec helper here,
 * a convenience factory there) and impossible to narrow it after 1.0 ships.
 *
 * <p>Why the seam exists at all rather than being wrapped in core-owned types: the two extension
 * points that use it, the codec SPI and the authenticator SPI, exist precisely to let a caller read
 * and write wire bytes. Wrapping {@code ByteSlice}/{@code PgWriteBuffer} would put an indirection on
 * the hottest write path in the driver to buy a layering that the SPI's own purpose contradicts.
 * ADR-0020 records the decision; this test records its extent.
 */
class ProtocolTypeExposureTest {

    /** The unqualified-export packages of this module, matching {@code module-info}. */
    private static final List<String> EXPORTED_PACKAGES = List.of(
            "org.postgresql.client.core",
            "org.postgresql.client.core.auth",
            "org.postgresql.client.core.codec",
            "org.postgresql.client.core.transport");

    /**
     * Every protocol type reachable from a public or protected member of an exported public type,
     * each with the seam it belongs to. Adding an entry is an API decision; removing one is free.
     */
    private static final Set<String> ALLOWED = new TreeSet<>(List.of(
            // -- The codec SPI (Experimental). A codec decodes from and encodes into wire buffers. --
            "org.postgresql.client.protocol.buffer.ByteSlice",
            "org.postgresql.client.protocol.buffer.PgWriteBuffer",
            // -- The authenticator SPI (Experimental). An authenticator answers a server auth
            // request by sending frontend messages. --
            "org.postgresql.client.protocol.message.AuthenticationRequest",
            "org.postgresql.client.protocol.message.FrontendMessage",
            // -- Size limits build the decoder that enforces them. --
            "org.postgresql.client.protocol.ProtocolDecoder"));

    @Test
    void onlyTheAgreedProtocolTypesReachThePublicSurface() {
        Set<String> found = new TreeSet<>();
        List<String> where = new ArrayList<>();
        for (Class<?> type : exportedClasses()) {
            for (String protocolType : protocolTypesOf(type, where)) {
                found.add(protocolType);
            }
        }

        assertTrue(
                found.contains("org.postgresql.client.protocol.buffer.ByteSlice"),
                "the scan found nothing; "
                        + "the codec SPI is known to expose ByteSlice, so an empty result means it did not run");

        Set<String> unexpected = new TreeSet<>(found);
        unexpected.removeAll(ALLOWED);
        assertTrue(
                unexpected.isEmpty(),
                () -> "protocol types newly on core's public surface. Each one is a type "
                        + "every consumer must be able to name, and the seam cannot be narrowed after 1.0 -- so either keep "
                        + "it out of the signature, or add it to ALLOWED with the seam it belongs to:\n  "
                        + String.join("\n  ", unexpected) + "\n\nwhere:\n  "
                        + String.join(
                                "\n  ",
                                where.stream()
                                        .filter(w -> unexpected.stream().anyMatch(w::contains))
                                        .toList()));
    }

    /** An allowed entry that no longer appears is stale, and a stale allowance hides the next one. */
    @Test
    void theAllowedListHasNoDeadEntries() {
        Set<String> found = new TreeSet<>();
        List<String> where = new ArrayList<>();
        for (Class<?> type : exportedClasses()) {
            found.addAll(protocolTypesOf(type, where));
        }
        Set<String> dead = new TreeSet<>(ALLOWED);
        dead.removeAll(found);
        assertEquals(Set.of(), dead, "ALLOWED lists protocol types that no longer reach the public surface");
    }

    /**
     * The protocol types named by {@code type}'s public and protected members: parameter, return and
     * field types, generic arguments included, plus its supertypes. Anything a consumer can see.
     */
    private static Set<String> protocolTypesOf(Class<?> type, List<String> where) {
        Set<String> names = new LinkedHashSet<>();
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            if (visible(c.getModifiers())) {
                collect(c.getGenericParameterTypes(), names, where, type, c.getName());
            }
        }
        for (Method m : type.getDeclaredMethods()) {
            if (visible(m.getModifiers()) && !m.isSynthetic()) {
                collect(m.getGenericParameterTypes(), names, where, type, m.getName());
                collect(new Type[] {m.getGenericReturnType()}, names, where, type, m.getName());
            }
        }
        for (Field f : type.getDeclaredFields()) {
            if (visible(f.getModifiers()) && !f.isSynthetic()) {
                collect(new Type[] {f.getGenericType()}, names, where, type, f.getName());
            }
        }
        collect(type.getGenericInterfaces(), names, where, type, "(implements)");
        Type superclass = type.getGenericSuperclass();
        if (superclass != null) {
            collect(new Type[] {superclass}, names, where, type, "(extends)");
        }
        return names;
    }

    /** Public and protected are both surface: protected is reachable by any consumer that subclasses. */
    private static boolean visible(int modifiers) {
        return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
    }

    private static void collect(Type[] types, Set<String> into, List<String> where, Class<?> owner, String member) {
        for (Type t : types) {
            for (String name : typeNames(t)) {
                if (name.startsWith("org.postgresql.client.protocol.")) {
                    into.add(name);
                    where.add(owner.getName() + "#" + member + " -> " + name);
                }
            }
        }
    }

    /** Flattens a type to the class names it mentions, unwrapping arrays and generic arguments. */
    private static Set<String> typeNames(Type type) {
        Set<String> names = new LinkedHashSet<>();
        if (type instanceof Class<?> c) {
            Class<?> element = c;
            while (element.isArray()) {
                element = element.getComponentType();
            }
            if (!element.isPrimitive()) {
                names.add(element.getName());
            }
        } else if (type instanceof java.lang.reflect.ParameterizedType p) {
            names.addAll(typeNames(p.getRawType()));
            for (Type arg : p.getActualTypeArguments()) {
                names.addAll(typeNames(arg));
            }
        } else if (type instanceof java.lang.reflect.GenericArrayType g) {
            names.addAll(typeNames(g.getGenericComponentType()));
        } else if (type instanceof java.lang.reflect.WildcardType w) {
            for (Type bound : w.getUpperBounds()) {
                names.addAll(typeNames(bound));
            }
            for (Type bound : w.getLowerBounds()) {
                names.addAll(typeNames(bound));
            }
        } else if (type instanceof java.lang.reflect.TypeVariable<?> v) {
            for (Type bound : v.getBounds()) {
                names.addAll(typeNames(bound));
            }
        }
        return names;
    }

    private static List<Class<?>> exportedClasses() {
        List<Class<?>> classes = new ArrayList<>();
        Path classesDir = reactorRoot().resolve("postgresql-client/target/classes");
        for (String pkg : EXPORTED_PACKAGES) {
            Path dir = classesDir.resolve(pkg.replace('.', '/'));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                files.filter(f -> f.toString().endsWith(".class"))
                        .map(f -> f.getFileName().toString())
                        .map(f -> f.substring(0, f.length() - ".class".length()))
                        .filter(simple -> !simple.equals("package-info"))
                        .map(simple -> loadClass(pkg + "." + simple))
                        .filter(c -> c != null && visible(c.getModifiers()))
                        .forEach(classes::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return classes;
    }

    private static Class<?> loadClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    /** The reactor root, whether the test runs from the module directory or the top. */
    private static Path reactorRoot() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("postgresql-client")) ? here : here.getParent();
    }
}
