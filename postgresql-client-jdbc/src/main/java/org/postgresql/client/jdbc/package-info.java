/**
 * The pg-java JDBC adapter: {@code java.sql.*} implemented on top of {@code postgresql-client}
 * (ADR-0002, ADR-0006). JDBC types never leak below this module; this layer is a thin adapter
 * over the native API, including the SQL rewrite/parse layer for {@code ?} placeholders and JDBC
 * escape syntax.
 */
package org.postgresql.client.jdbc;
