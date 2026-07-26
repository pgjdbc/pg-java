# ADR-0017: JSON value type and binding

Status: Accepted; not yet implemented (tracked as N6.6 in docs/plans/overall.md).
No `PgJson` type or codec exists in the code today; json/jsonb still decode to
raw `String` as described in the Context below.

## Context

json and jsonb are exposed as their raw server text: a `StringPassthroughCodec`
decodes both to `String` and encodes them back verbatim (`MiscCodecs`), and the
codec header (`MiscCodecs.java`) explicitly defers a JSON-binding module as "an
open question, not core". This leaves two sharp edges for users.

- A decoded json value is indistinguishable from a `varchar`: `getObject` and
  `getString` return the same `String`, and JDBC metadata reports the column as
  `Types.VARCHAR` (`JdbcTypes`). Callers cannot tell json apart from text without
  inspecting the column type name out of band.
- Binding is lossy on type. A `String` parameter is bound as `varchar` by default
  (`ParameterTyping.stringParameterOid`), so writing json relies on PostgreSQL's
  implicit `varchar` -> json assignment cast. That cast does not fire everywhere
  (for example in a polymorphic argument position, a `jsonb ? text` operator, or
  `INSERT ... VALUES ($1)` into a json column via a function), forcing callers to
  hand-write `$1::jsonb` in SQL. The built-in json codec cannot fix this on its
  own: its `javaType()` is `String`, and the registry is first-wins by Java type
  (`CodecRegistry.register`), so a bound `String` can never resolve to the json
  OID without displacing the `varchar` mapping.

The codec SPI (ADR-0011) is the right extension point; what is missing is a Java
type that carries "this is json" through bind and decode without pulling an
external JSON library into core (ADR-0002).

## Decision

Introduce a small, dependency-free json marker type in `postgresql-client` and a codec
for it, so json/jsonb values are distinguishable and bind with the correct OID
without a SQL cast. Keep the raw-text behavior as the default so nothing existing
breaks.

- A `PgJson` value type wrapping the raw json text as a `String`, with
  `PgJson.of(String)` and an accessor for the text. It is deliberately opaque: it
  does not parse, validate, or canonicalize, so core stays free of a JSON parser.
- A `PgJsonCodec` whose `javaType()` is `PgJson` and whose `oids()` are
  `{JSONB, JSON}` (jsonb primary, so a bound `PgJson` declares the jsonb OID and
  needs no `::jsonb` cast). It decodes to `PgJson` and encodes the wrapped text.
  It stays text-format only, consistent with the conservative binary policy of
  ADR-0011 (jsonb binary send is a versioned format).
- Registration is opt-in and does not change defaults. The `String`-returning
  `StringPassthroughCodec` remains registered for the json/jsonb OIDs, so existing
  `getString`/`getObject` callers are unaffected. The `PgJson` codec is resolved
  by Java type for the bind path (a bound `PgJson` -> json/jsonb) and offered as a
  registerable decode override for callers who want json columns to decode to
  `PgJson`.
- Convenience accessors: `Row.getJson(col)` returns the value as `PgJson`
  regardless of which codec decoded the column, so callers can signal intent
  without swapping the default decode mapping. The JDBC layer continues to report
  json/jsonb as `Types.VARCHAR` with type name `json`/`jsonb`; `getObject` on the
  native path may return `PgJson` when the override is registered.
- A richer object binding (a `JsonNode`/POJO codec over Jackson or Gson) is out of
  scope here and lives in a separate optional module, so core keeps no JSON-library
  dependency. `PgJson` is the seam that module builds on.

## Consequences

- json/jsonb values become distinguishable from `varchar` at the Java type level,
  and writing json no longer needs a hand-written `::jsonb` cast.
- Core gains no new dependency; `PgJson` is a thin text wrapper and the codec is
  text-only.
- Default behavior is unchanged: json still decodes to `String` unless a caller
  registers the `PgJson` decode override or calls `getJson`, so this is additive
  and backward compatible.
- A future JSON-library binding (ADR to follow) plugs into the same codec SPI and
  can reuse `PgJson` as its raw-text carrier rather than inventing another.
