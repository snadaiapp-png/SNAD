# C4-B02A caller inventory and staged privilege contract
Parent: #1595, #1591, #1462. Baseline main: `cbd40a1a103ebe299924e93dd6fb768500c82e7c`.
Baseline proof: #1596, run 50025703118, artifact 17102572610 (35 observed writes; 11 table hash parity).
This is a bounded implementation, not closure of B02, C4, G1 or approval of production changes.

## Method
Checked the complete shallow checkout at the pinned commit, including tracked application Java,
database migration SQL, test Java/SQL and workflows. Searched exact table identifiers, SQL
write clauses, repository operation callers, foreign keys, and global-module reset lists.
Reviewed the administrative controller guards and transaction boundaries.
Static grep is not a proof of absence of indirect callers, external SQL consumers or future writers;
the isolated effective ACL and live denial probes are the acceptance evidence for the narrow scope.

## Target ACL (separated topology only)
| Table | Observed legitimate runtime use | Runtime target in B02A | Owner |
|---|---|---|---|
| application_iam_contracts | ApplicationIamRegistryRepository discovery reads; migration V20261008_1 seed | SELECT | sanad_migrator |
| modules | ModuleRepository/ModuleGovernanceService/WorkflowModuleCatalogService reads; migration seed/lifecycle | SELECT | sanad_migrator |
| module_capabilities | ModuleCapabilityRepository, EntitlementResolver, SubscriptionImpactService reads; migration seed | SELECT | sanad_migrator |
| product_entitlements | ItemEntitlementRepository, SubscriptionDetailService, UsageMeteringService read; ItemAwareEntitlementResolver consumes results | SELECT | sanad_migrator |
| applications | CatalogController -> ApplicationCatalogService -> ApplicationRepository INSERT/UPDATE; read paths | SIU, delete/truncate denied | sanad_migrator |
| products | CatalogController -> ProductCatalogService -> ProductRepository INSERT/UPDATE; read paths | SIU, delete/truncate denied | sanad_migrator |
| plan_module_entitlements | ModuleRegistryController guarded INSERT/UPDATE; repository delete method; runtime entitlement reads | unchanged, remaining exposure | sanad_migrator |
| plan_versions | PlanVersionController guarded create/activate; repository INSERT/UPDATE | unchanged, remaining exposure | sanad_migrator |
| prices | PriceController guarded create; PriceService/PriceRepository INSERT, runtime PriceResolver reads | unchanged, remaining exposure | sanad_migrator |
| saas_plans | SaasAdministrationCommandController -> SaasAdministrationService create/update/status; runtime plan reads | unchanged, remaining exposure | sanad_migrator |
| saas_plan_entitlements | SaasAdministrationService replaceEntitlements DELETE/INSERT; read paths | unchanged, remaining exposure | sanad_migrator |

No new grants to any runtime or administrative role. Reference maintenance remains with the existing
schema owner/migrator. Application/product APIs model status transitions instead of physical deletes.
The FK `application_iam_contracts -> applications(code)` and `product_entitlements -> products(id)`
have ON DELETE CASCADE. Denying child DML alone would let the runtime destroy child rows through
parent deletion; the narrow parent DELETE/TRUNCATE revoke is required. Reject unexpected mutating
FK actions on the four protected relations; do not alter FKs or RLS.
Fixture-only direct writes appear in ModuleRegistryUatPostgresAcceptanceTest,
WorkflowEntitlementPolicyTest, ScpFinalModuleAcceptancePostgresTest,
ProductCatalogRuntimePostgresTest, and users-phase8-acceptance-seed.sql. Existing owner-as-runner
migration fixture contract is preserved and not counted as real separated certification.

## Remaining write paths / transactional blocker
CatalogController verifies EXECUTIVE_MANAGE for applications and catalog.manage for products,
plus ControlPlaneAccessGuard. PlanVersionController uses EXECUTIVE_MANAGE; createDraft locks the
parent plan with SELECT FOR UPDATE and activation retires/activates versions in one transaction.
PriceController guards creation; PriceService validates model, currency, interval and tiers.
ModuleRegistryController validates EXECUTIVE_MANAGE, reads previous values and records audit.
SaasAdministrationCommandController uses EXECUTIVE_BILLING/EXECUTIVE_MANAGE and ControlPlaneAccessGuard.
SaasAdministrationService.updatePlan reads all affected subscriber tenants under signed RLS scopes,
checks seat/organization limits, restores actor scope, updates plan and replaces entitlements, audits.
WorkflowE2eBootstrapConfig is profile-gated workflow-e2e synthetic fixture setup writing plans and module
entitlements; not an authorization for production runtime writes.

ControlPlaneDataAccess uses a different DataSourceTransactionManager with REQUIRES_NEW. Moving
individual statements there would split writes, locks, signed tenant context and audit from their current
transaction. TenantRlsTransactionContext is tied to its JdbcTemplate/physical connection; existing
binding execution grants are intentionally restricted. The next batch must design and verify a whole
administrative command transaction, preserve signed tenant checks and audit atomically, use minimal
role grants with no runtime role membership, and move fixtures to authorized isolated setup.
No broad revocation or cross-tenant read bypass is acceptable.

B02A acceptance: 15 of original 35 probes become SQLSTATE 42501 denials; 20 explicitly remain
exposure observations; 6 extra TRUNCATE denials; 2 populated cascade parent DELETE denials; real restricted TCP login; 11 before/after row hashes
match. Remaining B02B: convert all 20, preserve guarded positive operations and subscription
resolution, verify populated upgrade/restore and exact-main Post-Merge, protected approval.
