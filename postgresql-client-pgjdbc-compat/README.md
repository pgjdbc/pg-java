# postgresql-client-pgjdbc-compat

An `org.postgresql.*` source-compatibility layer on top of
`postgresql-client-jdbc`: code written against pgjdbc (the PostgreSQL JDBC
Driver) compiles and runs against this driver by swapping the jar. It is a
migration aid, not yet a certified drop-in; the measured parity is the pgjdbc
suite baseline in `compat-suites/pgjdbc/`.

## Relationship to pgjdbc

The public types in this module deliberately mirror pgjdbc's public API --
the same fully-qualified names and member signatures, and in a few files
documentation text, message strings, and data tables -- because that is what
source compatibility means. The implementations delegate to pg-java. pgjdbc
(https://github.com/pgjdbc/pgjdbc) is distributed under the BSD 2-Clause
License and, like this project, is copyright the PostgreSQL Global Development
Group.

The driver identity strings pgjdbc tooling keys on ("PostgreSQL JDBC Driver",
"PgJDBC") are reported deliberately for compatibility (dialect autodetection
and the like).

Everything else about the module -- scope, rings of compatibility, and status
-- is in `docs/plans/pgjdbc-wrapper.md` and the root `README.md`.
