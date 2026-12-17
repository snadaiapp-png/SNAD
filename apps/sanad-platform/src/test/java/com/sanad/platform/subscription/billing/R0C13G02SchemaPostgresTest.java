package com.sanad.platform.subscription.billing;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import com.sanad.platform.test.TenantGucDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class R0C13G02SchemaPostgresTest {

    private static final String DB_URL = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad");
    private static final String DB_USER = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_USERNAME", "sanad");
    private static final String DB_PASSWORD = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_PASSWORD", "");
    private static final String ISOLATED_URL = MigrationTestSchemaSupport.getIsolatedJdbcUrl(DB_URL);
    private static final UUID CONTROL_TENANT_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static final List<String> G02_TABLES = List.of(
            "subscription_billing_provider_customers",
            "subscription_billing_payment_attempts",
            "subscription_billing_provider_events",
            "subscription_billing_finance_links",
            "subscription_billing_outbox",
            "subscription_billing_reconciliation_runs",
            "subscription_billing_reconciliation_items");

    private static DriverManagerDataSource dataSource;
    private Connection connection;

    @BeforeAll
    static void migrateFreshPostgreSqlChain() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip(
                    "R0C13G02SchemaPostgresTest");
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is required for R13-G02 acceptance.");
        MigrationTestSchemaSupport.ensureDatabase(DB_URL, DB_USER, DB_PASSWORD);
        dataSource = new DriverManagerDataSource(ISOLATED_URL, DB_USER, DB_PASSWORD);
        dataSource.setDriverClassName("org.postgresql.Driver");
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true)
                .load();
        flyway.clean();
        flyway.migrate();
        flyway.validate();
    }

    @BeforeEach
    void openTransaction() throws SQLException {
        connection = dataSource.getConnection();
        connection.setAutoCommit(false);
    }

    @AfterEach
    void rollback() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            try {
                connection.rollback();
            } finally {
                connection.close();
            }
        }
    }

    @Test
    void freshFlywayChainIncludesG02FoundationAndEndsAtCurrentR0c13Head() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT version FROM flyway_schema_history "
                        + "WHERE success = TRUE AND version IS NOT NULL "
                        + "ORDER BY installed_rank DESC LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            assertThat(rs.next()).isTrue();
            // TEST_ALIGNMENT_REASON: production had already crossed V20260914_1
            // before HRM-G1 reached main. The complete HRM dependency chain is
            // therefore forward-renumbered to V20260918_2..V20260918_8; no
            // out-of-order execution, repair, or production history rewrite.
            // T10 adds the forward-only candidate self-service migration.
            // V20260921_1 adds the forward-only canonical project-owner permissions repair.
            // V20260922_1 adds HRM-G1 canonical operator capabilities and ADMIN tenant scopes.
            // V20261001_2..7 add and reconcile the Platform IAM chain.
            // V20261001_8..12 are the forward-only UAC Wave 1 execution overlay.
            // V20261002_2 adds HRM-G3 performance goals; V20261002_3 adds performance reviews + RLS.
            // V20261003_1 adds Task 4 capabilities and ADMIN TENANT-scope backfill.
            // V20261003_2 adds the W2-T1 partner principal foundation.
            // V20261003_3 closes the deferred partner FK/orphan-scan integrity gap.
            // V20261003_4 adds the W2-T3 partner membership/admin boundary.
            // V20261003_5 adds the W2-T4 partner tenant binding boundary.
            // V20261003_6 adds the W2-T5 partner delegation grant boundary + gate.
            // V20261003_7 adds the optional tenant-scoped username identity field.
            // V20261005_1 adds the Users Phase 5 dynamic application IAM registry.
            // V20261005_2 adds the forward-only R0C13 G07 operator capability seed.
            // V20261006_1 adds the Users Phase 7 effective access explanation model.
            // V20261006_2 adds the HRM G4 payroll snapshot; V20261008_1 adds governed module IAM provisioning metadata and is followed by CRM account RLS hardening V20261010_1.
            // V20261011_3 (PR #1413) adds FORCE RLS on public.users with fail-closed sanad-role policy.
            // V20261011_4 (PR #1413) adds the pre-auth login_tenant_index resolver table + trigger.
            // V20261019_1 (PR #1417) adds the fail-closed tenant policy for the production runtime/Flyway identity.
            // V20261020_1/_2 (PR #1420, transfer of #1050/#1044) add the Supabase Data API default-deny pass
            // and post-baseline CRM RLS at the sequence tail (order-of-execution requirement).
            // V20261021_1 (PR #1422) adds the forward-only fail-closed RLS hardening for the
            // nine post-baseline CRM tables at the sequence tail.
            // V20261028_1 (SANAD-G1-FULL-CLOSURE-EXEC-2026-10-28, D1) heads the chain with the
            // validation-only per-tenant role-template matrix revalidation under RLS context.
            // V20261029_1 (SNAD-SEC-RLS-FULL-CLOSURE-2026-10-28, PR #1460) heads the chain with the
            // fail-closed RLS for the 92 tenant-owned business tables + FORCE-bind of the 60
            // ENABLE-only owner-bypass tables.
            // V20261031_1 (SANAD P0 RLS closure, Issue #1462, T2 batch 2) heads the chain with
            // fail-closed FORCE RLS on provisioning_jobs/provisioning_job_steps/subscription_commands,
            // login_tenant_index ACL closure, and the five legacy-shaped CRM tables.
            // V20261102_1 (P0 G1 Phase 4) closes with the restricted runtime ACL for the
            // FORCE-RLS'd auth token tables; V20261102_2 (P0 G1 unified remediation) closes
            // with the restricted runtime ACL for the FORCE-RLS'd T2 batch 2 tables.
            // V20261103_1 + V20261103_2 (P0 final remediation, Issue #1462 Article 3)
            // close with the dedicated sanad_migrator role contract and the
            // topology-gated ownership transfer + runtime ACL matrix (F-01 closed).
            // V20261107_1 (PR #1486) heads the chain with the subscription child FK
            // NO ACTION alignment; V20261111_1 (P0 service_callback_replay RLS
            // closure) heads the chain with ENABLE+FORCE RLS, the fail-closed
            // tenant policies and the dedicated expired-row cleanup role;
            // V20261115_1 (platform_audit_logs append-only runtime ACL, C4
            // audit-ledger hardening with S9/S10 enforcement) preceded it.
            // SANAD scope-audit remediation — reviewer conditional approval for remediation
            // only (2026-11-16) heads the chain at V20261116_1 (WS6 global hostname
            // SESSION 13 (2026-11-20): head advanced to 20261117.2 (V20261117_1 WS7
            // tenant-scoped integrity + V20261117_2 subscription-owner runtime grants,
            // byte-exact restored and checksum-certified vs the 10c registry, P1.6 265/265).
            // Prior head: V20261116_1 (WS6 global hostname
            // uniqueness index) + V20261116_2 (platform subscription-owner resolver:
            // S1 per-tenant FORCE-RLS backfill with fail-loud counter, S3
            // delete-cycle trigger, S6 default-deny ACL + pinned search_path).
            // ORDER 11 (2026-11-21, doc 21) advances the recorded head to 20261118.2: V20261118_1 (tenants control-plane ACL) + V20261118_2 (access_capabilities control-plane ACL) deliver the dedicated sanad_control_plane LOGIN connection identity (no runtime membership in any direction). Recorded per watermark policy; no silent value bump.
            // G1 CI-remediation (2026-11-28, PR #1554): the signed tenant-context binding/enforcement pair V20261124_1/_2 (F-DB-07 / RT-01 fail-closed HMAC context) plus V20261124_3 (WS7 referential integrity completion) advance the recorded head to 20261124.3. Recorded per watermark policy; no silent value bump.
            // C4 reference catalog ACL forward migration.
            assertThat(rs.getString(1)).isEqualTo("20261217.1");
        }
    }

    @Test
    void g07GranularCapabilitiesAreTenantScopedToCanonicalPlatformOwner() throws SQLException {
        setTenant(CONTROL_TENANT_ID);
        String sql = """
                SELECT COUNT(*)
                  FROM access_capabilities capability
                 WHERE capability.status = 'ACTIVE'
                   AND capability.code IN (
                       'BILLING.READ',
                       'BILLING.MANAGE',
                       'BILLING.RECONCILE',
                       'BILLING.REFUND',
                       'BILLING.PROVIDER_ADMIN'
                   )
                   AND NOT EXISTS (
                       SELECT 1
                         FROM access_scope_grants grant_row
                         JOIN roles role_row
                           ON role_row.id = grant_row.role_id
                          AND role_row.tenant_id = grant_row.tenant_id
                        WHERE grant_row.tenant_id = ?
                          AND role_row.code = 'PLATFORM_OWNER'
                          AND role_row.status = 'ACTIVE'
                          AND grant_row.user_id IS NULL
                          AND grant_row.capability_id = capability.id
                          AND grant_row.scope_type = 'TENANT'
                          AND grant_row.status = 'ACTIVE'
                   )
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setObject(1, CONTROL_TENANT_ID);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1))
                        .as("every G07 billing capability must have canonical PLATFORM_OWNER TENANT scope")
                        .isZero();
            }
        }
    }

    @Test
    void allG02TablesAreTenantScopedAndForceRls() throws SQLException {
        for (String table : G02_TABLES) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT c.relrowsecurity, c.relforcerowsecurity, col.is_nullable "
                            + "FROM pg_class c "
                            + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                            + "JOIN information_schema.columns col "
                            + "ON col.table_schema = n.nspname AND col.table_name = c.relname "
                            + "WHERE n.nspname = 'public' AND c.relname = ? "
                            + "AND col.column_name = 'tenant_id'")) {
                ps.setString(1, table);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).as("%s must exist with tenant_id", table).isTrue();
                    assertThat(rs.getBoolean("relrowsecurity")).as("%s must ENABLE RLS", table).isTrue();
                    assertThat(rs.getBoolean("relforcerowsecurity")).as("%s must FORCE RLS", table).isTrue();
                    assertThat(rs.getString("is_nullable")).as("%s.tenant_id must be NOT NULL", table).isEqualTo("NO");
                }
            }
        }
    }

    @Test
    void providerBoundaryMoneyUsesBigintMinorUnits() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT data_type FROM information_schema.columns "
                        + "WHERE table_schema='public' "
                        + "AND table_name='subscription_billing_payment_attempts' "
                        + "AND column_name='amount_minor'");
             ResultSet rs = ps.executeQuery()) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("data_type")).isEqualTo("bigint");
        }
    }

    @Test
    void ownTenantCanInsertProviderBinding() throws SQLException {
        UUID tenant = seedTenant();
        setTenant(tenant);
        insertProviderCustomer(tenant, "STRIPE", "cus_" + compact(tenant));
        assertThat(countProviderCustomers()).isEqualTo(1);
    }

    @Test
    void noTenantContextFailsClosedForReadsAndWrites() throws SQLException {
        UUID tenant = seedTenant();
        setTenant(tenant);
        insertProviderCustomer(tenant, "STRIPE", "cus_noctx_visible_" + compact(tenant));
        assertThat(countProviderCustomers()).isEqualTo(1);

        clearTenant();
        assertThat(countProviderCustomers())
                .as("R0C13 tenant-scoped rows must be invisible without app.tenant_id")
                .isZero();

        Throwable thrown = catchThrowable(() ->
                insertProviderCustomer(tenant, "STRIPE", "cus_noctx_write_" + compact(tenant)));
        assertThat(thrown).isInstanceOf(SQLException.class);
        assertThat(((SQLException) thrown).getSQLState()).isEqualTo("42501");
    }

    @Test
    void wrongTenantCannotReadOrWriteAnotherTenantsRow() throws SQLException {
        UUID tenantA = seedTenant();
        UUID tenantB = seedTenant();

        setTenant(tenantA);
        insertProviderCustomer(tenantA, "STRIPE", "cus_cross_" + compact(tenantA));
        assertThat(countProviderCustomers()).isEqualTo(1);

        setTenant(tenantB);
        assertThat(countProviderCustomers())
                .as("tenant B must not read tenant A's provider binding")
                .isZero();

        Throwable thrown = catchThrowable(() ->
                insertProviderCustomer(tenantA, "STRIPE", "cus_cross_write_" + compact(tenantA)));
        assertThat(thrown).isInstanceOf(SQLException.class);
        assertThat(((SQLException) thrown).getSQLState()).isEqualTo("42501");
    }

    @Test
    void g02SchemaContainsNoCardholderOrSecretColumns() throws SQLException {
        String tables = G02_TABLES.stream()
                .map(name -> "'" + name + "'")
                .collect(java.util.stream.Collectors.joining(","));
        String sql = "SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE table_schema = 'public' "
                + "AND table_name IN (" + tables + ") "
                + "AND lower(column_name) IN "
                + "('card_number','pan','cvc','cvv','track_data','pin',"
                + "'secret','api_key','token','authorization')";
        try (PreparedStatement ps = connection.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1))
                    .as("R0C13 billing tables must not introduce cardholder/secret columns")
                    .isZero();
        }
    }

    @Test
    void providerEventAndOutboxIdempotencyAreDatabaseEnforced() throws SQLException {
        UUID tenant = seedTenant();
        setTenant(tenant);
        String eventId = "evt_" + compact(tenant);
        insertProviderEvent(tenant, eventId);
        Throwable duplicateEvent = catchThrowable(() -> insertProviderEvent(tenant, eventId));
        assertThat(duplicateEvent).isInstanceOf(SQLException.class);
        assertThat(((SQLException) duplicateEvent).getSQLState()).isEqualTo("23505");

        connection.rollback();
        seedTenant(tenant);
        setTenant(tenant);
        String key = "billing-test-" + compact(tenant);
        insertOutbox(tenant, key);
        Throwable duplicateKey = catchThrowable(() -> insertOutbox(tenant, key));
        assertThat(duplicateKey).isInstanceOf(SQLException.class);
        assertThat(((SQLException) duplicateKey).getSQLState()).isEqualTo("23505");
    }

    private UUID seedTenant() throws SQLException {
        UUID tenant = UUID.randomUUID();
        seedTenant(tenant);
        return tenant;
    }

    private void seedTenant(UUID tenant) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) "
                        + "VALUES (?, ?, ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")) {
            ps.setObject(1, tenant);
            ps.setString(2, "r13-g02-" + compact(tenant));
            ps.setString(3, "g02-" + compact(tenant));
            ps.executeUpdate();
        }
    }

    private void setTenant(UUID tenant) throws SQLException {
        // G1 signed-context contract (V20261124_1/_2): the enforced policies
        // read public.app_tenant_ctx_text(), which re-verifies the HMAC over
        // tenant:txid:pid. A raw app.tenant_id GUC no longer authorizes any
        // tenant-scoped row. Bind through the SAME signed protocol the
        // production application executes — inside this test's OPEN explicit
        // transaction (autocommit is disabled in @BeforeEach), so the
        // transaction-local context covers every statement until the fixture
        // commits/rolls back. No RLS bypass, no policy weakening.
        TenantGucDataSource.bindSignedContext(connection, tenant);
    }

    private void clearTenant() throws SQLException {
        // Reset BOTH transaction-local GUCs: the validator returns NULL on the
        // empty tenant (fail closed), and clearing the mac as well keeps the
        // no-context surface byte-identical to a never-bound transaction.
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', '', true), set_config('app.ctx_mac', '', true)");
             ResultSet ignored = ps.executeQuery()) { }
    }

    private void insertProviderCustomer(UUID tenant, String provider, String providerRef) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO subscription_billing_provider_customers "
                        + "(id,tenant_id,provider,provider_customer_ref) VALUES (?, ?, ?, ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setString(3, provider);
            ps.setString(4, providerRef);
            ps.executeUpdate();
        }
    }

    private int countProviderCustomers() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM subscription_billing_provider_customers");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private void insertProviderEvent(UUID tenant, String eventId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO subscription_billing_provider_events "
                        + "(id,tenant_id,provider,provider_event_id,event_type,payload_sha256) "
                        + "VALUES (?, ?, 'STRIPE', ?, 'payment_intent.succeeded', "
                        + "'0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef')")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setString(3, eventId);
            ps.executeUpdate();
        }
    }

    private void insertOutbox(UUID tenant, String key) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO subscription_billing_outbox "
                        + "(event_id,tenant_id,event_type,aggregate_type,idempotency_key) "
                        + "VALUES (?, ?, 'BILLING.PAYMENT_PENDING.v1', 'BILLING_INVOICE', ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setString(3, key);
            ps.executeUpdate();
        }
    }

    private static String compact(UUID id) {
        return id.toString().replace("-", "").substring(0, 12);
    }
}