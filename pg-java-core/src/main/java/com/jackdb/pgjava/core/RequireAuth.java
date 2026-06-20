package com.jackdb.pgjava.core;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The {@code require_auth} policy (ADR-0009): a list of authentication methods the server is
 * required to use, or (when every entry is negated with {@code !}) a list it must not use.
 *
 * <p>Mirrors libpq: {@code require_auth=scram-sha-256,md5} permits only those methods;
 * {@code require_auth=!password,!md5} forbids them and permits everything else. Mixing
 * negated and non-negated entries is rejected. {@code none} matches a trust connection where
 * the server requests no credentials.
 */
public final class RequireAuth {

    private static final Set<String> KNOWN =
            Set.of("none", "password", "md5", "scram-sha-256", "gss", "sspi");

    private final Set<String> tokens;
    private final boolean negated;

    private RequireAuth(Set<String> tokens, boolean negated) {
        this.tokens = tokens;
        this.negated = negated;
    }

    /** Whether {@code method} is permitted under this policy. */
    public boolean allows(AuthMethod method) {
        boolean listed = tokens.contains(method.token());
        return negated != listed; // negated: allowed iff NOT listed; otherwise allowed iff listed
    }

    /** Parses a comma-separated {@code require_auth} value. */
    public static RequireAuth fromString(String value) {
        if (value == null || value.isBlank()) {
            throw new PgConfigurationException("require_auth is empty");
        }
        Set<String> tokens = new LinkedHashSet<>();
        Boolean negated = null;
        for (String raw : value.split(",", -1)) {
            String entry = raw.trim().toLowerCase(Locale.ROOT);
            if (entry.isEmpty()) {
                continue;
            }
            boolean entryNegated = entry.startsWith("!");
            String token = entryNegated ? entry.substring(1) : entry;
            if (!KNOWN.contains(token)) {
                throw new PgConfigurationException("invalid require_auth method: " + token);
            }
            if (negated == null) {
                negated = entryNegated;
            } else if (negated != entryNegated) {
                throw new PgConfigurationException(
                        "require_auth cannot mix negated and non-negated methods: " + value);
            }
            tokens.add(token);
        }
        if (negated == null) {
            throw new PgConfigurationException("require_auth lists no methods: " + value);
        }
        return new RequireAuth(Set.copyOf(tokens), negated);
    }

    @Override
    public String toString() {
        return "RequireAuth{" + (negated ? "forbid" : "allow") + "=" + tokens + "}";
    }
}
