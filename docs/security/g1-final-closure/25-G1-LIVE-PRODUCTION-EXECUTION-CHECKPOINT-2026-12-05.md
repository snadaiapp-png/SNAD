# G1 execution checkpoint — live read-only DB evidence (2026-12-05)

**Source HEAD verified:** `main@599cf8b97968efa0c278754f0d820095ae09cdee`.  
**Post-Merge:** [run 47363367225](https://github.com/snadaiapp-png/SNAD/actions/runs/47363367225) completed SUCCESS, jobs A–F all SUCCESS.  
**Production 3-user gate:** [run 47363367205](https://github.com/snadaiapp-png/SNAD/actions/runs/47363367205) SKIPPED, not PASS.

## Live read-only Supabase production catalogue query

Queried project `tkbrvupemreqabwzdpyq` on 2026-12-05 using a single read-only catalogue SELECT (no DDL, DML, restore or release).

| Observed property | Value |
|---|---|
| Latest successful Flyway | `20261111.1` |
| `public` base/partitioned tables | 321 |
| RLS-off tables | 26 |
| RLS-off with effective `sanad` UPDATE or DELETE | 24 |
| `public` SECURITY DEFINER functions | 12 |
| Functions callable by `sanad` | 12 |
| `sanad_control_plane` role exists | No |
| `sanad` UPDATE/DELETE on `public.tenants` | Both allowed |
| `sanad` UPDATE/DELETE on `public.access_capabilities` | Both allowed |
| `sanad` UPDATE/DELETE on `public.platform_audit_logs` | Both allowed |

These observations are ACL/topology **drift**, not a proven exploit. The 26 RLS-off tables require independent table-specific risk disposition; not all are necessarily tenant data and blanket RLS enablement is not justified.

## Implementation contained in this PR

- `tests/security/g1-c4/g1-production-readiness-snapshot.sql`: a single metadata-only SQL SELECT intended for *approved* read-only execution; not an automatic production mutation.
- `scripts/ci/g1_production_readiness.py`: explicitly fail-closed evidence evaluator for control-plane role, critical runtime write ACLs, reviewed RLS exceptions, reviewed SECURITY DEFINER caller surface and the *explicitly approved* Flyway head.
- `tests/ci/test_g1_production_readiness.py`: seven synthetic positive/negative behavioral tests; tests of the verifier, NOT live RLS/role security certification.
- `.github/workflows/g1-production-readonly-contract.yml`: run contract tests and static read-only SQL source checks on PR. Does not connect to production.

The evaluator intentionally returns `BLOCKED` on raw production snapshots because independent reviewer decisions are **not** inferable from DB metadata. If it returns `PREFLIGHT_CONDITIONS_MET_NOT_RELEASE_APPROVED`, that is a **necessary source-level preflight only**, never G1 closure, an approval or a production certificate.

## Next live work (not accomplished here)

1. Authorized separated PG17 environment: reconstruct ordered Flyway migration chain from `20261111.1`, secure independent `sanad_control_plane` identity; do NOT repeat existing source security migration versions.
2. Run actual S0–S10 signed tenant context/role negative tests, control-plane positive tests, 26-table authority matrix and SECURITY DEFINER caller tests.
3. Verify protected production-derived backup / isolated restore and rollback/forward-compensation under approved data custody.
4. Independent technical reviewer records exact-SHA findings and explicit non-payment production authorization, with actual GitHub environment approval controls respected.
5. Authorized production operator performs approved change and post-flight checks; payments remain OFF; start separate PAY-CHG only *after* core launch is genuinely GO.

**Do not treat this PR as an applied DB repair.** `G1=HOLD` / `PRODUCTION=NO-GO` / `PAYMENTS=OFF`.
