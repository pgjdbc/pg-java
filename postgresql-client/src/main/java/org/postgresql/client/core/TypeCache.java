package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.UserTypeCodecs;

/**
 * A per-connection, per-database cache that resolves user-defined type OIDs (enums, domains,
 * composites) to codecs by querying the catalog (C10.9, ADR-0004: user OIDs are per database and
 * never cached globally).
 *
 * <p>Resolution runs catalog queries, so it requires the connection to be idle; it is therefore an
 * explicit step (not performed mid-stream while rows are being decoded). Once an OID is resolved its
 * codec is registered on the connection's registry and reused for subsequent queries.
 *
 * <p>{@link #clear()} invalidates the cache so the registered user codecs are removed and re-resolved
 * on next use. It runs on {@link CoreConnection#reset()}, on a DISCARD, and before a same-connection
 * DROP/ALTER of a TYPE or DOMAIN (A7-F4) -- the case that matters is {@code ALTER TYPE ... ADD
 * ATTRIBUTE}, which keeps the OID but changes a composite's fields, leaving a cached codec stale.
 * DDL on another connection is not observed here: a drop-and-recreate yields a new OID (so the stale
 * entry is simply never queried again), and the residual same-OID alter on another session is cleared
 * only by {@code reset()} or an explicit {@link CoreConnection#invalidateTypes()}.
 */
final class TypeCache {

    private final CoreConnection connection;
    private final CodecRegistry registry;
    private final Set<Integer> attempted = new HashSet<>();
    private final Set<Integer> registered = new HashSet<>();
    private final Map<String, Integer> compositeOidByName = new HashMap<>();
    private final Map<String, Integer> compositeArrayOidByName = new HashMap<>();

    /** Far deeper than any real chain of domains, arrays and composites. */
    static final int MAX_DEPTH = 64;

    private int depth;

    TypeCache(CoreConnection connection, CodecRegistry registry) {
        this.connection = connection;
        this.registry = registry;
    }

    /** Resolves the codec for {@code oid}, querying the catalog and registering it on first use. */
    @Nullable
    Codec<?> resolve(int oid) {
        if (registry.hasOid(oid)) {
            return registry.forOid(oid);
        }
        if (attempted.add(oid)) {
            // Each domain base, array element or composite field recurses through here, and the chain
            // comes from the server's catalog answers: an endless one would otherwise overflow the
            // stack after a thousand-odd round trips.
            if (depth >= MAX_DEPTH) {
                throw new PgException("type " + Integer.toUnsignedString(oid) + " is nested more than " + MAX_DEPTH
                        + " levels deep in the catalog");
            }
            depth++;
            try {
                queryAndRegister(oid);
            } finally {
                depth--;
            }
        }
        return registry.forOid(oid);
    }

    /**
     * Resolves a composite (row) type by name to its codec for a bind parameter, querying the catalog
     * on first use and caching the name-to-OID mapping (C10.9). Returns {@code null} when the name does
     * not resolve to a composite type, so the encoder falls back to the record literal under the
     * unspecified OID (server type inference). The lookup uses {@code to_regtype}, which returns NULL
     * for an unknown name rather than raising (a name that does not parse is never sent; see
     * {@link #lookupOid}), so it cannot abort a caller's transaction; on servers without it (before 9.4)
     * the fallback still binds a composite that has column or cast context.
     */
    @Nullable
    Codec<?> resolveComposite(String typeName) {
        Integer oid = compositeOidByName.get(typeName);
        if (oid == null) {
            oid = lookupOid(typeName);
            if (oid == 0) {
                return null; // unknown name: leave the literal/inference fallback in place
            }
            compositeOidByName.put(typeName, oid);
        }
        Codec<?> codec = resolve(oid);
        return UserTypeCodecs.isComposite(codec) ? codec : null;
    }

    /** The already-resolved composite codec for {@code typeName}, or {@code null} if not yet cached. */
    @Nullable
    Codec<?> peekComposite(String typeName) {
        Integer oid = compositeOidByName.get(typeName);
        if (oid == null || !registry.hasOid(oid)) {
            return null;
        }
        Codec<?> codec = registry.forOid(oid);
        return UserTypeCodecs.isComposite(codec) ? codec : null;
    }

    /**
     * Resolves the array type over the composite (row) type named {@code typeName} to its codec, for
     * a bound {@code List} of composites (C10.9): the element resolves via
     * {@link #resolveComposite}, the array OID comes from {@code pg_type.typarray}, and resolving
     * that OID registers an array codec over the composite element codec. Returns {@code null} when
     * the name does not resolve to a composite or its array type cannot be resolved, so the encoder
     * falls back to the literal/inference path.
     */
    @Nullable
    Codec<?> resolveCompositeArray(String typeName) {
        Codec<?> element = resolveComposite(typeName);
        if (element == null) {
            return null;
        }
        Integer arrayOid = compositeArrayOidByName.get(typeName);
        if (arrayOid == null) {
            arrayOid = lookupArrayOid(element.primaryOid());
            if (arrayOid == 0) {
                return null;
            }
            compositeArrayOidByName.put(typeName, arrayOid);
        }
        Codec<?> codec = resolve(arrayOid);
        return UserTypeCodecs.isArray(codec) ? codec : null;
    }

    /** The already-resolved composite-array codec for {@code typeName}, or {@code null} if not cached. */
    @Nullable
    Codec<?> peekCompositeArray(String typeName) {
        Integer arrayOid = compositeArrayOidByName.get(typeName);
        if (arrayOid == null || !registry.hasOid(arrayOid)) {
            return null;
        }
        Codec<?> codec = registry.forOid(arrayOid);
        return UserTypeCodecs.isArray(codec) ? codec : null;
    }

    /** Drops all cache-registered user codecs so they are re-resolved (DDL/search_path invalidation). */
    void clear() {
        registered.forEach(registry::remove);
        registered.clear();
        attempted.clear();
        compositeOidByName.clear();
        compositeArrayOidByName.clear();
    }

    /** The OID of {@code pg_type.typarray} for an element OID, or 0 when it has no array type. */
    private int lookupArrayOid(int elementOid) {
        // These queries qualify operators and functions: pg_catalog has no exact oid = int4, and the
        // backend takes an exact match from any search_path schema over a pg_catalog one that casts.
        String[] row = queryRow(
                "SELECT typarray FROM pg_catalog.pg_type WHERE oid OPERATOR(pg_catalog.=) "
                        + Integer.toUnsignedString(elementOid),
                1);
        if (row == null || row[0] == null) {
            return 0;
        }
        return parseOid(row[0]);
    }

    /** Resolves a (possibly schema-qualified) type name to its OID, or 0 when it does not exist. */
    private int lookupOid(String typeName) {
        // to_regtype returns NULL for a name that does not exist but, before PostgreSQL 16, raises a
        // syntax error for one that does not parse, and that error aborts the caller's transaction.
        // A composite type is always named by a plain (possibly qualified, possibly quoted) name, so
        // anything else cannot resolve here and is not worth the round trip or the risk.
        if (!isQualifiedName(typeName)) {
            return 0;
        }
        // An E'' literal escapes the same way whatever standard_conforming_strings says: a plain ''
        // literal with only the quotes doubled let a type name ending in a backslash break out
        // once the session turned the setting off. Not bound as a parameter because this also
        // runs in SIMPLE query mode, which has none.
        String literal = "E'" + typeName.replace("\\", "\\\\").replace("'", "''") + "'";
        String[] row = queryRow("SELECT pg_catalog.to_regtype(" + literal + ")::oid", 1);
        if (row == null || row[0] == null) {
            return 0;
        }
        return parseOid(row[0]);
    }

    /**
     * Whether {@code name} is one to three dot-separated identifiers, each either unquoted (a letter,
     * underscore or non-ASCII character, then those, digits or {@code $}) or double-quoted with
     * {@code ""} as the escaped quote -- the forms {@code oid::regtype::text} produces for a composite.
     */
    static boolean isQualifiedName(String name) {
        int parts = 0;
        int i = 0;
        int n = name.length();
        while (true) {
            if (i >= n) {
                return false;
            }
            if (name.charAt(i) == '"') {
                int j = i + 1;
                while (true) {
                    if (j >= n) {
                        return false;
                    }
                    if (name.charAt(j) == '"') {
                        if (j + 1 < n && name.charAt(j + 1) == '"') {
                            j += 2;
                            continue;
                        }
                        break;
                    }
                    j++;
                }
                if (j == i + 1) {
                    return false; // "" is not an identifier
                }
                i = j + 1;
            } else {
                char first = name.charAt(i);
                if (!(Character.isLetter(first) || first == '_' || first >= 0x80)) {
                    return false;
                }
                i++;
                while (i < n) {
                    char c = name.charAt(i);
                    if (!(Character.isLetterOrDigit(c) || c == '_' || c == '$' || c >= 0x80)) {
                        break;
                    }
                    i++;
                }
            }
            parts++;
            if (i == n) {
                return parts <= 3;
            }
            if (name.charAt(i) != '.') {
                return false;
            }
            i++;
        }
    }

    private void queryAndRegister(int oid) {
        // oid::regtype::text is the search_path-aware type name (qualified/quoted only when needed),
        // so a decoded composite's name round-trips through the to_regtype bind lookup.
        String[] type = queryRow(
                "SELECT typtype, typbasetype, typrelid, typelem, typcategory, oid::regtype::text"
                        + " FROM pg_catalog.pg_type WHERE oid OPERATOR(pg_catalog.=) " + Integer.toUnsignedString(oid),
                6);
        if (type == null) {
            return; // unknown OID: leave the text/raw fallback in place
        }
        // An array of a user-defined element type (typcategory 'A') is a base type ('b'), so it must be
        // handled before the typtype switch: resolve the element codec and register an array codec over
        // it so enum[]/composite[]/domain[] decode instead of falling back to the raw literal (C10.8).
        if ("A".equals(type[4])) {
            registerArray(oid, parseOid(requireColumn(type[3], "typelem")));
            return;
        }
        switch (requireColumn(type[0], "typtype")) {
            case "e" -> register(oid, UserTypeCodecs.enumCodec(oid, requireColumn(type[5], "typname")));
            case "d" -> {
                int baseOid = parseOid(requireColumn(type[1], "typbasetype"));
                Codec<?> base = resolve(baseOid);
                // A domain decodes through its base type's codec, so it is only registrable when
                // the base resolved; otherwise leave the text/raw fallback in place, exactly as
                // registerArray does for an element it cannot resolve.
                if (base != null) {
                    register(oid, UserTypeCodecs.domainCodec(oid, requireColumn(type[5], "typname"), base));
                }
            }
            case "c" ->
                registerComposite(oid, requireColumn(type[5], "typname"), parseOid(requireColumn(type[2], "typrelid")));
            default -> {
                // a plain base type with no specific codec keeps the text/raw fallback
            }
        }
    }

    /** Registers an array codec over the resolved element codec; no-op if the element has no codec. */
    private void registerArray(int oid, int elementOid) {
        if (elementOid == 0) {
            return;
        }
        Codec<?> element = resolve(elementOid);
        if (element != null) {
            register(oid, UserTypeCodecs.arrayCodec(oid, element));
        }
    }

    private void registerComposite(int oid, String typeName, int relationOid) {
        List<String> names = new ArrayList<>();
        List<Integer> fieldOids = new ArrayList<>();
        try (PgResultStream rs = connection.execute(
                "SELECT attname, atttypid FROM pg_catalog.pg_attribute WHERE attrelid OPERATOR(pg_catalog.=) "
                        + Integer.toUnsignedString(relationOid)
                        + " AND attnum > 0 AND NOT attisdropped ORDER BY attnum")) {
            while (rs.next()) {
                Row row = rs.currentRow();
                names.add(requireColumn(row.getString(1), "pg_attribute.attname"));
                fieldOids.add(parseOid(requireColumn(row.getString(2), "pg_attribute.atttypid")));
            }
        }
        // Field codecs resolve only after the attribute stream closes: a user-defined field type
        // (e.g. a nested composite) needs its own catalog query, which requires the connection idle.
        List<Codec<?>> codecs = new ArrayList<>(fieldOids.size());
        for (int fieldOid : fieldOids) {
            codecs.add(resolve(fieldOid));
        }
        register(oid, UserTypeCodecs.compositeCodec(oid, typeName, names, codecs));
    }

    private void register(int oid, Codec<?> codec) {
        registry.register(codec);
        registered.add(oid);
    }

    /** Runs a single-row query and returns the first {@code columns} string values, or null if empty. */
    private String @Nullable [] queryRow(String sql, int columns) {
        try (PgResultStream rs = connection.execute(sql)) {
            if (!rs.next()) {
                return null;
            }
            Row row = rs.currentRow();
            String[] values = new String[columns];
            for (int c = 0; c < columns; c++) {
                values[c] = row.getString(c + 1);
            }
            return values;
        }
    }

    /** A catalog column declared NOT NULL; a null means the server answered something impossible. */
    private static String requireColumn(@Nullable String value, String column) {
        if (value == null) {
            throw new PgException(column + " was null in the catalog");
        }
        return value;
    }

    private static int parseOid(String text) {
        try {
            return (int) Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            throw new PgException("malformed OID in the catalog: " + text, e);
        }
    }
}
