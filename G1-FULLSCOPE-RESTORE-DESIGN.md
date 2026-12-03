# G1-CHG-101 — Full-Scope Isolated Restore Rehearsal: Design, Security Audit & Test Evidence

**Status:** PROPOSED — under review (`G1=HOLD`, `PRODUCTION=NO-GO`, `PAYMENTS=OFF`)
**Change ticket:** `G1-CHG-101` (number remains PROPOSED until formal registration)
**Base:** `main` at `5f774a03140412eb481019ba198939d2674a0b87`
**Supersedes (draft):** `g1-production-restore-fullscope.DRAFT.yml` — this document records the security audit of that draft and the remediations embodied in the new workflow.

---

## 1. Purpose and non-goals

The existing rehearsal `g1-production-backup-restore-proof.yml` (v20261108.4) restores the `public` schema only, with `--no-owner --no-acl`, stub roles and no timing evidence. Its result key states the limit explicitly: `RESTORE_REHEARSAL_SUCCESS_NOT_G1_CERTIFIED`. This change adds a **full-scope** rehearsal path — roles, ownership, ACL/default-ACL, non-public user schemas and RLS restored and verified — into an **explicit isolated target**, while keeping production strictly read-only.

**Non-goals (unchanged):** no production writes, no Flyway migration on production, no backend deployment, no payments activation, no durable-backup custody claim. A PASS is `NOT_A_DURABLE_BACKUP` and `NOT_G1_CERTIFIED`; every run ends with `G1_SECURITY_HOLD=ACTIVE`, `PRODUCTION_RELEASE=NO-GO`, `PAYMENTS=OFF`.

## 2. Supabase managed-platform scope (reviewer decision required)

The production database is a **managed Supabase PostgreSQL 17** project. Managed-platform boundaries materially constrain what "full scope" can mean:

1. **Platform schemas are excluded** (`auth`, `storage`, `extensions`, `vault`, `net`, `graphql`, `graphql_public`, `supabase_functions`, `pgsodium`, `pgsodium_keys`, `cron`, `realtime`, `_realtime`, `_analytics`, `_supabase`, `supabase_admin`). Their objects reference platform roles (`supabase_auth_admin`, `authenticator`, …), platform extensions (pgsodium, pg_net, pg_graphql) and Supabase-specific catalogs that **cannot exist** on a non-Supabase isolated target. Application data lives in `public` (and user schemas); the platform schemas hold platform-internal state that Supabase itself must restore for its own services.
2. **Platform extensions are excluded**; only the allowlist (`btree_gist`, `pgcrypto` — both ship in PGDG contrib) is pre-created on the target. This is the proven run-8 fix: the application's own migrations require `btree_gist` for `EXCLUDE USING gist` temporal no-overlap constraints on uuid tenant columns. Supabase-installed extensions live in the `extensions` schema and are dropped together with it.
3. **Role passwords are never extracted.** The roles manifest is generated from `pg_roles` / `pg_auth_members` metadata only (pg_roles masks `rolpassword`; `pg_authid` is never queried). Every generated role is `NOLOGIN`. Role *authentication* on the isolated target is the target owner's concern — the rehearsal proves **structure** (existence, membership, ownership, ACL), not credentials.
4. **The isolated target must be a separate, empty database** (separate project/cluster from production). The pipeline refuses any pre-existing user relation in the target (`TARGET_NOT_EMPTY`) and refuses any target URL containing the production project ref (`RESTORE_TARGET_MUST_NOT_BE_PRODUCTION`).
5. **RPO/RTO measured, not promised.** `RPO anchor = backup_utc` (completion of the read-only dump); RTO = dump → restore → verify wall clock, recorded in the redacted evidence artifact. Windows are measured in rehearsal first; approval of a production execution window is a separate owner decision.

**Reviewer decisions required before first fullscope run:** final platform-exclusion list; extension allowlist; isolated target provisioning (`ISOLATED_RESTORE_DATABASE_URL` protected secret and `G1_APPROVED_TARGET_SYSTEM_ID` protected environment variable), independently approved target cluster ID and read permission for `pg_control_system()` on both sides (otherwise fail closed); roles-manifest fallback if source catalog role reads are denied.

## 3. Security audit of the DRAFT (findings → remediation)

| # | Finding in `g1-production-restore-fullscope.DRAFT.yml` | Severity | Remediation in this change |
|---|---|---|---|
| S-1 | Job-level `env` exports both secrets to every step | Medium | Secrets bound only to the two steps that consume them; never propagated to child processes |
| S-2 | No safe mode: nothing proves pipeline safety during PR review | **High** | Two-job structure; `pull_request` runs the synthetic job only (no secret bindings exist in that job); production job reachable only via dispatch `mode=fullscope` + `environment: Production` |
| S-3 | Production project ref hardcoded in 3 places (drift risk) | Low | Single constant `PRODUCTION_PROJECT_REF` in the pipeline script; both guards derive from it |
| S-4 | `counts_source.txt` written but never used — no count parity | Medium | Planner-estimate count parity implemented (`count_parity`, tolerance 10%, ESTIMATED semantics) |
| S-5 | RTO timings computed but never recorded — no RPO/RTO evidence | Medium | Full timing capture: backup/catalog/restore/verify + `rto_total_measured`, RPO anchor documented |
| S-6 | FK validation hardcoded `'public'` as schema — breaks beyond public | Medium | `format('%I.%I', n.nspname, ...)` over `pg_constraint` for **all** kept schemas |
| S-7 | No RLS/ownership/grants parity — "full-scope" claim unproven | **High** | Fail-closed parity: RLS flags + full policy definitions (USING/WITH CHECK/roles/commands), symmetric grants (source ∪ target), default ACL grants, ownership, index validity, FK validation; negative mutation tests T10–T12 |
| S-8 | `pg_dumpall --roles-only` output breaks `ON_ERROR_STOP` on roles existing on the target (draft flags this unresolved) | **High** | Manifest generated from source catalog; existing target roles **skipped** (passwords/settings untouched); counts recorded in evidence |
| S-9 | `pg_dumpall --roles-only` can embed password-hash material | Medium | Approach abandoned — catalog-generated manifest contains no password material; committed manifests **refused** if they contain `PASSWORD` |
| S-10 | No emptiness guard on the restore target (merge/overwrite risk) | **High** | `TARGET_NOT_EMPTY` hard guard |
| S-11 | No PR-triggerable test path | **High** | `pull_request` trigger runs the fail-closed synthetic suite (T0..T9) on every review |
| S-12 | ALL extensions dropped → `btree_gist`-dependent constraints fail on restore | **High** | Allowlist pre-create (`--extensions-allowlist`, default `btree_gist,pgcrypto`) — proven run-8 pattern |
| S-13 | Teardown attestation only echoed; dump destruction not verified | Medium | Best-effort unlink of archive/manifests with `archive_destroyed` existence check; **NOT** cryptographic secure erase of cloud storage media or snapshots |
| S-14 | `stdout=open(roles,'w')` unclosed handle; partial-write race | Low | Proper file handling; manifests written 0600 |
| S-15 | Input interpolation `--expected-flyway '${{ inputs.x }}'` allows shell injection via dispatch inputs | Medium | All dispatch inputs passed as **environment variables** and consumed quoted (`"$EXPECTED_FLYWAY"`), never interpolated into shell |
| S-16 | ACL entries referencing roles absent on target abort the restore | **High** | Role-aware TOC filter: ACL/default-ACL entries kept only if every referenced source role exists on target; drops counted in evidence |
| S-17 | `ALTER TABLE … VALIDATE CONSTRAINT` loop could exceed limits / partial failure unhandled | Low | Single catalog-driven statement list; any failure exits `FK_VALIDATION_FAILED` |

## 4. Test evidence (synthetic suite — 100% synthetic data, no secrets, no production access)

Harness: `.github/workflows/scripts/test_fullscope_rehearsal.py` — PostgreSQL 17.5 isolated throwaway cluster, Supabase-shaped fixture (roles incl. `sanad`/`sanad_migrator`/`service_role`/`authenticated`/`anon`/`supabase_admin`; `public` + platform schemas `auth`/`storage`/`extensions`; non-public user schema `audit` with RLS; FORCE RLS; policies naming fixture roles; grants; default privileges; `btree_gist` EXCLUDE constraint; `flyway_schema_history` at `20261111.1`; synthetic rows only).

**Result: 29/29 PASS** (T0 + E1–E19 + T1–T9; report artifact `g1-fullscope-synthetic-test-report.json`, 90-day retention).

- **T0/E1–E10** — end-to-end full-scope rehearsal PASS with `restored_flyway` parity, RLS parity EXACT, grants parity EXACT, ownership parity EXACT, catalog-generated NOLOGIN manifest, platform schemas dropped (9 objects) + `citext` extension dropped, RTO measured, archive destroyed.
- **E11–E19** — direct target assertions: platform schemas absent; non-public user schema restored and queryable; RLS enabled + policies restored (3); ownership preserved (`supabase_admin`); roles restored NOLOGIN; synthetic rows restored; **no secret material in any output**.
- **T1** `SECRETS_FORBIDDEN_IN_SYNTHETIC_MODE` — production secret variable present → refuse.
- **T2** `PRODUCTION_REF_FORBIDDEN_IN_SYNTHETIC_MODE` — production ref in any synthetic URL → refuse.
- **T3** `RESTORE_TARGET_MUST_NOT_BE_PRODUCTION` — production-like target URL → refuse (dispatch mode included).
- **T4** `FLYWAY_HEAD_MISMATCH` — wrong expected Flyway → refuse before any dump.
- **T5** `ARCHIVE_CORRUPT` — interrupted dump (30% truncated archive) → refuse at TOC parse.
- **T6** `TARGET_NOT_EMPTY` — restore target with pre-existing user relation → refuse.
- **T7** `ROLES_MANIFEST_CONTAINS_PASSWORD_MATERIAL` — committed manifest with `PASSWORD` → refuse.
- **T8** `ROLES_MANIFEST_UNAVAILABLE` — missing manifest file → refuse.
- **T9** `MISSING_CONNECTION_VARIABLES` — missing connection env vars → refuse.

**Verification tooling:** `actionlint` 1.7.7 clean; YAML parsed and linted (repo has no yamllint config; long apt lines match the reviewed production workflow verbatim).

## 5. What remains UNVERIFIED (honest limits)

The **fullscope** path (production URL binding, dump from the actual Supabase project, `pg_roles` read permissions on the managed platform) is structurally identical to the synthetic path (same script, same guards — T2/T3/T4 cover the guard code) but has **never been executed against production**. It will run only after: CAB registration, named-reviewer environment approval, `ISOLATED_RESTORE_DATABASE_URL` provisioning, and an approved execution window. Its first run is itself the verification event, and its evidence artifact is the proof.

## 6. Files in this change

| File | Purpose |
|---|---|
| `.github/workflows/g1-production-restore-fullscope.yml` | Two-job protected workflow (synthetic PR gate + approval-gated fullscope) |
| `.github/workflows/scripts/g1_fullscope_restore_pipeline.py` | Single-source-of-truth pipeline used by both jobs |
| `.github/workflows/scripts/test_fullscope_rehearsal.py` | Synthetic + failure-path suite (CI and local) |
| `G1-FULLSCOPE-RESTORE-DESIGN.md` | This document |
