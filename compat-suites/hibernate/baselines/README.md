# Hibernate compat-suite baselines

One committed baseline per Hibernate ref, named `<ref>.json` (slashes and spaces
in the ref are replaced with `_`). A baseline is the regression-relevant
projection of a run's `report.json`: the set of currently-failing tests, the
curated known-incompatible set, and the testcase counts.

Baselines are generated, never hand-written. Create or refresh one with:

```bash
compat-suites/hibernate/run.sh <ref> --update-baseline
```

Without `--update-baseline` the run gates against the committed baseline and exits
nonzero on a regression (a new failure, or a test newly landing in the
known-incompatible set). An improvement never fails the gate -- it prints a nudge
to refresh the baseline so the win is locked in.

No baseline is committed yet: the first real run against a chosen ref produces it.
