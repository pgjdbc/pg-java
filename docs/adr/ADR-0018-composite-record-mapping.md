# ADR-0018: Composite type mapping to Java records

Status: Accepted; not yet implemented (tracked as N6.3 in docs/plans/overall.md).
No record-backed composite codec or `registerComposite`/`registerEnum` facade
exists today; composites decode to `PgComposite` (a positional `List`) and enums
to `String`, which is the default this ADR keeps rather than the mapping it adds.

## Context

User-defined composite (row) types are resolved per database from catalog
metadata and decoded by `UserTypeCodecs.CompositeCodec`, which parses the
`(f1,f2,...)` record text format field by field and returns a positional
`List<Object>`. The codec already captures the field names in order
(`CompositeCodec.fieldNames()`), and the JDBC layer wraps a decoded composite in
`PgStruct` (a `java.sql.Struct`). Enums decode to their label `String`.

For callers this is functional but low level: a composite comes back as an
untyped `List` indexed by position, so reading it means remembering field order
and casting each element. Java 21 records are an almost exact structural match for
a PostgreSQL composite (an ordered, named tuple of typed components), and the
field-name metadata needed to bind one is already on hand. Mapping composites to
records is the natural, modern-Java ergonomic win, and it fits the existing codec
SPI (ADR-0011) without new machinery on the wire.

## Decision

Offer opt-in mapping of composite types to Java `record`s (and enums to Java
`enum`s) layered over the existing per-database type resolution, without changing
the default `List` decode.

- A record-backed composite codec: given a `record` class whose components
  correspond to a composite's fields, decode a composite value directly into a
  record instance and encode a record back to the `(...)` text format. Mapping is
  by position by default (record component order to composite field order), with
  field names available from `CompositeCodec.fieldNames()` for validation and for
  an opt-in by-name mapping when order and names diverge.
- Each component is decoded through the element codec already resolved for that
  field's type (the same codecs the `List` path uses), so nested composites,
  arrays, domains, and scalars reuse existing behavior. A field count or type
  mismatch between the record and the resolved composite fails loudly at
  registration or first use rather than silently truncating.
- Registration ergonomics: a facade such as
  `registerComposite("schema.type_name", MyRecord.class)` resolves the type OID
  and field metadata via the existing `TypeCache`, builds the record codec, and
  registers it on the connection's `CodecRegistry` (per database, per ADR-0004).
  A parallel `registerEnum("mood", Mood.class)` maps enum labels to and from Java
  enum constants (today enums decode to `String`). Both compose with the existing
  `PgConnectionConfig.Builder.codec(...)` and `CoreConnection.registerCodec(...)`
  entry points.
- Defaults are unchanged. Absent an explicit record/enum registration, composites
  still decode to `List` and enums to `String`, so existing callers and the JDBC
  `PgStruct` path are unaffected. Mapping is a decode/encode override the caller
  opts into for specific types.
- Reflection is confined to record introspection at registration time (component
  types and canonical constructor), not per row; the resolved constructor and
  per-component codecs are cached with the codec. Records keep the mapper thin
  (canonical constructor, immutable components); general POJO/bean mapping is
  explicitly out of scope to avoid drifting into an ORM.
- Cache invalidation follows ADR-0011: a registered composite codec is dropped and
  re-resolved on DDL that changes the type (including `ALTER TYPE ... ADD
  ATTRIBUTE`, which keeps the OID but changes fields) and on `search_path`
  changes, via the same `TypeCache` invalidation path.

## Consequences

- Composite types can be read and written as typed Java records instead of
  positional `List`s, which reads naturally and leans on Java 21 records rather
  than index-and-cast.
- No new wire behavior: mapping reuses the existing text record format and the
  per-field codecs already resolved by the type cache; binary composite decoding
  remains out of scope (ADR-0011's conservative policy).
- The feature is additive and opt-in; default `List`/`String` decoding and the
  JDBC `PgStruct` surface are preserved for callers who do not register a mapping.
- Reflection cost is paid once per registered type, not per row, keeping the hot
  decode path allocation- and reflection-light.
