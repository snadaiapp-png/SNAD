# G1/C4 — Production ACL drift and code-path reconciliation (2026-12-03)

**Status:** EVIDENCE/PREFLIGHT ONLY — **NOT** an authorization to execute production migrations, alter RLS or approve release.  
**Base source SHA:** `cffd5fdbec496b0c92ccb08a912a2684e075ba49`.  
**Change review:** [#1563](https://github.com/snadaiapp-png/SNAD/issues/1563) · **CAB:** [#1530](https://github.com/snadaiapp-png/SNAD/issues/1530).  
**Environment surveyed:** `snad-prod-fresh` / Supabase `tkbrvupemreqabwzdpyq` (PostgreSQL 17.6).  
**Evidence origin:** live read-only Supabase catalogue queries, no tenant/customer row values inspected. Results have been summarized in [review evidence](https://github.com/snadaiapp-png/SNAD/issues/1563#issuecomment-7386943547) and [26-table triage](https://github.com/snadaiapp-png/SNAD/issues/1563#issuecomment-7388021538). The review must independently authenticate the raw query results before certification.

## 1. Current live production facts (NOT a risk waiver)

| Property | Observed |
|---|---|
| Latest successful Flyway migration | `20261111.1` |
| Public ordinary/partitioned tables | `321` |
| Public FORCE-RLS tables | `295` |
| Public RLS-OFF tables | `26` |
| RLS-OFF tables with effective UPDATE or DELETE for runtime `sanad` | `24` |
| Role `sanad_control_plane` | **ABSENT** |
| Public SECURITY DEFINER routines | `12`; none has PUBLIC/anon/authenticated EXECUTE, all have sanad EXECUTE |
| RLS-OFF public SELECT for anon/authenticated | **DENIED** under observed effective privileges |

These are **catalogue properties** not full authorized app-path or tenant-isolation tests; an RLS-OFF global platform registry is not necessarily wrong by itself. Effective UPDATE/DELETE on privileged tables is a concrete integrity risk requiring adjudication.

## 2. Existing source changes: do not duplicate migrations

The repository **already contains** forward-only changes for the target separated topology that have **NOT** been established as applied to this production DB:

- [V20261115_1 — platform_audit_logs append-only runtime ACL](../../apps/sanad-platform/src/main/resources/db/migration/V20261115_1__platform_audit_logs_append_only_runtime_acl.sql): protected separated-topology `REVOKE UPDATE, DELETE, TRUNCATE` from runtime. **LIVE PROD STILL PERMITS UPDATE/DELETE**, matching stale Flyway head. The ledger is global; RLS treatment is separately adjudicated. Application direct INSERT path: [PlatformAuditWriter](../../apps/sanad-platform/src/main/java/com/sanad/platform/admin/service/PlatformAuditWriter.java); forged inserts are a known residual threat, so append-only alone is insufficient.
- [V20261118_1 — tenants dedicated control-plane ACL](../../apps/sanad-platform/src/main/resources/db/migration/V20261118_1__tenants_control_plane_acl.sql): requires independent LOGIN role `sanad_control_plane`; runtime gets **SELECT only**; control-plane receives SELECT/INSERT/UPDATE/DELETE, without any runtime membership or `SET ROLE` bridge.
- [V20261118_2 — access_capabilities dedicated control-plane ACL](../../apps/sanad-platform/src/main/resources/db/migration/V20261118_2__access_capabilities_control_plane_acl.sql): same dedicated connection model; runtime gets SELECT only.
- [ControlPlaneDataAccess](../../apps/sanad-platform/src/main/java/com/sanad/platform/security/rls/ControlPlaneDataAccess.java) uses a dedicated data source; callers include `ExecutiveTenantProvisioningService`, `ExecutivePlatformService`, `AdminPlatformService`, `RegistrationProvisioner`, and `CredentialBootstrapService`. Its Javadoc explicitly says dedicated identity alone is **not business authorization**; caller authorization must still be tested.
- [Order 11 root-cause and separation architecture](21-ORDER11-CONTROL-PLANE-CONNECTION-REMEDIATION-2026-11-21.md) explains why an old `SET ROLE` design is insecure and why separate-connection SELECT permission is required for WHERE-keyed updates.
- [Risk-by-table adjudication](17-C4-RISK-ADJUDICATION-2026-11-18.md) and [residual-risk remediation plan](20-PR2-RESIDUAL-RISK-REMEDIATION-PLAN-2026-11-18.md) already enumerate unresolved sensitive exceptions and recommended action; historical isolated PASS does not override current-production drift.

**Do not create V20261118_1/_2 duplicates, backdate migration state, GRANT temporary `BYPASSRLS`, issue runtime membership in `sanad_control_plane`, or enable RLS blindly.**

## 3. All 26 current RLS-OFF tables and code-path disposition

Classification is **review work**, not an assertion that all permitted writes are necessary or safe:

| Group | Table(s) | Pre-deployment condition |
|---|---|---|
| Pre-auth tenant lookup (3) | `auth_token_tenant_index`, `login_tenant_index`, `workflow_external_action_token_index` | Confirm [AuthTokenTenantScopeResolver](../../apps/sanad-platform/src/main/java/com/sanad/platform/security/rls/AuthTokenTenantScopeResolver.java) and login/external-token resolver semantics, tenant/hash disclosure limits, hostile negative tests, and smallest DML grants |
| Tenant control plane (1) | `tenants` | Require `sanad_control_plane` dedicated LOGIN, no membership to runtime, denied runtime writes, positive authorized control-plane flows |
| Audit integrity (1) | `platform_audit_logs` | Apply existing append-only ACL only after approved Flyway preflight, prove UPDATE/DELETE/TRUNCATE denied on real runtime; decide forged-INSERT mitigation |
| Platform authorization/entitlement and catalogue (15) | `access_capabilities`, `application_iam_contracts`, `applications`, `module_capabilities`, `modules`, `plan_module_entitlements`, `plan_versions`, `prices`, `product_entitlements`, `products`, `protected_system_roles`, `saas_plan_entitlements`, `saas_plans`, `system_services`, `usage_metrics` | Review actual application writer and administrative caller paths, classify reference vs mutable, decide which DML to revoke, include entitlement/RBAC negative tests. `access_capabilities` has an existing dedicated-control-plane migration |
| Country/HR catalogues (4) | `country_currencies`, `hr_compliance_rules`, `hr_country_packs`, `platform_countries` | Confirm whether reference data writes are migrator-only or platform-admin-only and eliminate unexplained runtime DML, respecting required workflows |
| Partner control plane (1) | `partners` | Inspect two observed user triggers and partner lifecycle/tenant authorization; determine appropriate writer role |
| Flyway ledger (1) | `flyway_schema_history` | Must be migrator-owned and denied to runtime; verified no effective UPDATE/DELETE, but require full privilege & release-gate proof |

Total **3+1+1+15+4+1+1 = 26**. `partners` is separated here because it has actual trigger activity rather than assuming it is simply an inert global reference.

## 4. Safe verification sequence (none is an execution approval)

1. **Read-only baseline:** review [production-catalog-readonly-preflight.sql](../../../tests/security/g1-c4/production-catalog-readonly-preflight.sql). Capture output and SHA in a redacted, integrity-hashed evidence record. SQL must run using an **authorized** read-only channel; the file contains no writes or secrets.
2. **Source and Flyway drift:** compare production `20261111.1` with every intervening versioned migration, including signed-tenant/RLS and control-plane ACL migrations. Require approved PostgreSQL role provisioning and `sanad.deployment_topology=separated` before any migration, and fail closed on unexpected version/topology.
3. **Isolated integration:** run exact-source Flyway chain in disposable separate PostgreSQL 17 using real distinct `sanad`, `sanad_migrator`, `sanad_control_plane` logins. Existing test contracts: [migrator-runtime separation](../../../tests/security/migrator-separation/) and [C4 redteam battery](../../../tests/security/g1-c4/). Require negative SQLSTATE 42501 for runtime mutation of `tenants`, `access_capabilities` and `platform_audit_logs`; require positive authorized control-plane writes; no `SET ROLE` path; validate tenancy and auth-token resolver flows.
4. **Review findings:** obtain independent named reviewer sign-off for exceptions and function-level risks, including all 12 callable SECURITY DEFINER routines; no `NO_RESIDUAL_RISK` assertion from catalogue alone.
5. **Approvals before production change:** owner CAB decision with verified external ID uniqueness and exact SHA, approved data-custodian encryption/retention/key handling, source/target identity, maintenance/rollback window, GitHub Production Environment approval and operator separation.
6. **Production-derived recovery:** only after those permissions, run approved protected backup/read-only restore into approved isolated target; verify parity, roles, ACL/default ACL, RLS, tenant negatives, provider-managed Supabase exclusions and measured RPO/RTO. Archive redacted evidence, then issue release GO/NO-GO separately. Payments are a separate decision.

## 5. Stop conditions / open discrepancies

- On live production, `platform_audit_logs` **still has runtime UPDATE and DELETE**, contradicting the intended effect of the existing V20261115_1 migration; given the production Flyway head, this is an **unapplied migration effect** until proven otherwise.
- `sanad_control_plane` does not exist in production; applying V20261118_1/_2 without approved provisioning will fail by design.
- The development documentation's `workflow_external_action_token_index` read-only claim requires independent recheck of **all** runtime privileges (INSERT and SELECT included), not just UPDATE/DELETE.
- All 26 tables have `anon`/`authenticated` SELECT denied at time of this read-only survey; it **does not** establish app-level authority correctness, nor that RLS-off exceptions are safe.
- No fullscope production-derived restore proof, CAB external uniqueness, reviewer independence certificate, protected environment approval or release decision obtained by this document.

**State:** `TECHNICAL_DECISION=HOLD` · `CAB_APPROVAL=PENDING` · `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.

**Changes in this PR:** documentation and read-only audit SQL only; **no production mutations and no new Flyway migrations.** Tests against isolated PostgreSQL must be run and independently reviewed.