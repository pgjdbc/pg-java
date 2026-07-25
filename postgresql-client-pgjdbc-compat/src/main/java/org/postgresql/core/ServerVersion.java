package org.postgresql.core;

/**
 * Enumeration of PostgreSQL server versions, re-implemented for source/binary compatibility with
 * {@code org.postgresql.core.ServerVersion}. Application and test-suite code references these
 * constants (for example {@code ServerVersion.v9_5}) and {@link #from(String)} directly; this enum
 * mirrors the pgjdbc constant identifiers and the {@code XXYYZZ} version-number encoding so that
 * code compiles and runs unchanged.
 */
public enum ServerVersion implements Version {
    INVALID("0.0.0"),
    v8_2("8.2.0"),
    v8_3("8.3.0"),
    v8_4("8.4.0"),
    v9_0("9.0.0"),
    v9_1("9.1.0"),
    v9_2("9.2.0"),
    v9_3("9.3.0"),
    v9_4("9.4.0"),
    v9_5("9.5.0"),
    v9_6("9.6.0"),
    v10("10"),
    v11("11"),
    v12("12"),
    v13("13"),
    v14("14"),
    v15("15"),
    v16("16"),
    v17("17"),
    v18("18"),
    v19("19"),
    v20("20");

    private final int version;

    ServerVersion(String version) {
        this.version = parseServerVersionStr(version);
    }

    /**
     * Get a machine-readable version number.
     *
     * @return the version in numeric XXYYZZ form, e.g. 90401 for 9.4.1
     */
    @Override
    public int getVersionNum() {
        return version;
    }

    @Override
    public int getMajorVersionNumber() {
        return version / 10000;
    }

    /**
     * Parse a server version string into a {@link Version} whose {@link Version#getVersionNum()}
     * yields the {@code XXYYZZ} numeric form. If the string cannot be parsed, the version number is
     * {@code 0}.
     *
     * @param version a version string such as {@code "9.4.1"}, {@code "16.2"}, or a pre-parsed
     *     numeric form such as {@code "90401"}
     * @return a {@link Version} representing the parsed version
     */
    public static Version from(String version) {
        final int versionNum = parseServerVersionStr(version);
        return new Version() {
            @Override
            public int getVersionNum() {
                return versionNum;
            }

            @Override
            public int getMajorVersionNumber() {
                return versionNum / 10000;
            }

            @Override
            public boolean equals(Object obj) {
                return obj instanceof Version && versionNum == ((Version) obj).getVersionNum();
            }

            @Override
            public int hashCode() {
                return versionNum;
            }

            @Override
            public String toString() {
                return Integer.toString(versionNum);
            }
        };
    }

    /**
     * Parse a server version string into the {@code XXYYZZ} numeric form pgjdbc uses.
     *
     * <p>Returns 0 if the version cannot be parsed. Only the leading dot-separated integer parts are
     * read (up to three); anything after them is ignored, so decorated strings like
     * {@code "16.2 (Debian ...)"} parse as {@code 160002}. A single value >= 10000 is treated as a
     * pre-parsed number and returned verbatim, but only if it is the entire string. A part beyond
     * the documented range throws {@link NumberFormatException}, matching pgjdbc.
     */
    static int parseServerVersionStr(String serverVersion) {
        if (serverVersion == null) {
            return 0;
        }

        int[] parts = new int[3];
        int n = 0;
        int i = 0;
        final int len = serverVersion.length();
        while (n < 3 && i < len) {
            int start = i;
            while (i < len && Character.isDigit(serverVersion.charAt(i))) {
                i++;
            }
            if (i == start) {
                break;
            }
            parts[n++] = Integer.parseInt(serverVersion.substring(start, i));
            if (i >= len || serverVersion.charAt(i) != '.') {
                break;
            }
            i++;
        }

        if (n == 0) {
            return 0;
        }

        if (parts[0] >= 10000) {
            // A pre-parsed value such as 90401; valid only when it is the whole string.
            if (i == len && n == 1) {
                return parts[0];
            }
            throw new NumberFormatException(
                    "First major-version part equal to or greater than 10000 in invalid version string: "
                            + serverVersion);
        }

        if (n >= 3) {
            if (parts[1] > 99) {
                throw new NumberFormatException(
                        "Unsupported second part of major version > 99 in invalid version string: " + serverVersion);
            }
            if (parts[2] > 99) {
                throw new NumberFormatException(
                        "Unsupported second part of minor version > 99 in invalid version string: " + serverVersion);
            }
            return (parts[0] * 100 + parts[1]) * 100 + parts[2];
        }
        if (n == 2) {
            if (parts[0] >= 10) {
                return parts[0] * 100 * 100 + parts[1];
            }
            if (parts[1] > 99) {
                throw new NumberFormatException(
                        "Unsupported second part of major version > 99 in invalid version string: " + serverVersion);
            }
            return (parts[0] * 100 + parts[1]) * 100;
        }
        // n == 1
        if (parts[0] >= 10) {
            return parts[0] * 100 * 100;
        }
        return 0;
    }
}
