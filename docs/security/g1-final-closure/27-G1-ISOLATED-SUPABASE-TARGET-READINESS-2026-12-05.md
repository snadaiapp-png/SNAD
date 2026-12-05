# G1/C4 — isolated Supabase target suitability and authorized execution plan

**Date:** 2026-12-05 · **Base main SHA:** `7b056dd7014006a8e914adc703d13f3813fe42b3`  
**Target:** `snad-g1-dr-isolated-verification` (`wmlimglmvfirxhiwfekb`, PostgreSQL 17.11). **Production:** `snad-prod-fresh` (`tkbrvupemreqabwzdpyq`, PostgreSQL 17.6).

**Status: READ-ONLY PREFLIGHT COMPLETE; FULLSCOPE RESTORE BLOCKED.** This document is an execution plan and catalog evidence, **not** authorization to transfer or restore production data, create database roles, change production, approve a protected environment, merge a release, or activate payments.

## Directly observed on target (read-only Supabase SQL)

- Project status `ACTIVE_HEALTHY`; SQL connection to database `postgres` as actor `postgres` succeeded.
- Database and `public` schema owner `postgres`; runtime, migrator and control-plane SANAD roles are absent; `public.flyway_schema_history` absent; `public` application base tables **0**.
- **46 pre-existing relations** of kinds `r,p,S,v,m,f` in managed schemas: `auth=28`, `storage=10`, `realtime=4`, `vault=2`, `extensions=2`. These are not evidence of SANAD application data.
- `tests/security/g1-c4/isolated-target-readonly-preflight.sql` reproduces the metadata-only inventory without reading data or changing anything.

## Concrete incompatibility requiring an explicit decision

The approved-source pipeline `.github/workflows/scripts/g1_fullscope_restore_pipeline.py` uses `assert_target_empty()`: it counts **all** user relations of kinds `r,p,S,v,m,f` outside `pg_catalog`, `information_schema`, `pg_toast`; it requires **zero** before a restore. This managed Supabase project's **46** relations therefore trigger `TARGET_NOT_EMPTY` if the same catalog remains.

**Do not delete/disable Supabase managed schemas, weaken this guard, bypass RLS or rewrite Flyway history to force a pass.** A dedicated empty PostgreSQL 17 database/cluster with separate system identifier and authorized scope may be necessary for the existing **fullscope** pipeline. A future managed-platform-specific application-scoped restore implementation requires its own design, allowlist, tests, independent review and approval; the existing fullscope PASS cannot be inferred for this target.

## Stage-by-stage change gates

1. **S0 — Choose the restore topology.** Independent DBA + data owner select (A) empty dedicated isolated PG17 **fullscope** target with proven source/target system-ID separation, or (B) separately designed and reviewed application-scope managed-Supabase strategy. Do not treat `public_tables=0` as an empty-cluster attestation.
2. **S1 — Identity and custody.** Record immutable source SHA, target/project ID, database identity, cluster system ID obtained through the approved protected workflow, accountable DBA, data classification, encryption, backup handling and retention/purge. Confirm source/target are distinct. No credentials in GitHub PR text or artifacts.
3. **S2 — Approval before any production-data access.** Require G1-CHG-101 scoped authorized owner/CAB decision, independent reviewer decision, protected GitHub Production environment approval and permitted transfer/custody. A successful PR code review **does not** satisfy this.
4. **S3 — Separate-topology rehearsal.** Provision restricted, distinct `sanad`, `sanad_migrator` and `sanad_control_plane` principals on the disposable target, with `sanad` neither owner nor member of elevated roles, and `sanad.deployment_topology=separated`. Apply the **full ordered Flyway chain** (no duplicate migrations). Do not reuse the permanent Supabase `postgres` owner as the app runtime.
5. **S4 — Real negative/positive tests.** Require S0–S10 isolation suite, all C4 Red Team probes, true SQLSTATE/row-count/readback evidence and cross-tenant denials, `SET ROLE` denial, `SECURITY DEFINER` caller checks, exact effective ACL (not only GRANT text), security definer and 26-table RLS exception review.
6. **S5 — Approved recovery rehearsal.** For the selected target, use approved source snapshot and validate full scoped restore, catalog ownership, ACL/default ACL, RLS/policies, extensions, Flyway history and constraints, plus actual RPO/RTO and immutable redacted evidence. Existing `g1-production-restore-fullscope.yml` fullscope mode is protected and may be used **only** on a target meeting its guards.
7. **S6 — Independent security and production decision.** Reviewer signs scope-bound findings. Production migration/rollout requires a separate protected deployment approval, live preflight and postflight on exact SHA, and explicit GO/NO-GO. Payment work remains separate.

## Verified prior synthetic evidence (not a production restore)

- [Isolated migrator/runtime separation run #47513977077](https://github.com/snadaiapp-png/SNAD/actions/runs/47513977077): temporary PG17, exact Flyway head `20261124.3`, 79/79 C4 Red Team probes logged with zero failures. Applies to its **ephemeral cluster** only.
- [Synthetic backup/restore run #47513977108](https://github.com/snadaiapp-png/SNAD/actions/runs/47513977108): succeeded but logged `SANAD_TOPOLOGY_FIXTURE` warnings for critical runtime REVOKEs; **not** separated-topology production recovery proof.
- [Post-Merge #47521409057](https://github.com/snadaiapp-png/SNAD/actions/runs/47521409057): A–F SUCCESS on `main@7b056dd7014006a8e914adc703d13f3813fe42b3`; production G1 closure not implied.
- Production SQL from prior read-only checks: Flyway head `20261111.1`, missing control-plane login, 26 RLS-off `public` tables and 24 still writable by runtime.

**Open:** target topology decision, production-derived backup authorization and encryption/key custody, actual protected recovery, final scope review, protected production change authorization.

**Gate:** `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.
