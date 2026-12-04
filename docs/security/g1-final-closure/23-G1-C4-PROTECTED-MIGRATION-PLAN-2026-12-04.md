# G1/C4 production migration execution plan — REVIEW ONLY

**Scope:** G1-CHG-101 / risk L4-Critical. **Baseline main:** `73dae67bbd51d978d3e87a34e3240ab8e09b5307`. This is not an authorization to execute a production change, restore, release, or payment action.

## Source and production preconditions

- Verified production read-only snapshot on 2026-12-04: PostgreSQL 17.6, Flyway head `20261111.1`, 26 public RLS-off tables, runtime `sanad` retains UPDATE on `tenants` and `access_capabilities`, DELETE on `platform_audit_logs`, and role `sanad_control_plane` is absent. These findings are **BLOCKERS**, not permissions to weaken RLS.
- Existing forward-only migrations: `V20261115_1__platform_audit_logs_append_only_runtime_acl.sql`; `V20261118_1__tenants_control_plane_acl.sql`; `V20261118_2__access_capabilities_control_plane_acl.sql`. Do **not** add duplicate Flyway versions.
- Existing application control-plane separated-connection implementation: `apps/sanad-platform/src/main/java/com/sanad/platform/security/rls/ControlPlaneDataAccess.java`. Existing release and tests: `tests/security/migrator-separation/`, `tests/security/g1-c4/`, `scripts/production/verify-append-only-gate.sh`.
- Follow [production metadata-only preflight](../../../tests/security/g1-c4/production-catalog-readonly-preflight.sql) and the [initial reconciliation](22-PRODUCTION-ACL-DRIFT-READONLY-PREFLIGHT-2026-12-03.md); collect redacted, hashed results.

## Staged and protected sequence

| Gate | Owner/function | Required action | Stop condition/evidence |
|---|---|---|---|
| G0 | Engineering | Lock SHA, snapshot checked Flyway head, checksum migration chain, verify no pending/failed Flyway history, inspect transactional/forward-only semantics, declare expected PG version | Unknown migration order / mismatch -> BLOCKED |
| G1 | DBA + platform owner | Approve a separate LOGIN identity `sanad_control_plane` with `NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS` and *no membership* to/from `sanad` or `sanad_migrator`; provision password through protected secret custody, NEVER log it | Role missing or role has privilege escalation -> BLOCKED |
| G2 | Engineering | Verify application control-plane datasource configuration, no insecure fallback/SET ROLE, registration and tenant lifecycle compatibility, deferred compensation and crash-window monitoring | Runtime can reach control-plane privileges -> FAIL |
| G3 | DBA | In isolated throwaway PG17 cluster only, set approved `sanad.deployment_topology=separated`, apply **full ordered** Flyway chain from a synthetic-equivalent `20261111.1` baseline to source head, including signed tenant binding and required key/operation ordering | Missing source/migration/secret prerequisite -> BLOCKED |
| G4 | Security testing | Run S0–S10 separated identity certification, C4 negative test battery, token-index rotation, 12 SECURITY DEFINER caller cases, cross-tenant A/B, unauthorized UPDATE/DELETE/TRUNCATE denial, positive dedicated-control-plane transactions | Any failed, skipped required, or weak/translated test -> FAIL/INCOMPLETE |
| G5 | Independent reviewer | Review 26-table matrix and justify each explicit RLS exception and runtime grant; sign risk disposition only for facts they actually reviewed | Unresolved risk or conflict of interest -> HOLD |
| G6 | Owner/CAB | Verify external change ID uniqueness, approve exact SHA/source identity, named operators, scope, window, maintenance/rollback, RPO/RTO targets, data classification and encrypted key/backup custody | Missing owner/CAB decision -> BLOCKED |
| G7 | Production Environment approver | Independently approve the protected environment action *after* G0–G6; verify source/isolated target distinct system IDs and exact source SHA | Missing approval / wrong cluster -> BLOCKED |
| G8 | Authorized operator | Run read-only production-derived fullscope backup/rehearsal into *pre-approved empty isolated target* only; verify ownership, ACL/default ACL, RLS/roles, Flyway history, integrity checks, RPO/RTO and Supabase platform exclusions; archive sanitized immutable evidence | Restore test fails or unsupported platform scopes lack independent coverage -> FAIL/HOLD |
| G9 | Owner/release authority | Make **separate** GO/NO-GO decision for release based on exact image digest, complete post-merge gate, live rollout acceptance and rollback proof; payments separately approved | Any required gate missing -> NO-GO |

**Never execute production migrations in G3:** G3 is isolated/staging only. Production role provisioning and migration must be explicitly scoped in a *subsequent* CAB-approved release operation, after recovery assurance and deployment guardrails.

## Concrete existing negative-proof contracts

These are *required next runs*, not verified results of this PR:

- Runtime `sanad` as real login (not privileged `SET ROLE`) gets SQLSTATE `42501` or effective denial for INSERT/UPDATE/DELETE of `tenants` and `access_capabilities`, and UPDATE/DELETE/TRUNCATE of `platform_audit_logs`; audit INSERT allowed only under assessed emit contract.
- `sanad` cannot `SET ROLE sanad_control_plane`, cannot modify migrator/system roles, and cannot bypass RLS. Dedicated control-plane login can execute the designated lifecycle operations, no unintended cross-tenant behavior or pooled identity leakage.
- Negative tests for user-provided tenant context, missing/forged signed tenant claims, role elevation, login/index token flows and all callable SECURITY DEFINER routines. Fail-closed RLS controls may never be weakened for a passing test.
- Verify `V20261115_1` and `V20261118_1/_2` effects *by actual effective privileges*; merely finding migration filenames or recording Flyway version is not proof.

## Rollback and failure handling

- Stop production changes at first permission regression, lost key/provenance, Flyway mismatch or control-plane connectivity error. Keep payments off and release NO-GO.
- Rollback options are reviewed **forward-only compensating** changes (do not mutate Flyway history, reverse permission changes silently, or revert signed tenant isolation); application rollback must be compatible with the protected DB schema.
- The control-plane second connection is not XA: validate failure compensation paths, audit orphaned tenant records and require an operator reconciliation runbook.
- If recovery or data custody is uncertain, stop and return to G6/G8; do not use an unchecked live production restore or disable RLS to recover availability.

## Deliverables required for human sign-off

1. `26-table-decision-matrix.csv` — preliminary taxonomy; *all* final risk decisions must be made by authorized roles.
2. `evidence-ledger.md` — explicit evidence statuses, exact SHA, timestamps/links/ownership and missing results; no automated PASS from documentation.
3. `test_g1_c4_preflight_contract.py` — non-invasive static source contract test, not a replacement for PostgreSQL negative suite.
4. Post-merge and isolated runtime/role negative logs, S0–S10 JSON, Flyway/Surefire results, RLS/ACL/default ACL catalog captures, actual recovery proof, CAB and environment approval attestations, all SHA-bound.

**Disposition:** `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.