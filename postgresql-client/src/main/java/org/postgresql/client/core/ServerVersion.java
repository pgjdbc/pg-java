package org.postgresql.client.core;

/**
 * A parsed PostgreSQL server version, used for capability gating (ADR-0004).
 *
 * <p>Only the major version drives capabilities (all gated features are PG10+). The
 * value is taken from {@code server_version_num} when available (the reliable source)
 * or parsed from the {@code server_version} string.
 *
 * @param major the major version (for example 18, 16, or 9 for pre-10 servers)
 * @param minor the minor version component
 */
public record ServerVersion(int major, int minor) {

    /** Builds a version from {@code server_version_num} (for example 180000, 140005). */
    public static ServerVersion fromVersionNum(int versionNum) {
        if (versionNum >= 100000) {
            // PG10+: MMmmmm, e.g. 180000 -> 18.0, 140005 -> 14.5
            return new ServerVersion(versionNum / 10000, versionNum % 10000);
        }
        // Pre-10: MMmmpp, e.g. 90605 -> 9.6 (patch ignored for capability purposes).
        return new ServerVersion(versionNum / 10000, (versionNum / 100) % 100);
    }

    /** Parses the leading numeric components of a {@code server_version} string. */
    public static ServerVersion parse(String serverVersion) {
        if (serverVersion == null || serverVersion.isBlank()) {
            throw new PgConfigurationException("empty server_version");
        }
        // Keep the leading digit/dot run (e.g. "18.0", "9.6.5"), dropping any suffix
        // such as " (Debian ...)".
        String numeric = serverVersion.trim().split("[^0-9.]", 2)[0];
        String[] parts = numeric.split("\\.");
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return new ServerVersion(major, minor);
        } catch (NumberFormatException e) {
            throw new PgConfigurationException("unparseable server_version: " + serverVersion, e);
        }
    }

    /** Whether this server's major version is at least {@code requiredMajor}. */
    public boolean atLeastMajor(int requiredMajor) {
        return major >= requiredMajor;
    }

    /** Whether this version is at least {@code major.minor}; the minor only matters pre-10. */
    public boolean atLeast(int requiredMajor, int requiredMinor) {
        return major > requiredMajor || (major == requiredMajor && minor >= requiredMinor);
    }
}
