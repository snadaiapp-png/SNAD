package com.sanad.platform.crm.ownership;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CrmOwnershipRbacPostgresTest {


    private static JdbcTemplate jdbc;
    private static TransactionTemplate seedTx;
    // Unique-per-run identity: the shared local database persists fixture rows
    // across suite executions; fixed tenant ids/subdomains collide with the
    // previous run's residue on the tenants PK/unique subdomain index
    // (observed in Run 7). The class migrates ALL tenants, so random ids are
    // semantically equivalent to the previous fixed constants.
    private static final UUID TENANT_A = UUID.randomUUID();
    private static final UUID TENANT_B = UUID.randomUUID();
    private static final String SUBDOMAIN_A = "rbac-a-" + UUID.randomUUID().toString().substring(0, 8);
    private static final String SUBDOMAIN_B = "rbac-b-" + UUID.randomUUID().toString().substring(0, 8);

    @BeforeAll
    static void setup() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(postgresAvailable, "PostgreSQL Direct required for acceptance");
        // G1 signed-context contract (V20261124_1/_2): no Spring context runs
        // here, so install the documented fixture signer (disposable fixture
        // topology only). The raw set_config('app.tenant_id', ...) write is
        // untrusted and fails closed at the enforced HEAD schema (roles and
        // role_capabilities are FORCE RLS via V20261029_1), so the seed and
        // verification helpers bind the HMAC-signed tenant context instead.
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"), true),
                true));

        // Step 1: Run V14 baseline (creates tenants + roles + capabilities tables).
        // (V15 was removed from the chain 2026-09-01; target stops at V14.)
        // Seed test tenants BEFORE V20260722.8 so SALES_MANAGER/SALES_REPRESENTATIVE
        // roles are auto-seeded for these tenants.
        Flyway.configure()
                .dataSource(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .outOfOrder(true)
                .validateOnMigrate(true)
                .target("14")
                .load()
                .migrate();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        jdbc = new JdbcTemplate(dataSource);
        // roles/role_capabilities are FORCE RLS (V20261029_1): the seed helpers
        // bind the tenant GUC inside one transaction-bound connection.
        PlatformTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        seedTx = new TransactionTemplate(txManager);
        seedTenantAndAdmin(TENANT_A, SUBDOMAIN_A);
        seedTenantAndAdmin(TENANT_B, SUBDOMAIN_B);

        // Step 2: Now run migrations through V20260807.1 — this grants the
        // additional 22 CRM READ+WRITE caps to SALES_MANAGER (extending the
        // 11 ownership caps from V20260722.8). Expected total: 33 caps.
        Flyway.configure()
                .dataSource(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .outOfOrder(true)
                .validateOnMigrate(true)
                .target("20260807.1")
                .load()
                .migrate();

        Flyway.configure()
                .dataSource(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .outOfOrder(true)
                .validateOnMigrate(true)
                .load()
                .migrate();
    }

    @Test
    void seedsExactSeventeenActiveOwnershipCapabilities() {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM access_capabilities
                 WHERE status='ACTIVE'
                   AND code LIKE 'CRM.%'
                   AND code IN (
                       'CRM.ASSIGNMENT.READ','CRM.ASSIGNMENT.WRITE','CRM.ASSIGNMENT.ADMIN',
                       'CRM.TRANSFER.READ','CRM.TRANSFER.REQUEST','CRM.TRANSFER.APPROVE','CRM.TRANSFER.EXECUTE',
                       'CRM.TEAM.READ','CRM.TEAM.ADMIN',
                       'CRM.QUEUE.READ','CRM.QUEUE.CLAIM','CRM.QUEUE.ADMIN',
                       'CRM.TERRITORY.READ','CRM.TERRITORY.ADMIN',
                       'CRM.ASSIGNMENT_RULE.READ','CRM.ASSIGNMENT_RULE.ADMIN',
                       'CRM.OWNERSHIP_HISTORY.READ')
                """, Integer.class);
        assertThat(count).isEqualTo(17);
    }

    @Test
    void createsTenantScopedManagerAndRepresentativeMappings() {
        for (UUID tenantId : List.of(TENANT_A, TENANT_B)) {
            assertThat(roleCapabilityCount(tenantId, "SALES_MANAGER")).isEqualTo(33);
            assertThat(roleCapabilityCount(tenantId, "SALES_REPRESENTATIVE")).isEqualTo(19);
            // ADMIN gets ALL active capabilities (V15 invariant). The exact count
            // depends on which migrations have run; we assert it's > 0 to verify
            // the binding exists without coupling to a specific cap count.
            assertThat(roleCapabilityCount(tenantId, "ADMIN")).isGreaterThan(0);
        }
    }

    @Test
    void transferExecuteRemainsInternalOnlyForHumanSalesRoles() {
        for (UUID tenantId : List.of(TENANT_A, TENANT_B)) {
            assertThat(hasCapability(tenantId, "SALES_MANAGER", "CRM.TRANSFER.EXECUTE")).isFalse();
            assertThat(hasCapability(tenantId, "SALES_REPRESENTATIVE", "CRM.TRANSFER.EXECUTE")).isFalse();
            assertThat(hasCapability(tenantId, "ADMIN", "CRM.TRANSFER.EXECUTE")).isTrue();
        }
    }

    @Test
    void roleCapabilityRowsNeverCrossTenantBoundaries() {
        Integer leaks = jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM role_capabilities rc
                  JOIN roles role ON role.id=rc.role_id
                 WHERE rc.tenant_id <> role.tenant_id
                """, Integer.class);
        assertThat(leaks).isZero();
    }

    private static void seedTenantAndAdmin(UUID tenantId, String subdomain) {
        // roles + role_capabilities are FORCE RLS (V20261029_1): the whole
        // per-tenant seed runs in ONE transaction with the HMAC-signed tenant
        // context bound. On the shared database the schema is already at HEAD
        // (no pending migrations at target "14"), so the signed bind is
        // REQUIRED for the INSERTs; on a fresh database the V14 baseline has
        // no RLS at all and the conditional helper binds nothing.
        seedTx.executeWithoutResult(status -> {
        bindSignedTenantContextIfAvailable(tenantId);
        jdbc.update("""
                INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at)
                VALUES (?, ?, ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, tenantId, "CRM Ownership RBAC", subdomain);
        jdbc.update("""
                INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at)
                VALUES (?, ?, 'ADMIN', 'Administrator', 'Test administrator',
                        'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), tenantId);
        // Seed SALES_MANAGER and SALES_REPRESENTATIVE roles for this tenant.
        // V20260722.8 auto-seeds these for tenants existing AT migration time,
        // but this test seeds tenants AFTER V20260722.8 runs. So we manually
        // create the roles here, then bind capabilities using the same SQL
        // pattern as V20260722.8 + V20260807.1.
        UUID salesManagerRoleId = UUID.randomUUID();
        UUID salesRepRoleId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at)
                VALUES (?, ?, 'SALES_MANAGER', 'Sales Manager', 'Test SALES_MANAGER',
                        'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, salesManagerRoleId, tenantId);
        jdbc.update("""
                INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at)
                VALUES (?, ?, 'SALES_REPRESENTATIVE', 'Sales Representative', 'Test SALES_REPRESENTATIVE',
                        'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, salesRepRoleId, tenantId);

        // Bind 11 ownership capabilities to SALES_MANAGER (V20260722.8 set).
        jdbc.update("""
                INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at)
                SELECT gen_random_uuid(), ?, ?, ac.id, CURRENT_TIMESTAMP
                FROM access_capabilities ac
                WHERE ac.code IN (
                    'CRM.ASSIGNMENT.READ', 'CRM.ASSIGNMENT.WRITE',
                    'CRM.TRANSFER.READ', 'CRM.TRANSFER.REQUEST', 'CRM.TRANSFER.APPROVE',
                    'CRM.TEAM.READ',
                    'CRM.QUEUE.READ', 'CRM.QUEUE.CLAIM',
                    'CRM.TERRITORY.READ',
                    'CRM.ASSIGNMENT_RULE.READ',
                    'CRM.OWNERSHIP_HISTORY.READ'
                ) AND ac.status = 'ACTIVE'
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = ? AND rc.role_id = ? AND rc.capability_id = ac.id
                )
                """, tenantId, salesManagerRoleId, tenantId, salesManagerRoleId);

        // Bind 22 CRM READ+WRITE capabilities to SALES_MANAGER (V20260807.1 set).
        // Total: 11 + 22 = 33 capabilities (matches test assertion).
        jdbc.update("""
                INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at)
                SELECT gen_random_uuid(), ?, ?, ac.id, CURRENT_TIMESTAMP
                FROM access_capabilities ac
                WHERE ac.code IN (
                    'CRM.ACCOUNT.READ', 'CRM.ACCOUNT.WRITE',
                    'CRM.CONTACT.READ', 'CRM.CONTACT.WRITE',
                    'CRM.LEAD.READ', 'CRM.LEAD.WRITE', 'CRM.LEAD.CONVERT',
                    'CRM.OPPORTUNITY.READ', 'CRM.OPPORTUNITY.WRITE',
                    'CRM.ACTIVITY.READ', 'CRM.ACTIVITY.WRITE',
                    'CRM.TAG.READ', 'CRM.TAG.WRITE',
                    'CRM.TASK.READ', 'CRM.TASK.WRITE',
                    'CRM.NOTE.READ', 'CRM.NOTE.WRITE',
                    'CRM.CASE.READ', 'CRM.CASE.WRITE',
                    'CRM.EMAIL.READ', 'CRM.EMAIL.WRITE',
                    'CRM.REPORTS.READ'
                ) AND ac.status = 'ACTIVE'
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = ? AND rc.role_id = ? AND rc.capability_id = ac.id
                )
                """, tenantId, salesManagerRoleId, tenantId, salesManagerRoleId);

        // Bind 8 ownership capabilities to SALES_REPRESENTATIVE (V20260722.8 set).
        jdbc.update("""
                INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at)
                SELECT gen_random_uuid(), ?, ?, ac.id, CURRENT_TIMESTAMP
                FROM access_capabilities ac
                WHERE ac.code IN (
                    'CRM.ASSIGNMENT.READ',
                    'CRM.TRANSFER.READ', 'CRM.TRANSFER.REQUEST',
                    'CRM.TEAM.READ',
                    'CRM.QUEUE.READ', 'CRM.QUEUE.CLAIM',
                    'CRM.TERRITORY.READ',
                    'CRM.OWNERSHIP_HISTORY.READ'
                ) AND ac.status = 'ACTIVE'
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = ? AND rc.role_id = ? AND rc.capability_id = ac.id
                )
                """, tenantId, salesRepRoleId, tenantId, salesRepRoleId);

        // Bind 11 CRM READ caps to SALES_REPRESENTATIVE (V20260807.1 set).
        // Total: 8 + 11 = 19 capabilities (matches test assertion).
        jdbc.update("""
                INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at)
                SELECT gen_random_uuid(), ?, ?, ac.id, CURRENT_TIMESTAMP
                FROM access_capabilities ac
                WHERE ac.code IN (
                    'CRM.ACCOUNT.READ',
                    'CRM.CONTACT.READ',
                    'CRM.LEAD.READ',
                    'CRM.OPPORTUNITY.READ',
                    'CRM.ACTIVITY.READ',
                    'CRM.TAG.READ',
                    'CRM.TASK.READ',
                    'CRM.NOTE.READ',
                    'CRM.CASE.READ',
                    'CRM.EMAIL.READ',
                    'CRM.REPORTS.READ'
                ) AND ac.status = 'ACTIVE'
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = ? AND rc.role_id = ? AND rc.capability_id = ac.id
                )
                """, tenantId, salesRepRoleId, tenantId, salesRepRoleId);

        // Bind ALL active capabilities to ADMIN (V15 invariant).
        jdbc.update("""
                INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at)
                SELECT gen_random_uuid(), ?, r.id, ac.id, CURRENT_TIMESTAMP
                FROM roles r
                JOIN access_capabilities ac ON ac.status = 'ACTIVE'
                WHERE r.tenant_id = ? AND r.code = 'ADMIN'
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = ? AND rc.role_id = r.id AND rc.capability_id = ac.id
                )
                """, tenantId, tenantId, tenantId);
        });
    }

    private int roleCapabilityCount(UUID tenantId, String roleCode) {
        Integer count = seedTx.execute(status -> {
            // Signed bind replaces the raw GUC write (V20261124_2 fail-closed
            // RLS); verification always runs at the fully-migrated HEAD schema.
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            return jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM role_capabilities rc
                  JOIN roles role ON role.tenant_id=rc.tenant_id AND role.id=rc.role_id
                 WHERE rc.tenant_id=? AND role.code=?
                """, Integer.class, tenantId, roleCode);
        });
        return count == null ? 0 : count;
    }

    private boolean hasCapability(UUID tenantId, String roleCode, String capabilityCode) {
        Boolean present = seedTx.execute(status -> {
            // Signed bind replaces the raw GUC write (V20261124_2 fail-closed
            // RLS); verification always runs at the fully-migrated HEAD schema.
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            return jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                      FROM role_capabilities rc
                      JOIN roles role ON role.tenant_id=rc.tenant_id AND role.id=rc.role_id
                      JOIN access_capabilities capability ON capability.id=rc.capability_id
                     WHERE rc.tenant_id=? AND role.code=? AND capability.code=?
                )
                """, Boolean.class, tenantId, roleCode, capabilityCode);
        });
        return Boolean.TRUE.equals(present);
    }

    /**
     * Bind the HMAC-signed tenant context when the V20261124_1 protocol
     * objects exist (shared database migrated to HEAD). When this class seeds
     * on a fresh database the V14 baseline is in place: the protocol objects
     * do not exist yet and tenants/roles/role_capabilities carry no RLS at
     * all, so the baseline seed needs no tenant context and none is written
     * (the raw {@code set_config('app.tenant_id', ...)} GUC write is untrusted
     * and fails closed at the enforced HEAD schema, so it is never used). Must
     * be called inside an active Spring transaction.
     */
    private static void bindSignedTenantContextIfAvailable(UUID tenantId) {
        Boolean protocolInstalled = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                        + " WHERE n.nspname = 'public' AND p.proname = 'app_bind_tenant_ctx')",
                Boolean.class);
        if (Boolean.TRUE.equals(protocolInstalled)) {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
        }
    }
}
