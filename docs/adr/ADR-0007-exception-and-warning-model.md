# ADR-0007: Exception and warning model

Status: Accepted

## Context

Database operations are failure-heavy. Checked exceptions everywhere would be
hostile to the native API's ergonomics, but callers still need to branch on error
classes without string-matching messages. TLS and auth code need the exception
types before the executor exists.

## Decision

An unchecked, typed exception hierarchy rooted at `PgException`, with a separate
non-fatal warning/notice channel.

- Unchecked is a deliberate product choice, not just convenience. The cost is that
  callers must opt into catching; the typed hierarchy makes that practical:

  ```java
  try (PgResultStream rs = conn.execute(sql, params)) {
      while (rs.next()) { ... }
  } catch (PgIntegrityConstraintException e) {   // SQLSTATE class 23
      ...
  } catch (PgConnectionException e) {            // connection lost / refused
      ...
  }
  ```

- `PgException` (unchecked) is the root, carrying full PostgreSQL error fields;
  subtypes are derived from the SQLSTATE class (connection, integrity-constraint,
  syntax, transaction-rollback/serialization, insufficient-resources, etc.) so
  callers branch without string matching. Connection/config/TLS/auth failures get
  dedicated subtypes. Defined early because TLS/auth need it before the executor.
- Notices and `SQLWarning`-equivalents are a separate non-fatal channel delivered
  via the event SPI / accessible on the connection; they never throw.
- The JDBC layer maps `PgException` to the appropriate `SQLException` subtype.

## Consequences

- Ergonomic native API; callers catch only what they care about.
- Full PostgreSQL error fidelity is preserved on every exception.
- A clean mapping to `SQLException` subtypes exists for the JDBC layer.
- Warnings never interrupt control flow.
