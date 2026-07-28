# Reviews

Findings from audits and reviews of this repository, kept as dated records. A
review here is a snapshot: its line numbers drift, and the code is always the
source of truth. What each one is worth is its reasoning, not its citations.

| document | what it is |
| --- | --- |
| [repo-audit-2026-07.md](repo-audit-2026-07.md) | Security, documentation and architecture/performance audit (2026-07). Findings are marked DONE / DEFERRED / REJECTED as they are worked, with the commit that did it. |
| [api-review-simple-path.md](api-review-simple-path.md), [api-review-extended-path.md](api-review-extended-path.md) | Walkthroughs of the two query paths as a public API. |
| [security-default-decisions-2026-07.md](security-default-decisions-2026-07.md) | The four findings from the 2026-07 audit that are product decisions rather than fixes (the default `sslmode`, `PG*` environment trust, revocation checking, `.pgpass`), with what each option costs. All four are decided and implemented; closed. |
| [cleanup-001.md](cleanup-001.md) | Quality-only review of the main sources (2026-07-13). Pre-dates ADR-0022, so it names the old modules and packages; that is the correct name for a dated measurement. |

## Citation tags in the source

Code comments cite the review that produced them, so a reader can find the
reasoning rather than re-deriving it. Tags in current use:

| tag | refers to |
| --- | --- |
| `cleanup-001 Cn` | an item in [cleanup-001.md](cleanup-001.md). |
| `ADR-nnnn`, `Nn.m` / `Cn.m` / `Pn` | an ADR in `docs/adr/`, or a plan item in `docs/plans/overall.md`. |
| `analysis-004`, `analysis-005`, `analysis-006`, `analysis-011`, `analysis-013`, `misc-improvements`, `finding-2026-07-15` | **working notes that were not retained.** They were per-area review passes done in a scratch directory that is gitignored and no longer present. The finding IDs inside them (`F1`, `F18`, ...) appear alongside, e.g. "analysis-004 F7". |
| `A7-Fn`, `A9-Fn`, `A12-Mn` | findings from the same unretained passes, in their own numbering (`A7` = analysis-007, and so on). |

The unretained tags are kept in the source deliberately. Each one sits next to a
comment that already states the reasoning in full -- the tag is provenance, not
the explanation -- so removing them would cost the reader nothing and gain
nothing, while leaving them lets a future audit see that a line was written
against a specific finding rather than by accident. New comments should cite an
ADR, a plan item, or a document in this directory, all of which resolve.
