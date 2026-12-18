package com.sanad.platform.crm.web;

import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

/**
 * Flyway migration history assertion test — CRM-028.
 *
 * <p>Asserts that the {@code flyway_schema_history} table contains exactly the
 * expected CRM migration versions, in the correct order.  The test fails if:
 * <ul>
 *   <li>Any expected CRM version is missing.</li>
 *   <li>Any CRM version is out of order relative to its neighbours.</li>
 *   <li>Any duplicate version exists.</li>
 *   <li>An unexpected CRM version appears that is not in the expected list.</li>
 * </ul>
 *
 * <p>This test is the canonical guard for production migration integrity.  It
 * runs against a Testcontainers PostgreSQL instance and exercises the full
 * Flyway migration path.
 */
class CrmFlywayHistoryAssertionTest {

    /**
     * Main schema baseline version — the last non-CRM Flyway version that
     * existed before CRM migrations began.
     */
    private static final String MAIN_SCHEMA_VERSION = "20260629.2";

    /**
     * Ordered list of every CRM migration version that must appear in the
     * {@code flyway_schema_history} table after a full migration.
     *
     * <p>The list is in Flyway execution order (ascending version).  If you
     * add a new CRM migration, append its version here so the history
     * assertion stays current.
     */
    private static final List<String> EXPECTED_CRM_VERSIONS = List.of(
            // CRM Core
            "20260702.1",   // create unified crm core
            "20260702.2",   // reconcile admin role and capabilities
            "20260702.3",   // complete crm imports custom fields
            // Platform extensions
            "20260706.1",   // create tenant quota
            "20260711.1",   // create subscription change events
            // CRM G2 & pipeline
            "20260713.1",   // create crm idempotency records
            "20260713.2",   // add pipeline version column
            // CRM Tasks, Notes, Tags, Customer Master
            "20260716.1",   // create crm tasks
            "20260716.2",   // create crm notes
            "20260716.3",   // create crm tags
            "20260716.4",   // crm enterprise account customer master
            // CRM Contact Relationship
            "20260717.1",   // crm contact relationship model
            "20260717.2",   // crm contact relationship capabilities
            "20260717.3",   // crm timeline tenant lifecycle
            // Business Process
            "20260717.4",   // create business process e2e backbone
            "20260717.5",   // grant business process capabilities
            // CRM G1 Extension
            "20260717.6",   // create crm g1 extension tables
            // CRM Address Communication
            "20260717.100", // crm addresses communication methods
            "20260717.101", // crm addresses communication capabilities
            // Vendor Reconcile
            "20260718.1",   // reconcile crm g1 after baseline gap
            "20260718.2",   // reconcile crm tags after baseline gap
            "20260721.1",   // reconcile crm contact relationship model after baseline gap
            "20260721.2",   // reconcile crm idempotency records after baseline gap
            // CRM 008B — Teams, Queues, Territories, Assignments
            "20260722.1",   // create crm sales teams
            "20260722.2",   // create crm queues
            "20260722.3",   // create crm territories
            "20260722.4",   // create crm assignment rules
            "20260722.5",   // upgrade crm assignments and create ownership history
            "20260722.6",   // create crm transfer requests
            "20260722.7",   // add owner team queue columns
            "20260722.8",   // seed crm ownership capabilities
            "20260722.9",   // create crm assignment rule counters
            // CRM 009 — Integration
            "20260723.1",   // create crm integration requests
            "20260724.1",   // create crm command executions ledger
            "20260724.2",   // create crm command artifacts
            // CRM 010 — Intelligence
            "20260728.1",   // seed crm 008 team management capabilities
            "20260729.1",   // create crm customer intelligence
            "20260729.2",   // seed default scoring models
            "20260730.1",   // enable crm row level security
            "20260802.1",   // re-enable crm row level security
            "20260804.1",   // reconcile crm custom field and pipeline audit columns
            "20260804.2",   // create crm shift templates
            "20260804.3",   // create crm shift assignments
            "20260804.4",   // create crm staff availability
            "20260804.5",   // create crm staff skills
            "20260804.6",   // create crm capacity plans
            "20260804.7",   // create crm workload assignments
            "20260804.8",   // create crm service assignments
            "20260804.9",    // create crm cases
            // MOD-002 — Email Integration
            "20260805.1",    // create crm email logs
            // Reporting & Portal capabilities
            "20260805.2",    // create crm reporting capabilities
            "20260805.3",    // create crm portal capabilities
            // Executive Health
            "20260806.1",    // seed executive health capabilities
            // CRM Capability Grant & Pipeline Seed
            "20260807.1",    // grant crm capabilities to non admin roles
            "20260807.2",    // seed default pipeline and accounts
            "20260807.3",    // add case insensitive tag unique index
            "20260807.4",    // add activity result column and related type check
            // G7 Mobile Offline Sync (V20260812.1/2/3)
            "20260812.1",    // create mobile sync tables
            "20260812.2",    // add sync columns to crm entities
            "20260812.3",    // force rls mobile sync tables
            // Mission 01: Control Plane Admin + Module Registry + Capabilities (V20260813.1, V20260814.1/2)
            "20260813.1",    // seed control plane admin and capabilities
            "20260814.1",    // create module registry
            "20260814.2",    // create module capabilities and plan entitlements
            // Senior Management Operating Layer (V20260815.1/2)
            "20260815.1",    // create senior management kpi engine
            "20260815.2",    // add executive management capabilities
            "20260815.3",    // create decision risk issue escalation audit
            "20260815.4",    // add decision risk issue escalation capabilities
            "20260815.5",    // create command center alerts ai
            "20260815.6",    // add command center alerts intelligence capabilities
            "20260815.7",    // add sla fields
            "20260815.8",    // make alert created by nullable
            "20260815.9",    // make audit actor nullable
            "20260815.10",   // create workflow engine
            "20260815.11",   // add workflow capabilities
            "20260815.12",   // add requested by to approvals
            "20260815.13",   // make approval step instance id nullable
            "20260815.14",   // create ai module
            "20260815.15",   // add ai capabilities
            "20260815.16",   // create finance module
            "20260815.17",   // add finance capabilities
            "20260815.18",   // create analytics module
            "20260815.19",   // add analytics capabilities
            "20260815.20",   // tenant domains and billing state (v20260815.7 — Final Governance Closure)
            "20260815.21",   // drop tenant entitlement cache (dead code removed)
            "20260815.23",   // seed domain management and billing capabilities
            // v20260815.8 — Senior Management Final 5-Gap Closure
            "20260815.24",   // governance_configurations table (GAP 26)
            "20260815.25",   // seed GOVERNANCE_CONFIG.* + EXECUTIVE_REPORT.* capabilities
            "20260815.26"    // enable RLS on governance_configurations (PG-only)
            // v20260816.2 — Future Modules Governance Readiness
            , "20260816.1"    // register CONTRACT_MANAGEMENT module (readiness only)
            // v20260816.3 — Website Platform
            , "20260816.2"    // register websites module + capabilities
            , "20260816.3"    // create websites platform tables
            , "20260816.4"    // enable RLS on websites tables (PG-only)
            // v20260816.4 — Stores / E-Commerce Platform
            , "20260816.5"    // create commerce tables + capabilities
            , "20260816.6"    // enable RLS on commerce tables (PG-only)
            // v20260816.9 — ERP Core Platform
            , "20260816.7"    // create ERP tables + capabilities
            , "20260816.8"    // enable RLS on ERP tables (PG-only)
            // v20260819 — HR Employees module
            , "20260819.1"    // create hr employees tables + capabilities
            // v20260820 — commerce sequences, RBAC templates/provenance, idempotency
            , "20260820.1"    // create commerce order number sequences
            , "20260820.2"    // seed RBAC role templates
            , "20260820.3"    // correct RBAC role template capabilities
            , "20260820.4"    // reconcile idempotency + cart single-checkout invariant
            , "20260820.5"    // RBAC exact matrix + durable provenance
            , "20260820.6"    // commerce/finance linkage + role template bindings
            , "20260820.7"    // RBAC exact matrix validation 9/9
            // V20260820_8 (SETTLEMENT_FAILED status) removed by v12.1
            , "20260820.9"    // restore ADMIN capability invariant (HR.* grants to all ADMINS)
            // P0 ledger recovery: applied-in-production versions restored to
            // repository history (byte-for-byte, checksum-verified); no G8 runtime.
            , "20260820.10"   // seed G8 caller-identification capabilities
            , "20260820.11"   // create crm_call_events (RLS enabled)
            , "20260820.12"   // force RLS on crm_call_events
            , "20260820.13"   // seed G8 call event capabilities
            // CRM Collaboration & Event Foundation (R0-R5 — impl/crm-collaboration-event-foundation-20260822)
            , "20260822.1"   // crm collaboration event foundation (participants + structured timeline + outbox)
            , "20260822.2"   // crm collaboration event RLS (FORCE RLS + fail-closed)
            , "20260822.3"   // crm entity participant integrity (FOR KEY SHARE + delete guards)
            , "20260822.4"   // crm event outbox contract alignment (aggregate_type/id + claim_due index)
            , "20260823.1"   // crm contacts force rls (C2 — FORCE RLS on crm_contacts + fail-closed tenant_isolation policy)
            , "20260823.2"   // crm participant role exclusivity (C3 — W2 partial unique index + owner↔participant trigger guards)
            , "20260828.1"   // canonicalize control plane owner email (auth fix)
            // Subscription Control Plane (SCP closure — merged from main at ab2b46e7):
            , "20260829.1"   // scp applications catalog
            , "20260829.2"   // scp products and plan versions
            , "20260829.3"   // scp subscription items
            , "20260829.4"   // scp prices, country currencies and product entitlements
            , "20260830.1"   // scp lifecycle and provisioning
            , "20260830.2"   // scp usage metering and rbac
            , "20260901.1"   // scp closure: canonicalize capability codes to uppercase
            // Workflow Y2 (merged from main at ab2b46e7)
            , "20260902.1"   // enforce employee/user identity bridge unique index
            , "20260902.2"   // definition family/publication metadata + step transitions
            , "20260902.3"   // work items + candidate pools + tenant-safe employee FK
            , "20260902.4"   // instance runtime metadata + branch tokens + idempotent starts
            , "20260902.5"   // business calendars + delegations + attempts + incidents
            , "20260902.6"   // inbox/outbox + notification intents
            , "20260902.7"   // audit OVERRIDE action for break-glass commands
            , "20260904.1"   // forward-only idempotent production reconciliation of the Y2 wave
            , "20260904.2"   // forward-only reconciliation of HRM-G0 WS1 platform prerequisites
            // HRM-G0 WS2..WS5 — renumbered to V20260905_* (order preserved) after
            // version collisions with main's SCP/Workflow-Y2 migrations.
            , "20260905.1"   // hrm-g0 ws2 task 1a create hr_people + private + identifiers
            , "20260905.2"   // hrm-g0 ws2 task 2 expand hr_employment and history
            , "20260905.3"   // hrm-g0 ws2 task 3 create hr structure versions
            , "20260905.4"   // hrm-g0 ws2 task 4 create_hr_assignments_and_temporal_guards
            , "20260905.5"   // hrm-g0 ws2 task 5 harden_hr_fail_closed_rls
            , "20260905.6"   // hrm-g0 ws2 task 6 create_hr_migration_review_items
            , "20260905.7"   // hrm-g0 ws2 task 6 install_hr_backfill_orchestration
            , "20260905.8"   // hrm-g0 ws2 task 6 complete_hr_backfill_plan_conformance
            , "20260905.9"   // hrm-g0 ws2 task 6 fix_hr_backfill_reconcile_and_review
            , "20260905.10"  // hrm-g0 ws2 task 6 fix_idempotency_and_manager_resolution
            , "20260905.11"  // hrm-g0 ws2 task 6 fix_manager_review_item_creation
            , "20260905.12"  // hrm-g0 master task 4 ws3+ws4 foundation schema
            , "20260905.13"  // hrm-g0 master task 4 task 2 employment jurisdiction periods
            , "20260905.14"  // hrm-g0 master task 4 task 3 immutable hr audit + outbox + idempotency + iam bindings
            , "20260905.15"  // hrm-g0 master task 4 ws4 task 6 add_hr_audit_delivery_claim_columns
            , "20260905.16"  // hrm-g0 master task 5 ws6 task 1 contract compensation foundation
            , "20260905.17"  // hrm-g0 master task 6 ws5 task 1 seed hrm v2 capabilities
            , "20260905.18"  // hrm-g0 reconcile y2 employee/user identity uniqueness with g0 cutover lifecycle
            , "20260906.1"   // workflow task 15 remediation (T15-D1): notification intent dedup unique index
            // R0C-10: subscription multiplicity MODEL_B (legacy UNIQUE(tenant_id)
            // replaced by the partial effective-unique invariant); renumbered
            // from V20260906_1 to V20260906_2 at Amendment #5 integration.
            , "20260906.2"   // scp subscription multiplicity model b
            , "20260908.1"   // workflow incident optimistic lock
            , "20260910.1"   // workflow y2 SLA and cancellation hardening
            , "20260911.1"   // R1 module entitlement policy
            , "20260911.2"   // R1 attachments/external foundation
            , "20260911.3"   // R1 journey/time governance
            , "20260912.1"   // R2 notification foundation
            , "20260912.2"   // R2 external portal feedback
            , "20260912.3"   // R2 analytics projections
            , "20260912.4"   // R0C13 subscription billing foundation
            , "20260912.5"   // R0C13 verified webhook resolution
            , "20260912.6"   // R0C13 provider-unavailable classification
            , "20260914.1"   // production ledger floor: application catalog lifecycle
            , "20260914.2"   // workflow idempotency index NULLS NOT DISTINCT
            // HRM-G1 was merged after production had already crossed 20260914.1.
            // Keep the complete dependency chain strictly forward of that floor.
            , "20260918.2"   // hr g1 recruitment + onboarding schema
            , "20260918.3"   // hr g1 fail-closed RLS policies
            , "20260918.4"   // hr g1 onboarding checklist template seed
            , "20260918.5"   // hrm g1 t7 offer approval correlation + immutable version identity
            , "20260918.6"   // hrm g1 t8 hire conversion governance
            , "20260918.7"   // hrm g1 t9 governed onboarding
            , "20260918.8"   // hrm g1 t10 candidate self-service identity + scoped capabilities
            , "20260921.1"   // canonical project-owner permissions and control-plane identity
            , "20260922.1"   // hrm g1 canonical operator capabilities + admin tenant scopes
            // HRM-G2 — time, attendance, timesheets, leave
            , "20260923.1"   // hr g2 time attendance leave schema
            , "20260923.2"   // hr g2 fail-closed rls policies
            , "20260923.3"   // hr g2 leave types + capability seed
            , "20260924.1"   // hr g2 scheduling schema
            , "20260924.2"   // hr g2 attendance events + leave ledger
            , "20260924.3"   // hr g2 workflow linkage
            , "20260924.4"   // hr g2 idempotency constraint
            , "20260924.5"   // hr g2 leave state canonical alignment
            , "20260924.6"   // hr g2 fail-closed RLS empty context repair
            , "20260925.1"   // subscription resource entitlements
            , "20260925.2"   // subscription operating units
            , "20261001.1"   // Wave 1 Task 1 UAC override/relationship/authorization-event foundation
            , "20261001.2"   // platform iam memberships
            , "20261001.3"   // platform iam role metadata
            , "20261001.4"   // platform iam capabilities
            , "20261001.5"   // platform iam roles
            , "20261001.6"   // platform owner bootstrap
            , "20261001.7"   // canonical platform owner executive-admin reconciliation
            // UAC Wave 1 forward-only execution overlay
            , "20261001.8"   // uac effective permission projection
            , "20261001.9"   // uac protected roles registry
            , "20261001.10"  // uac capability metadata and authz capabilities
            , "20261001.11"  // uac projection indexes
            , "20261001.12"  // uac admin audit backfill guard
            , "20261002.2"   // HRM G3 performance goals foundation
            , "20261002.3"   // hrm g3 performance reviews rls
            , "20261003.1"   // hrm g3 performance capability catalog
            , "20261003.2"   // w2-t1 partner principal foundation
            , "20261003.3"   // w2-t2 partner referential-integrity closure
            , "20261003.4"   // w2-t3 partner membership & admin boundary
            , "20261003.5"   // w2-t4 partner tenant binding boundary
            , "20261003.6"   // w2-t5 partner delegation grant boundary + gate
            , "20261003.7"   // tenant-scoped username identity
            , "20261004.1"   // w2-t9 partner recovery safety
            , "20261005.1"   // Users Phase 5 dynamic application IAM registry
            , "20261005.2"   // r0c13 g07 billing operator capabilities
            , "20261006.1"   // Users Phase 7 effective access explanation model
            , "20261006.2"   // HRM G4 payroll snapshot foundation
            , "20261008.1"   // Users module-local IAM provisioning metadata
            , "20261010.1"   // CRM accounts tenant RLS fail-closed policy
            , "20261010.99"  // HRM canonical owner payroll-view privilege
            // G1 RLS hardening (PR #1413): public.users FORCE RLS + pre-auth tenant resolver
            , "20261011.3"   // public.users fail-closed tenant RLS policy (sanad role)
            , "20261011.4"   // pre-auth tenant resolver login_tenant_index + trigger
            // G1 closure (PR #1417): fail-closed tenant policy for the production runtime/Flyway identity
            , "20261019.1"   // public.users runtime-role tenant policy (fail-closed, dynamic target)
            // Supabase Data API default-deny + post-baseline CRM RLS (transfer of #1050/#1044 — PR #1420):
            // positioned at the sequence tail so deny-by-default covers every function-creating
            // migration above (order-of-execution requirement proven by SupabaseDataApiDefaultDenyPostgresTest).
            , "20261020.1"   // supabase data api default-deny (public schema, anon/authenticated roles)
            , "20261020.2"   // enable RLS on post-baseline CRM tables
            // PR #1422: forward-only fail-closed RLS hardening for the nine post-baseline CRM
            // tables (missing/empty app.tenant_id must deny) at the sequence tail.
            , "20261021.1"   // fail-closed RLS on post-baseline CRM tables
            , "20261026.4"   // RLS forensic function search_path and ACL hardening
            // SANAD-G1-FULL-CLOSURE-EXEC-2026-10-28 (D1): forward-only, validation-only
            // per-tenant revalidation of the role capability matrix under RLS context
            // (re-derives V20260820_7's assertions, which are blind after V20260820_6
            // enabled FORCE RLS on role_template_bindings).
            , "20261028.1"   // role-template matrix revalidation under tenant RLS context
            // SANAD-SEC-G1-D6-CLOSURE (D6 Batch 1): pre-auth tenant discovery index
            // for auth token flows + fail-closed FORCE RLS on refresh_tokens and
            // password_reset_tokens (identity plane, mandate §5.2 priority).
            , "20261028.2"   // D6 auth token tenant index + fail-closed token-table RLS
            // SNAD-SEC-RLS-FULL-CLOSURE-2026-10-28 (PR #1460): forward-only fail-closed RLS
            // for the 92 tenant-owned business tables + FORCE-bind of the 60 ENABLE-only
            // owner-bypass tables at the sequence tail.
            , "20261029.1"   // tenant-owned business data fail-closed RLS + owner FORCE-bind
            // SNAD-SEC-RLS-FORENSIC-CLOSURE-2026-10-29: empty-GUC fail-closed policy
            // alignment (data-driven rewrite of the unguarded ::uuid tenant casts) and
            // the external-portal pre-auth token pointer index (V20261011_4 pattern).
            , "20261029.2"   // tenant policy empty-GUC fail-closed alignment
            , "20261029.3"   // external-portal pre-auth token index
            // SANAD P0 RLS closure (Issue #1462, T2 batch 2): fail-closed FORCE RLS on
            // provisioning_jobs / provisioning_job_steps / subscription_commands,
            // login_tenant_index ACL closure, owner-bypass FORCE bind for five
            // legacy-shaped CRM tables (PostgreSQL Direct evidence).
            , "20261031.1"   // D6 T2 batch 2 RLS closure (Issue #1462)
            , "20261101.1"   // auth-token index ACL and immutable identity
            // SANAD P0 G1 Phase 4 (Issue #1462): restricted runtime ACL for the
            // FORCE-RLS'd auth token tables — the 248-migration chain carried no
            // GRANT for `sanad` on refresh_tokens/password_reset_tokens; CI harness
            // lines 11-12 masked it out-of-band. Forward-only GRANTs, no weakening.
            , "20261102.1"   // auth-token restricted runtime ACL (Phase 4 rehearsal finding)
            // SANAD P0 G1 unified remediation (Issue #1462, six-table matrix): the T2 batch 2
            // tables carried no `sanad` ACL either — restricted runtime grants, no weakening.
            , "20261102.2"   // T2 batch 2 restricted runtime ACL (six-table matrix finding)
            // SANAD P0 FINAL REMEDIATION (Issue #1462, Article 3): dedicated
            // sanad_migrator role contract + topology-gated ownership transfer and
            // evidence-derived runtime ACL matrix (also closes F-01).
            , "20261103.1"   // sanad_migrator role contract (migrator/runtime separation)
            , "20261103.2"   // migrator ownership + runtime ACL matrix (F-01 closed)
            , "20261103.3"   // append-only ledger runtime ACL correction (Issue #1462, separated topology)
            , "20261104.1"   // login tenant-index transfer consistency
            , "20261104.2"   // CRM fail-closed FORCE RLS
            , "20261105.1"   // callback replay runtime UPDATE denial
            , "20261105.2"   // workflow pre-auth pointer runtime read-only
            , "20261105.3"   // original tenant-subscription composite foreign keys
            , "20261107.1"   // forward-only NO ACTION child FK policy
            , "20261111.1"   // P0 service_callback_replay RLS closure (executive order 2026-11-11)
            , "20261113.1"   // C4-TOKEN-01 external action token pointer rotation fix
            , "20261115.1"   // V20261115_1 platform_audit_logs append-only runtime ACL (C4 audit-ledger hardening; S9/S10 enforcement)
            // SANAD scope-audit remediation — reviewer conditional approval for
            // remediation only (2026-11-16); S1/S3/S6 fixes recorded in V20261116_2:
            , "20261116.1"   // WS6 global hostname uniqueness index (tenant_domains)
            , "20261116.2"   // platform subscription-owner resolver (per-tenant backfill, delete cycle, default-deny ACL)
            // SESSION 13 (2026-11-20): byte-exact restored from the certified 10c evidence,
            // checksum-certified against the 10c registry (session13 P1.6, 265/265):
            , "20261117.1"   // WS7 website tenant-scoped integrity (composite FKs + partial unique indexes + drift guard)
            , "20261117.2"   // platform_subscription_owners restricted runtime ACL (D6/D5 follow-up)
            // G1/C4 PR-2 residual-risk remediation (doc 20, P0-1 + P1-3),
            // revised by ORDER 11 (doc 21) to the dedicated-connection model:
            , "20261118.1"   // tenants control-plane ACL (dedicated sanad_control_plane LOGIN connection identity)
            , "20261118.2"   // access_capabilities control-plane ACL (capability registry DML denial)
            // G1 F-INT: all three ordered signed-context migrations must be present.
            , "20261124.1"   // HMAC signed tenant-context binding protocol
            , "20261124.2"   // signed policy enforcement
            , "20261124.3"   // WS7 referential integrity completion
            , "20261214.1"   // C4 reference catalog ACL
            , "20261215.1"   // C4-ACL-02 protected roles and usage metrics
            , "20261215.2"   // C4-ACL-03 subscription owner integrity
            , "20261216.1"   // C4 B01 authentication index integrity
            , "20261217.1"   // C4 B01 historical login index backfill
            , "20261217.2"   // C4 B02A reference catalog and cascade ACL
            , "20261217.3"   // C4 B02B signed administrative write guard
             , "20261218.1"   // C4 Phase B default-deny and audit guard
    );


    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is not available — skipping CrmFlywayHistoryAssertionTest. " +
                        "Run with PostgreSQL Direct to exercise Flyway history assertions.");
        MigrationTestSchemaSupport.ensureDatabase(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
    }

    @Test
    void flywayHistoryContainsExactlyExpectedCrmVersionsInOrder() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();
        flyway.validate();

        JdbcTemplate jdbc = jdbc();
        List<String> actualVersions = jdbc.queryForList(
                "SELECT version FROM flyway_schema_history " +
                        "WHERE version IS NOT NULL AND success = TRUE " +
                        "ORDER BY installed_rank ASC",
                String.class);

        String firstCrmVersion = EXPECTED_CRM_VERSIONS.get(0);
        List<String> actualCrmVersions = actualVersions.stream()
                .filter(v -> compareVersions(v, firstCrmVersion) >= 0)
                .toList();

        List<String> missingVersions = new ArrayList<>(EXPECTED_CRM_VERSIONS);
        missingVersions.removeAll(actualCrmVersions);
        assertThat(missingVersions)
                .as("No expected CRM versions should be missing from flyway_schema_history")
                .isEmpty();

        List<String> unexpectedVersions = new ArrayList<>(actualCrmVersions);
        unexpectedVersions.removeAll(EXPECTED_CRM_VERSIONS);
        assertThat(unexpectedVersions)
                .as("No unexpected CRM versions should appear in flyway_schema_history")
                .isEmpty();

        assertThat(actualCrmVersions)
                .as("Number of CRM versions in history must match expected count (%d)",
                        EXPECTED_CRM_VERSIONS.size())
                .hasSize(EXPECTED_CRM_VERSIONS.size());

        for (int i = 0; i < EXPECTED_CRM_VERSIONS.size(); i++) {
            assertThat(actualCrmVersions.get(i))
                    .as("CRM version at position %d must be %s", i, EXPECTED_CRM_VERSIONS.get(i))
                    .isEqualTo(EXPECTED_CRM_VERSIONS.get(i));
        }
    }

    @Test
    void flywayHistoryContainsNoDuplicateVersions() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        Long duplicateCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM (" +
                        "  SELECT version FROM flyway_schema_history " +
                        "  WHERE version IS NOT NULL AND success = TRUE " +
                        "  GROUP BY version HAVING COUNT(*) > 1" +
                        ") duplicates",
                Long.class);

        assertThat(duplicateCount)
                .as("No duplicate versions should exist in flyway_schema_history")
                .isZero();
    }

    @Test
    void flywayHistoryLatestVersionMatchesExpected() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        String latestVersion = jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history " +
                        "WHERE success = TRUE AND version IS NOT NULL " +
                        "ORDER BY installed_rank DESC LIMIT 1",
                String.class);

        assertThat(latestVersion)
                .as("Latest Flyway version must be %s",
                        EXPECTED_CRM_VERSIONS.get(EXPECTED_CRM_VERSIONS.size() - 1))
                .isEqualTo(EXPECTED_CRM_VERSIONS.get(EXPECTED_CRM_VERSIONS.size() - 1));
    }

    @Test
    void allFlywayMigrationsSuccessful() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        Long failedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = FALSE",
                Long.class);

        assertThat(failedCount)
                .as("All Flyway migrations must have succeeded")
                .isZero();
    }

    @Test
    void flywayHistoryTotalMigrationCountIncludesAllCrmVersions() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        Long actualCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE",
                Long.class);

        long minimumExpected = EXPECTED_CRM_VERSIONS.size() + 1;
        assertThat(actualCount)
                .as("Total successful migrations must be >= %d (at least %d CRM + baseline)",
                        minimumExpected, EXPECTED_CRM_VERSIONS.size())
                .isGreaterThanOrEqualTo(minimumExpected);
    }

    private Flyway flyway(MigrationVersion target) {
        var configuration = Flyway.configure()
                .dataSource(MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    private JdbcTemplate jdbc() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        dataSource.setDriverClassName("org.postgresql.Driver");
        return new JdbcTemplate(dataSource);
    }

    private int compareVersions(String v1, String v2) {
        String[] parts1 = v1.split("\\.");
        String[] parts2 = v2.split("\\.");
        int len = Math.max(parts1.length, parts2.length);
        for (int i = 0; i < len; i++) {
            int p1 = i < parts1.length ? Integer.parseInt(parts1[i]) : 0;
            int p2 = i < parts2.length ? Integer.parseInt(parts2[i]) : 0;
            if (p1 != p2) return Integer.compare(p1, p2);
        }
        return 0;
    }
}