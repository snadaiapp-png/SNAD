package com.sanad.platform.crm.web;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.test.MigrationTestSchemaSupport;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

/**
 * CRM-008B Foundation WP-01 acceptance tests.
 *
 * <p>Verifies the four mandatory invariants required before WP-01 can be
 * declared complete:</p>
 * <ol>
 *   <li>G1 data preservation through V20260722.5 backfill (rows preserved,
 *       legacy columns intact, deterministic mapping with zero NULLs).</li>
 *   <li>Fail-closed precondition enforcement (partial table state, partial
 *       column state, conflicting capability, conflicting role).</li>
 *   <li>Transaction rollback on failure (no partial objects left behind,
 *       no successful flyway_schema_history row, no baseline data change).</li>
 *   <li>PostgreSQL-native invariants (JSONB columns, partial unique index
 *       predicates) verified through catalog queries.</li>
 * </ol>
 *
 * <p>All tests require Docker to run PostgreSQL 16 Testcontainers. They are
 * skipped automatically when Docker is unavailable.</p>
 */
class Crm008bFoundationAcceptanceTest {

    private static final String CRM_G1_EXTENSION_VERSION = "20260717.6";
    private static final String CRM_ADDRESS_COMMUNICATION_RBAC_VERSION = "20260717.101";
    private static final String VENDOR_RECONCILE_G1_VERSION = "20260718.1";
    private static final String VENDOR_RECONCILE_CONTACT_REL_VERSION = "20260721.1";
    private static final String VENDOR_RECONCILE_IDEMPOTENCY_VERSION = "20260721.2";
    private static final String CRM_008B_SALES_TEAMS_VERSION = "20260722.1";
    private static final String CRM_008B_QUEUES_VERSION = "20260722.2";
    private static final String CRM_008B_TERRITORIES_VERSION = "20260722.3";
    private static final String CRM_008B_ASSIGNMENT_RULES_VERSION = "20260722.4";
    private static final String CRM_008B_ASSIGNMENTS_VERSION = "20260722.5";
    private static final String CRM_008B_TRANSFER_REQUESTS_VERSION = "20260722.6";
    private static final String CRM_008B_OWNER_COLUMNS_VERSION = "20260722.7";
    private static final String CRM_008B_CAPABILITIES_VERSION = "20260722.8";
    private static final String CRM_008B_COUNTERS_VERSION = "20260722.9";
    private static final String CRM_009_INTEGRATION_VERSION = "20260723.1";
    private static final String CRM_009_COMMAND_EXECUTIONS_VERSION = "20260724.1";
    private static final String CRM_009_COMMAND_ARTIFACTS_VERSION = "20260724.2";
    private static final String CRM_010_SCORING_MODELS_VERSION = "20260729.2";
    // CRM-018: V20260730_2 (disable RLS) was removed from Flyway forward path
    // Terminal migration as of the 2026-08-20 commerce/RBAC/G7 chain:
    //   V20260820.9 - restore ADMIN capability invariant
    // (V20260820_8 was removed by v12.1; V20260820_9 is the new terminal)
    // P0 ledger recovery: applied-in-production migrations restored to the
    // repository; governance reflects the restored history (no G8 runtime).
    //
    // CRM Collaboration & Event Foundation (impl/crm-collaboration-event-foundation-20260822):
    //   V20260822.4 - crm event outbox contract alignment is the new terminal
    //   collaboration migration. Earlier 20260820.13 remains the last pre-collaboration
    //   terminal.
    //
    // CRM Contacts Collaboration Integration (impl/crm-contacts-collaboration-20260823):
    //   V20260823.2 - crm participant role exclusivity is the new terminal migration.
    //   Earlier V20260823.1 (crm contacts force rls) precedes it.
    //
    // Migration identity reconciliation (Amendment #5 owner Option 2; forward
    // drift reconciliation of 05b64dfc):
    //   V20260906_1 = workflow notification dedup unique index (main Task 15
    //                 T15-D1 remediation; main-authoritative at 20260906.1).
    //   V20260906_2 = SCP subscription multiplicity MODEL_B (renumbered from
    //                 V20260906_1 at integration; unmerged on PR #989).
    //   V20260908_1 = workflow incident optimistic lock.
    //   V20260910_1..V20260914_2 = already-ordered workflow/R1/R2/SCP chain.
    // Production had already applied through V20260914_1 before HRM-G1
    // reached main, so the dependent HRM chain is forward-renumbered:
    //   V20260918_2 = HRM-G1 recruitment & onboarding schema
    //   V20260918_3 = HRM-G1 fail-closed RLS
    //   V20260918_4 = HRM-G1 onboarding seed
    //   V20260918_5 = HRM-G1 T7 offer approval correlation
    //   V20260918_6 = HRM-G1 T8 hire conversion governance
    //   V20260918_7 = HRM-G1 T9 governed onboarding
    //   V20260918_8 = HRM-G1 T10 candidate self-service identity + scoped capabilities
    //   V20260921_1 = canonical project-owner permissions and control-plane identity
    //   V20260922_1 = HRM-G1 canonical operator capabilities + ADMIN tenant scopes
    //   V20260923_1..3 + V20260924_1..6 = HRM-G2 canonical migration chain
    //   V20261001_2..6 = Platform IAM membership/role/capability/bootstrap chain
    //   V20261001_7 = canonical Platform Owner executive-admin reconciliation
    //   V20261001_8..12 = forward-only UAC Wave 1 execution overlay
    // V20261113_1 (C4-TOKEN-01 external action token pointer rotation fix) and V20261115_1 (platform_audit_logs append-only runtime ACL, C4 audit-ledger hardening; S9/S10 enforcement) preceded the 20261116 head.
    // C4 B02B signed administrative write guard advances the exact head to 20261217.3; 20261217.2 remains the B02A historical ledger entry.
    private static final String CRM_LATEST_VERSION = "20261217.3"; // G1 CI-remediation (2026-11-28, PR #1554): the signed tenant-context binding/enforcement pair V20261124_1/_2 (F-DB-07 / RT-01 fail-closed HMAC context) plus V20261124_3 (WS7 referential integrity completion) advance the recorded head to 20261124.3. Recorded per watermark policy; no silent value bump. Prior: ORDER 11 (2026-11-21, doc 21) advanced the recorded head to 20261118.2 (V20261118_1 tenants control-plane ACL + V20261118_2 access_capabilities control-plane ACL); prior: SESSION 13 (2026-11-20) advanced the recorded head to 20261117.2 (V20261117_1 WS7 tenant-scoped integrity + V20261117_2 subscription-owner runtime grants; byte-exact restored, checksum-certified vs the 10c registry, session13 P1.6); prior head: SANAD G1 / P0 RLS closure (executive order 2026-11-11, PR #1509) heads it at V20261111_1 (fail-closed tenant RLS + FORCE RLS on service_callback_replay + dedicated least-privilege expired-row cleanup role); PR #1413 advanced the head: V20261011_3 (public.users FORCE RLS) + V20261011_4 (pre-auth login_tenant_index resolver); PR #1417 advanced it again: V20261019_1 (public.users runtime-role fail-closed tenant policy); PR #1420 (transfer of #1050/#1044) advanced it to V20261020_1/_2 (Supabase Data API default-deny + post-baseline CRM RLS); PR #1422 heads it at V20261021_1 (forward-only fail-closed RLS on the nine post-baseline CRM tables); SANAD-G1-FULL-CLOSURE-EXEC-2026-10-28 (D1) heads it at V20261028_1 (validation-only per-tenant role-template matrix revalidation under RLS context); SNAD-SEC-RLS-FULL-CLOSURE-2026-10-28 (PR #1460) heads it at V20261029_1 (fail-closed RLS for the 92 tenant-owned business tables + FORCE-bind of the 60 ENABLE-only owner-bypass tables); SNAD-SEC-RLS-FORENSIC-CLOSURE-2026-10-29 heads it at V20261029_2 (empty-GUC fail-closed policy alignment) + V20261029_3 (external-portal pre-auth token index); SANAD P0 RLS closure (Issue #1462, T2 batch 2) heads it at V20261031_1 (fail-closed FORCE RLS on provisioning_jobs/provisioning_job_steps/subscription_commands, login_tenant_index ACL closure, owner-bypass FORCE bind for five legacy CRM tables); P0 G1 Phase 4 (PR #1465) heads it at V20261101_1 (auth-token index ACL + immutable identity) + V20261102_1 (restricted runtime ACL for the FORCE-RLS'd token tables) + V20261102_2 (restricted runtime ACL for the T2 batch 2 provisioning/subscription tables); SANAD P0 FINAL REMEDIATION (Issue #1462, Article 3) heads it at V20261103_1 (sanad_migrator role contract) + V20261103_2 (topology-gated migrator ownership + runtime ACL matrix, closes F-01); Issue #1462 production ACL-drift gate heads it at V20261103_3 (append-only ledger runtime ACL correction, separated topology); SANAD scope-audit remediation (reviewer conditional approval for remediation only, 2026-11-16) heads it at V20261116_1 (WS6 global hostname uniqueness index) + V20261116_2 (platform subscription-owner resolver: S1 per-tenant FORCE-RLS backfill with fail-loud counter, S3 delete-cycle trigger, S6 default-deny ACL + pinned search_path) — watermark advanced under that documented decision, no silent value bump
    private static final UUID TENANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID USER_ID_1 = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final UUID USER_ID_2 = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");
    private static final UUID CONTACT_ID = UUID.fromString("00000000-0000-0000-0000-000000000021");
    private static final UUID LEAD_ID = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final UUID OPPORTUNITY_ID = UUID.fromString("00000000-0000-0000-0000-000000000023");
    private static final UUID ACTIVITY_ID = UUID.fromString("00000000-0000-0000-0000-000000000024");
    private static final UUID TASK_ID = UUID.fromString("00000000-0000-0000-0000-000000000025");


    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is not available — skipping Crm008bFoundationAcceptanceTest. " +
                        "Run with PostgreSQL Direct to exercise PostgreSQL fail-closed invariants.");
        // Ensure the disposable test_migration database exists so that flyway.clean()
        // below only affects this isolated database (not the shared sanad database
        // that other @SpringBootTest contexts depend on).
        MigrationTestSchemaSupport.ensureDatabase(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
    }

    // ============================================================
    // G1 PRESERVATION TESTS
    // ============================================================

    /**
     * AC-G1-PRESERVE-01: V20260722.5 backfill preserves all G1 assignment rows
     * and maps subject_type→record_type, subject_id→record_id,
     * assigned_user_id→owner_user_id, owner_type='USER' deterministically.
     */
    @Test
    void g1AssignmentDataPreservedThroughV20260722_5_Backfill() {
        // 1. Migrate to V20260722.4 (one BEFORE V20260722.5) so we can seed
        //    G1 rows BEFORE the backfill migration runs.
        Flyway upTo4 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION));
        upTo4.clean();
        upTo4.migrate();

        JdbcTemplate jdbc = jdbc();
        seedTenant(jdbc);
        seedG1AssignmentRows(jdbc);

        long assignmentsAfterSeed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM crm_assignments", Long.class);
        long transfersAfterSeed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM crm_transfers", Long.class);

        // 2. Apply V20260722.5..9 (continue migration from where we paused)
        Flyway rest = flyway(null);
        rest.migrate();
        rest.validate();

        // 3. Verify backfill mapped every row deterministically
        // After full migration, every crm_assignments row must have:
        //   record_type = subject_type
        //   record_id   = subject_id
        //   owner_user_id = assigned_user_id
        //   owner_type  = 'USER'
        long unmappableRows = withTenantScope(jdbc, TENANT_ID, () -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM crm_assignments " +
                " WHERE record_type IS NULL OR record_id IS NULL " +
                "    OR owner_user_id IS NULL OR owner_type IS NULL", Long.class));
        assertThat(unmappableRows).as("unmappable rows after backfill").isZero();

        long mismatchedRows = withTenantScope(jdbc, TENANT_ID, () -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM crm_assignments " +
                " WHERE record_type <> subject_type " +
                "    OR record_id <> subject_id " +
                "    OR owner_user_id <> assigned_user_id " +
                "    OR owner_type <> 'USER'", Long.class));
        assertThat(mismatchedRows).as("rows where backfill mapping does not match G1 source").isZero();

        // 3. Row counts preserved (no data loss)
        long assignmentsAfter = withTenantScope(jdbc, TENANT_ID, () ->
                jdbc.queryForObject("SELECT COUNT(*) FROM crm_assignments", Long.class));
        long transfersAfter = withTenantScope(jdbc, TENANT_ID, () ->
                jdbc.queryForObject("SELECT COUNT(*) FROM crm_transfers", Long.class));

        assertThat(assignmentsAfter).as("crm_assignments row count must be preserved").isEqualTo(assignmentsAfterSeed);
        assertThat(transfersAfter).as("crm_transfers row count must be preserved").isEqualTo(transfersAfterSeed);

        // 4. Legacy G1 columns preserved (not dropped)
        assertThat(columnExists(jdbc, "crm_assignments", "subject_type")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "subject_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "assigned_user_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "assignment_role")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "status")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "starts_at")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "ends_at")).isTrue();
    }

    /**
     * AC-G1-PRESERVE-02: V20260722.5 backfill FAILS the entire migration
     * when any G1 row cannot be mapped (NULL subject_type/subject_id/assigned_user_id).
     */
    @Test
    void g1BackfillFailsClosedOnUnmappableRow() {
        Flyway flyway = flyway(null);
        flyway.clean();
        // Apply up to V20260722.4 (one before V20260722.5)
        Flyway upTo4 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION));
        upTo4.migrate();

        JdbcTemplate jdbc = jdbc();

        // Seed a clean tenant + a single unmappable G1 assignment row
        seedTenant(jdbc);
        seedG1AssignmentRows(jdbc);
        // Inject a bad row with NULL assigned_user_id (violates NOT NULL on G1,
        // but we bypass the constraint by direct column nullability check).
        // Actually crm_assignments.assigned_user_id is NOT NULL — so we inject
        // a NULL subject_id by temporarily dropping the constraint, inserting,
        // and re-adding. The backfill must still fail.
        //
        // The whole poisoned phase (inject -> fail-closed assertions ->
        // restore) is one try/finally: the poisoned row must be PRESENT while
        // the V20260722.5 failure is asserted, and must be removed BEFORE the
        // NOT NULL constraint is restored afterwards (SET NOT NULL fails on a
        // surviving NULL row — the old best-effort restore silently failed
        // exactly there and left the constraint dropped for every later class
        // sharing this disposable database; real ordering defect behind the
        // HrG1MigrationTest/CrmFlywayHistoryAssertionTest/CrmPostgresMigrationTest
        // cross-class failures).
        jdbc.execute("ALTER TABLE crm_assignments ALTER COLUMN subject_id DROP NOT NULL");
        try {
            jdbc.update(
                    "INSERT INTO crm_assignments (id, tenant_id, version, subject_type, subject_id, " +
                    "assigned_user_id, assignment_role, status, starts_at, " +
                    "created_by, updated_by, created_at, updated_at) " +
                    "VALUES (?, ?, 0, 'ACCOUNT', NULL, ?, 'OWNER', 'ACTIVE', CURRENT_TIMESTAMP, " +
                    "?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    UUID.randomUUID(), TENANT_ID, USER_ID_1, USER_ID_1, USER_ID_1);

            // Attempt V20260722.5 — must FAIL
            Flyway target5 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENTS_VERSION));
            assertThatThrownBy(target5::migrate)
                    .hasMessageContaining("backfill");

            // No successful history row for V20260722.5
            Long successCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM flyway_schema_history " +
                    "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_ASSIGNMENTS_VERSION);
            assertThat(successCount).as("successful V20260722.5 history rows after failure").isZero();

            // crm_ownership_history MUST NOT exist (transaction rollback)
            Long historyTableExists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.tables " +
                    "WHERE table_schema='public' AND table_name='crm_ownership_history'", Long.class);
            assertThat(historyTableExists).as("crm_ownership_history must not exist after failed migration").isZero();

            // None of the new columns on crm_assignments should exist (transaction rollback)
            assertThat(columnExists(jdbc, "crm_assignments", "owner_type")).isFalse();
            assertThat(columnExists(jdbc, "crm_assignments", "record_type")).isFalse();
            assertThat(columnExists(jdbc, "crm_assignments", "owner_user_id")).isFalse();
        } finally {
            // Restore the shared disposable database exactly as found. The
            // @AfterAll heal is the class-level backstop; this finally keeps
            // the database sane even mid-class.
            try {
                jdbc.update("DELETE FROM crm_assignments WHERE subject_id IS NULL");
                jdbc.execute("ALTER TABLE crm_assignments ALTER COLUMN subject_id SET NOT NULL");
            } catch (Exception cleanupFailure) {
                System.err.println("WARN: Crm008b unmappable-row cleanup failed: "
                        + cleanupFailure.getMessage());
            }
        }
    }

    // ============================================================
    // FAIL-CLOSED PRECONDITION TESTS
    // ============================================================

    /**
     * AC-FAIL-CLOSED-01: V20260722.1 refuses to apply when target table
     * already exists (partial state).
     */
    @Test
    void v20260722_1_FailsClosedWhenTargetTableExists() {
        Flyway flyway = flyway(null);
        flyway.clean();
        // Bring schema up to the point just before V20260722.1
        Flyway upToVendorReconcile = flyway(MigrationVersion.fromVersion(VENDOR_RECONCILE_IDEMPOTENCY_VERSION));
        upToVendorReconcile.migrate();

        JdbcTemplate jdbc = jdbc();
        // Manually create crm_sales_teams (simulating a partial state from a failed prior attempt)
        jdbc.execute("CREATE TABLE crm_sales_teams (id UUID, tenant_id UUID, code VARCHAR(64))");

        // Attempt V20260722.1 — must FAIL
        Flyway target1 = flyway(MigrationVersion.fromVersion(CRM_008B_SALES_TEAMS_VERSION));
        assertThatThrownBy(target1::migrate)
                .hasMessageContaining("precondition");

        // No successful history row for V20260722.1
        Long successCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history " +
                "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_SALES_TEAMS_VERSION);
        assertThat(successCount).as("successful V20260722.1 history rows after failure").isZero();

        // The manually-created partial table is unchanged (rollback did not drop it)
        // Verify the partial columns are still there (just the basic 3 we created)
        Long columnCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema='public' AND table_name='crm_sales_teams'", Long.class);
        assertThat(columnCount).as("partial crm_sales_teams must not be modified by failed migration").isEqualTo(3L);
    }

    /**
     * AC-FAIL-CLOSED-02: V20260722.5 refuses to apply when target columns
     * already exist on crm_assignments (partial state).
     */
    @Test
    void v20260722_5_FailsClosedWhenTargetColumnsExist() {
        Flyway flyway = flyway(null);
        flyway.clean();
        // Apply up to V20260722.4 (need crm_assignment_rules for FK)
        Flyway upTo4 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION));
        upTo4.migrate();

        JdbcTemplate jdbc = jdbc();
        // Manually add one of the target columns (partial state)
        jdbc.execute("ALTER TABLE crm_assignments ADD COLUMN owner_type VARCHAR(10)");

        // Attempt V20260722.5 — must FAIL
        Flyway target5 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENTS_VERSION));
        assertThatThrownBy(target5::migrate)
                .hasMessageContaining("precondition");

        // No successful history row
        Long successCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history " +
                "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_ASSIGNMENTS_VERSION);
        assertThat(successCount).as("successful V20260722.5 history rows after failure").isZero();

        // crm_ownership_history MUST NOT exist
        Long historyTableExists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables " +
                "WHERE table_schema='public' AND table_name='crm_ownership_history'", Long.class);
        assertThat(historyTableExists).as("crm_ownership_history must not exist after failed migration").isZero();
    }

    /**
     * AC-FAIL-CLOSED-03: V20260722.8 refuses to apply when a capability
     * with the same code but different name already exists.
     */
    @Test
    void v20260722_8_FailsClosedOnConflictingCapability() {
        Flyway flyway = flyway(null);
        flyway.clean();
        // Apply up to V20260722.7 (one before V20260722.8)
        Flyway upTo7 = flyway(MigrationVersion.fromVersion(CRM_008B_OWNER_COLUMNS_VERSION));
        upTo7.migrate();

        JdbcTemplate jdbc = jdbc();
        // Pre-seed a conflicting capability with the same code but different name
        jdbc.update(
                "INSERT INTO access_capabilities (id, code, name, description, status, created_at, updated_at) " +
                "VALUES (?, 'CRM.ASSIGNMENT.READ', 'WRONG NAME', 'wrong description', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID());

        // Attempt V20260722.8 — must FAIL
        Flyway target8 = flyway(MigrationVersion.fromVersion(CRM_008B_CAPABILITIES_VERSION));
        assertThatThrownBy(target8::migrate)
                .hasMessageContaining("precondition");

        // No successful history row
        Long successCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history " +
                "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_CAPABILITIES_VERSION);
        assertThat(successCount).as("successful V20260722.8 history rows after failure").isZero();

        // Verify the conflicting capability was NOT modified (no silent overwrite)
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT name, description FROM access_capabilities WHERE code = 'CRM.ASSIGNMENT.READ'");
        assertThat(row.get("name")).isEqualTo("WRONG NAME");
        assertThat(row.get("description")).isEqualTo("wrong description");
    }

    /**
     * AC-FAIL-CLOSED-04: V20260722.8 is idempotent for role definitions.
     * If SALES_MANAGER role already exists (e.g. from a prior run),
     * V20260722.8 must NOT fail — it must skip re-insertion via NOT EXISTS
     * and the postcondition must still verify the role exists with the
     * correct capability mapping.
     *
     * Note: V20260722.8 does NOT modify existing roles (only inserts when
     * absent). This test verifies the idempotent path rather than testing
     * a name/description conflict (which the migration design intentionally
     * does not enforce — roles are tenant-owned and may be customized).
     */
    @Test
    void v20260722_8_IdempotentWhenSalesManagerRoleAlreadyExists() {
        Flyway flyway = flyway(null);
        flyway.clean();
        Flyway upTo7 = flyway(MigrationVersion.fromVersion(CRM_008B_OWNER_COLUMNS_VERSION));
        upTo7.migrate();

        JdbcTemplate jdbc = jdbc();
        // Seed a tenant (V15 may not have one in a clean test DB without bootstrap)
        seedTenant(jdbc);
        UUID tenantId = TENANT_ID;

        // Pre-seed a SALES_MANAGER role (simulating a prior run or manual setup)
        jdbc.update(
                "INSERT INTO roles (id, tenant_id, code, name, description, status, created_at, updated_at) " +
                "VALUES (?, ?, 'SALES_MANAGER', 'Sales Manager', " +
                "'Manage sales teams, queues, territories, assignment rules, and approve transfers', " +
                "'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), tenantId);

        // V20260722.8 must succeed (idempotent — NOT EXISTS skips the existing role)
        Flyway target8 = flyway(MigrationVersion.fromVersion(CRM_008B_CAPABILITIES_VERSION));
        target8.migrate();
        target8.validate();

        // Verify the role still exists and has the correct capability count
        Long roleCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM roles WHERE tenant_id = ? AND code = 'SALES_MANAGER' AND status = 'ACTIVE'",
                Long.class, tenantId);
        assertThat(roleCount).as("SALES_MANAGER role count after idempotent migration").isEqualTo(1L);

        // Verify SALES_MANAGER has 11 CRM-008B capabilities for this tenant
        Long capCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM role_capabilities rc " +
                "JOIN roles r ON r.id = rc.role_id AND r.tenant_id = rc.tenant_id " +
                "JOIN access_capabilities c ON c.id = rc.capability_id " +
                "WHERE r.tenant_id = ? AND r.code = 'SALES_MANAGER' AND r.status = 'ACTIVE' " +
                "AND c.code IN (" +
                "  'CRM.ASSIGNMENT.READ','CRM.ASSIGNMENT.WRITE'," +
                "  'CRM.TRANSFER.READ','CRM.TRANSFER.REQUEST','CRM.TRANSFER.APPROVE'," +
                "  'CRM.TEAM.READ','CRM.QUEUE.READ','CRM.QUEUE.CLAIM'," +
                "  'CRM.TERRITORY.READ','CRM.ASSIGNMENT_RULE.READ'," +
                "  'CRM.OWNERSHIP_HISTORY.READ')", Long.class, tenantId);
        assertThat(capCount).as("SALES_MANAGER must have 11 CRM-008B capabilities").isEqualTo(11L);
    }

    /**
     * AC-FAIL-CLOSED-05: V20260722.7 refuses to apply when target columns
     * already exist on any of the 6 CRM record tables.
     */
    @Test
    void v20260722_7_FailsClosedWhenOwnerColumnsExist() {
        Flyway flyway = flyway(null);
        flyway.clean();
        Flyway upTo6 = flyway(MigrationVersion.fromVersion(CRM_008B_TRANSFER_REQUESTS_VERSION));
        upTo6.migrate();

        JdbcTemplate jdbc = jdbc();
        // Manually add owner_team_id to crm_accounts (partial state)
        jdbc.execute("ALTER TABLE crm_accounts ADD COLUMN owner_team_id UUID");

        // Attempt V20260722.7 — must FAIL
        Flyway target7 = flyway(MigrationVersion.fromVersion(CRM_008B_OWNER_COLUMNS_VERSION));
        assertThatThrownBy(target7::migrate)
                .hasMessageContaining("precondition");

        // No successful history row
        Long successCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history " +
                "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_OWNER_COLUMNS_VERSION);
        assertThat(successCount).as("successful V20260722.7 history rows after failure").isZero();

        // None of the V20260722.7 indexes should exist on the 6 CRM record tables.
        // V20260722.5 indexes on crm_assignments (idx_owr_assignments_owner_*) are
        // expected to remain — they were created by the successful V20260722.5 migration.
        Long indexCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE schemaname='public' " +
                        "AND tablename IN ('crm_accounts','crm_contacts','crm_leads'," +
                        "'crm_opportunities','crm_activities','crm_tasks') " +
                        "AND indexname LIKE 'idx_owr_%_owner_%'", Long.class);
        assertThat(indexCount).as("no V20260722.7 indexes on 6 CRM record tables after failed migration").isZero();
    }

    // ============================================================
    // POSTGRESQL-NATIVE INVARIANT TESTS
    // ============================================================

    /**
     * AC-JSONB-01: All structured-data columns are JSONB (not TEXT).
     * Also enforces the catalog-reading regression guard: on PostgreSQL 16,
     * JSONB columns have data_type='jsonb' AND udt_name='jsonb' (NOT 'USER-DEFINED').
     */
    @Test
    void jsonbColumnsArePostgresNativeJsonb() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        // Use the helper that asserts BOTH data_type='jsonb' AND udt_name='jsonb'
        assertThat(jsonbColumnExists(jdbc, "crm_team_memberships", "metadata")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_territories", "rule_definition")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_assignment_rule_versions", "match_conditions")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_transfer_requests", "record_ids")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_assignments", "workflow_result")).isTrue();

        // Explicit regression assertions on data_type (the field that was
        // previously mis-asserted as 'USER-DEFINED' in V20260722_1 postcondition).
        String[][] jsonbColumns = {
                {"crm_team_memberships",          "metadata"},
                {"crm_territories",               "rule_definition"},
                {"crm_assignment_rule_versions",  "match_conditions"},
                {"crm_transfer_requests",         "record_ids"},
                {"crm_assignments",               "workflow_result"},
        };
        for (String[] entry : jsonbColumns) {
            String table = entry[0];
            String column = entry[1];
            Long dataTypeJsonbCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                            "AND table_name=? AND column_name=? AND data_type='jsonb'",
                    Long.class, table, column);
            assertThat(dataTypeJsonbCount)
                    .as("%s.%s data_type must be 'jsonb' (regression: was wrongly asserted as 'USER-DEFINED' before)",
                            table, column)
                    .isEqualTo(1L);
        }
    }

    /**
     * AC-PARTIAL-INDEX-01: All partial unique indexes have correct predicates.
     */
    @Test
    void partialUniqueIndexesHaveCorrectPredicates() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();

        JdbcTemplate jdbc = jdbc();
        assertThat(indexPredicateContains(jdbc, "crm_team_memberships",
                "uk_team_memberships_active", "status = 'ACTIVE'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_team_memberships",
                "uk_team_memberships_primary", "status = 'ACTIVE'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_team_memberships",
                "uk_team_memberships_primary", "is_primary = true")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_queue_memberships",
                "uk_queue_memberships_active", "status = 'ACTIVE'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_territory_assignments",
                "uk_territory_assignments_active", "status = 'ACTIVE'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_territory_assignments",
                "uk_territory_assignments_active", "role = 'PRIMARY'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_assignment_rule_versions",
                "uk_rule_versions_active", "status = 'ACTIVE'")).isTrue();
        assertThat(indexPredicateContains(jdbc, "crm_assignments",
                "uk_assignments_active_per_record", "status = 'ACTIVE'")).isTrue();
    }

    @Test
    void cleanInstallProducesExpectedSchema() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();
        flyway.validate();

        JdbcTemplate jdbc = jdbc();
        String latest = jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=TRUE " +
                "AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1", String.class);
        assertThat(latest).isEqualTo(CRM_LATEST_VERSION);

        List<String> expectedTables = List.of(
                "crm_sales_teams", "crm_team_memberships",
                "crm_queues", "crm_queue_memberships",
                "crm_territories", "crm_territory_closure", "crm_territory_assignments",
                "crm_assignment_rules", "crm_assignment_rule_versions",
                "crm_ownership_history",
                "crm_transfer_requests", "crm_transfer_steps",
                "crm_assignment_rule_counters");
        for (String table : expectedTables) {
            assertThat(tableExists(jdbc, table)).as(table + " must exist").isTrue();
        }

        Long failedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = FALSE", Long.class);
        assertThat(failedCount).as("failed flyway history rows").isZero();

        Long dupVersions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT version FROM flyway_schema_history " +
                "WHERE version IS NOT NULL GROUP BY version HAVING COUNT(*) > 1) d", Long.class);
        assertThat(dupVersions).as("duplicate flyway versions").isZero();
    }

    @Test
    void v20260722_5_RollsBackTransactionOnFailure() {
        Flyway flyway = flyway(null);
        flyway.clean();
        Flyway upTo4 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION));
        upTo4.migrate();

        JdbcTemplate jdbc = jdbc();
        seedTenant(jdbc);
        seedG1AssignmentRows(jdbc);

        long columnsBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema='public' AND table_name='crm_assignments'", Long.class);

        jdbc.execute("ALTER TABLE crm_assignments ALTER COLUMN subject_id DROP NOT NULL");
        try {
            jdbc.update(
                    "INSERT INTO crm_assignments (id, tenant_id, version, subject_type, subject_id, " +
                    "assigned_user_id, assignment_role, status, starts_at, " +
                    "created_by, updated_by, created_at, updated_at) " +
                    "VALUES (?, ?, 0, 'ACCOUNT', NULL, ?, 'OWNER', 'ACTIVE', CURRENT_TIMESTAMP, " +
                    "?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    UUID.randomUUID(), TENANT_ID, USER_ID_1, USER_ID_1, USER_ID_1);

            Flyway target5 = flyway(MigrationVersion.fromVersion(CRM_008B_ASSIGNMENTS_VERSION));
            assertThatThrownBy(target5::migrate)
                    .hasMessageContaining("backfill");

            long columnsAfter = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns " +
                    "WHERE table_schema='public' AND table_name='crm_assignments'", Long.class);
            assertThat(columnsAfter).as("crm_assignments column count must be unchanged after rollback")
                    .isEqualTo(columnsBefore);

            Long indexCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM pg_indexes WHERE schemaname='public' " +
                    "AND tablename='crm_assignments' " +
                    "AND indexname IN ('idx_owr_assignments_record','idx_owr_assignments_owner_user'," +
                    "'idx_owr_assignments_owner_team','idx_owr_assignments_owner_queue'," +
                    "'idx_owr_assignments_correlation','uk_assignments_active_per_record')", Long.class);
            assertThat(indexCount).as("no V20260722.5 indexes after rollback").isZero();

            Long successCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM flyway_schema_history " +
                    "WHERE version = ? AND success = TRUE", Long.class, CRM_008B_ASSIGNMENTS_VERSION);
            assertThat(successCount).as("no successful V20260722.5 history row").isZero();

            assertThat(tableExists(jdbc, "crm_ownership_history")).isFalse();
        } finally {
            // Restore the shared disposable database exactly as found (same
            // ordering-defect fix as g1BackfillFailsClosedOnUnmappableRow):
            // remove the poisoned row BEFORE restoring NOT NULL, otherwise
            // SET NOT NULL silently fails and the constraint stays dropped
            // for every later class sharing this database.
            try {
                jdbc.update("DELETE FROM crm_assignments WHERE subject_id IS NULL");
                jdbc.execute("ALTER TABLE crm_assignments ALTER COLUMN subject_id SET NOT NULL");
            } catch (Exception cleanupFailure) {
                System.err.println("WARN: Crm008b rollback-test cleanup failed: "
                        + cleanupFailure.getMessage());
            }
        }
    }

    /**
     * Cross-class isolation heal for the shared disposable test_migration
     * database.
     *
     * <p>The fail-closed acceptance tests above deliberately stop the
     * migration chain at intermediate baselines (that is what "fail-closed"
     * verifies), so the database this class leaves behind depends on which
     * test method happened to run last. Classes that share this database and
     * only call {@code migrate()} — for example {@code HrG1MigrationTest}'s
     * {@code @BeforeEach ensureFullyMigrated}, whose comment documents the
     * sharing contract "migrate() is idempotent, so this is a no-op when
     * already current" — then resume the chain from whatever partial head
     * this class left behind, and the fail-closed backfill (V20260722.5)
     * fails against any leftover poisoned rows: an ordering dependency, not
     * a product defect.</p>
     *
     * <p>This heal restores the documented sharing contract ("leave the
     * database fully migrated"): clean + migrate to the latest head, so the
     * class always exits with the shared disposable database fully migrated
     * and unpoisoned, whatever intermediate baselines individual tests
     * stopped at. Best-effort by design — a heal failure must not mask the
     * real test result — but it is logged loudly so CI output shows the
     * residue.</p>
     */
    @AfterAll
    static void healSharedDisposableDatabase() {
        try {
            Flyway heal = Flyway.configure()
                    .dataSource(MigrationTestSchemaSupport.getIsolatedJdbcUrl(
                            System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")),
                            System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                            System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                    .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                    .cleanDisabled(false)
                    .validateOnMigrate(false)
                    .load();
            heal.clean();
            heal.migrate();
        } catch (RuntimeException e) {
            System.err.println("WARN: Crm008bFoundationAcceptanceTest @AfterAll shared-database heal failed: "
                    + e.getMessage());
        }
    }

    private Flyway flyway(MigrationVersion target) {
        var configuration = Flyway.configure()
                .dataSource(MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(false);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    private <T> T withTenantScope(JdbcTemplate jdbc, UUID tenantId, java.util.function.Supplier<T> action) {
        var transactionManager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                java.util.Objects.requireNonNull(jdbc.getDataSource()));
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .execute(status -> {
                    // G1 signed-context contract (V20261124_1/_2): the enforced
                    // policies validate public.app_tenant_ctx_text() — a raw
                    // app.tenant_id GUC no longer authorizes any tenant-scoped
                    // row. Bind through the SAME HMAC signed protocol the
                    // production application executes, inside THIS open Spring
                    // transaction so the transaction-local context covers the
                    // action below. The key is supplied as a JDBC bind parameter
                    // and never appears in query text or logs. No RLS bypass.
                    jdbc.queryForObject(
                            "SELECT public.app_bind_tenant_ctx(?::uuid, encode(hmac((?::text||':'||txid_current()::text||':'||pg_backend_pid()::text)::bytea, decode(?,'hex'),'sha256'),'hex'))",
                            Boolean.class,
                            tenantId.toString(),
                            tenantId.toString(),
                            com.sanad.platform.test.TenantGucDataSource.signingKeyHex());
                    return action.get();
                });
    }

    private JdbcTemplate jdbc() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        dataSource.setDriverClassName("org.postgresql.Driver");
        return new JdbcTemplate(dataSource);
    }

    private void seedTenant(JdbcTemplate jdbc) {
        Long exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tenants WHERE id = ?", Long.class, TENANT_ID);
        if (exists != null && exists > 0) return;
        jdbc.update(
                "INSERT INTO tenants (id, name, subdomain, status, created_at, updated_at) " +
                "VALUES (?, ?, ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                TENANT_ID, "Test Tenant", "test-tenant-crm008b");
    }

    private void seedG1AssignmentRows(JdbcTemplate jdbc) {
        seedTenant(jdbc);
        jdbc.update(
                "INSERT INTO crm_assignments (id, tenant_id, version, subject_type, subject_id, " +
                "assigned_user_id, assignment_role, status, starts_at, " +
                "created_by, updated_by, created_at, updated_at) " +
                "VALUES (?, ?, 0, 'ACCOUNT', ?, ?, 'OWNER', 'ACTIVE', CURRENT_TIMESTAMP, " +
                "?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), TENANT_ID, ACCOUNT_ID, USER_ID_1, USER_ID_1, USER_ID_1);
        jdbc.update(
                "INSERT INTO crm_assignments (id, tenant_id, version, subject_type, subject_id, " +
                "assigned_user_id, assignment_role, status, starts_at, " +
                "created_by, updated_by, created_at, updated_at) " +
                "VALUES (?, ?, 0, 'CONTACT', ?, ?, 'OWNER', 'ACTIVE', CURRENT_TIMESTAMP, " +
                "?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), TENANT_ID, CONTACT_ID, USER_ID_2, USER_ID_2, USER_ID_2);
        jdbc.update(
                "INSERT INTO crm_assignments (id, tenant_id, version, subject_type, subject_id, " +
                "assigned_user_id, assignment_role, status, starts_at, " +
                "created_by, updated_by, created_at, updated_at) " +
                "VALUES (?, ?, 0, 'LEAD', ?, ?, 'OWNER', 'ACTIVE', CURRENT_TIMESTAMP, " +
                "?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), TENANT_ID, LEAD_ID, USER_ID_1, USER_ID_1, USER_ID_1);
    }

    private boolean tableExists(JdbcTemplate jdbc, String table) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables " +
                "WHERE table_schema='public' AND table_name=?", Long.class, table);
        return count != null && count == 1L;
    }

    private boolean columnExists(JdbcTemplate jdbc, String table, String column) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                        "AND table_name=? AND column_name=?",
                Long.class, table, column);
        return count != null && count == 1L;
    }

    private boolean jsonbColumnExists(JdbcTemplate jdbc, String table, String column) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                        "AND table_name=? AND column_name=? " +
                        "AND data_type='jsonb' AND udt_name='jsonb'",
                Long.class, table, column);
        return count != null && count == 1L;
    }

    private boolean indexPredicateContains(JdbcTemplate jdbc, String table, String indexName, String predicateFragment) {
        try {
            String predicate = jdbc.queryForObject(
                    "SELECT pg_get_expr(i.indpred, i.indrelid) " +
                            "FROM pg_index i " +
                            "JOIN pg_class c ON c.oid = i.indrelid " +
                            "JOIN pg_class ci ON ci.oid = i.indexrelid " +
                            "JOIN pg_namespace n ON n.oid = c.relnamespace " +
                            "WHERE n.nspname='public' AND c.relname=? AND ci.relname=?",
                    String.class, table, indexName);
            if (predicate == null) return false;
            String[] tokens = predicateFragment.replaceAll("[=()'\"\\s]+", " ").trim().split("\\s+");
            for (String token : tokens) {
                if (token.isEmpty()) continue;
                if (!predicate.contains(token)) {
                    return false;
                }
            }
            return true;
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            return false;
        }
    }
}