package org.postgresql.core;

/**
 * A machine-comparable server version, re-implemented for source/binary compatibility with
 * {@code org.postgresql.core.Version}. It is the return type of {@link ServerVersion#from(String)}
 * and the parameter type of several pgjdbc test helpers, so client and test code that references it
 * compiles and runs unchanged.
 */
public interface Version {

    /**
     * Get a machine-readable version number.
     *
     * @return the version in numeric XXYYZZ form, e.g. 90401 for 9.4.1
     */
    int getVersionNum();

    int getMajorVersionNumber();
}
