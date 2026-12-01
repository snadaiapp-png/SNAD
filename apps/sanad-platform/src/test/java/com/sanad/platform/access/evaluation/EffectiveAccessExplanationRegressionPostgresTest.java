package com.sanad.platform.access.evaluation;

import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 7 regression locks for the effective access explanation projection
 * (PostgreSQL Direct). These behaviors are pre-Phase-7 canonical semantics and
 * must remain intact after the two-effect explanation model landed:
 * break-glass provenance, expiry windows, inactive role/capability
 * fail-closed, tenant isolation, and evaluator consistency in the ALLOW
 * direction.
 */
class EffectiveAccessExplanationRegressionPostgresTest {
    private static final String SOURCE_URL=System.getenv().getOrDefault("SPRING_DATASOURCE_URL","jdbc:postgresql://localhost:5432/sanad");
    private static final String USER=System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME","sanad");
    private static final String PASSWORD=System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD","");

    /** Documented fixture signing key — disposable migration-fixture topology only (F-INT-05). */
    private static final String FIXTURE_KEY_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @BeforeAll static void requirePostgres(){
        boolean available;try{available=Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("EffectiveAccessExplanationRegressionPostgresTest");}catch(Throwable ignored){available=false;}
        Assumptions.assumeTrue(available,"PostgreSQL Direct is required");
        MigrationTestSchemaSupport.ensureDatabase(SOURCE_URL,USER,PASSWORD);
    }

    @Test
    void breakGlassOverridePreservesSourceWithCanonicalAllowReason() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                insertOverride(h.jdbc, f.tenantId(), f.userId(), f.capabilityId(), "ALLOW", null, null,
                        "[BREAK_GLASS] incident-1234 emergency restore", null, null);

                EffectivePermissionProjectionService service = service(h.jdbc);

                List<EffectivePermissionProjectionService.EffectivePermissionRow> rows =
                        service.rebuild(f.tenantId(), f.userId());

                EffectivePermissionProjectionService.EffectivePermissionRow breakGlass = rows.stream()
                        .filter(r -> f.capabilityId().equals(r.capabilityId()))
                        .filter(r -> "BREAK_GLASS".equals(r.source()))
                        .findFirst().orElseThrow(() -> new AssertionError("break-glass source lost"));
                assertThat(breakGlass.effect()).isEqualTo("ALLOW");
                assertThat(breakGlass.reason()).isEqualTo("EXPLICIT_ALLOW_MATCH");
            });
        }
    }

    @Test
    void expiredAllowOverrideIsNotEffective() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                insertOverride(h.jdbc, f.tenantId(), f.userId(), f.capabilityId(), "ALLOW", "TEAM", UUID.randomUUID(),
                        "expired window", java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(7200)),
                        java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(3600)));
                EffectivePermissionProjectionService service = service(h.jdbc);

                List<EffectivePermissionProjectionService.EffectivePermissionRow> rows =
                        service.rebuild(f.tenantId(), f.userId());

                assertThat(rows.stream().filter(r -> f.capabilityId().equals(r.capabilityId()))
                        .filter(r -> "OVERRIDE".equals(r.source()) || "BREAK_GLASS".equals(r.source()))
                        .filter(r -> "TEAM".equals(r.scopeType())).count())
                        .as("the expired TEAM-scoped ALLOW must not be projected for the fixture capability").isZero();
            });
        }
    }

    @Test
    void expiredDenyOverrideDoesNotSuppressRoleAllow() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                insertOverride(h.jdbc, f.tenantId(), f.userId(), f.capabilityId(), "DENY", null, null,
                        "expired hold", java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(7200)),
                        java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(3600)));
                EffectivePermissionProjectionService service = service(h.jdbc);

                List<EffectivePermissionProjectionService.EffectivePermissionRow> rows =
                        service.rebuild(f.tenantId(), f.userId());

                assertThat(rows.stream().anyMatch(r -> f.capabilityId().equals(r.capabilityId())
                        && "ALLOW".equals(r.effect()) && "ROLE".equals(r.source())))
                        .as("expired DENY must not suppress the role-derived ALLOW").isTrue();
                assertThat(rows.stream().noneMatch(r -> "DENY".equals(r.effect()))).isTrue();
            });
        }
    }

    @Test
    void revokedRoleAssignmentIsNotEffective() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                // Dedicated capability so no other assignment can keep it effective.
                UUID capabilityId = UUID.randomUUID();
                insertCapability(h.jdbc, capabilityId, "PHASE7_REVOKE_CAP", "ACTIVE");
                insertRoleCapability(h.jdbc, f.tenantId(), f.roleId(), capabilityId);
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                EffectivePermissionProjectionService service = service(h.jdbc);

                service.rebuild(f.tenantId(), f.userId());
                Integer withRole = h.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM effective_permission_projection WHERE tenant_id=? AND user_id=? AND capability_id=?",
                        Integer.class, f.tenantId(), f.userId(), capabilityId);

                // Revoke every active assignment of the subject: no active role may
                // remain effective for the dedicated capability.
                h.jdbc.update("UPDATE user_role_assignments SET status = 'REVOKED' "
                        + "WHERE tenant_id = ? AND user_id = ? AND status = 'ACTIVE'", f.tenantId(), f.userId());
                service.rebuild(f.tenantId(), f.userId());
                Integer afterRevoke = h.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM effective_permission_projection WHERE tenant_id=? AND user_id=? AND capability_id=?",
                        Integer.class, f.tenantId(), f.userId(), capabilityId);

                assertThat(withRole).as("active assignment projects the dedicated capability").isGreaterThanOrEqualTo(1);
                assertThat(afterRevoke).as("revoked assignments must not remain effective").isZero();
            });
        }
    }

    @Test
    void inactiveCapabilityIsNotEffective() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                UUID capabilityId = UUID.randomUUID();
                insertCapability(h.jdbc, capabilityId, "PHASE7_INACTIVE_CAP", "INACTIVE");
                insertRoleCapability(h.jdbc, f.tenantId(), f.roleId(), capabilityId);
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                EffectivePermissionProjectionService service = service(h.jdbc);

                service.rebuild(f.tenantId(), f.userId());

                Integer rows = h.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM effective_permission_projection WHERE tenant_id=? AND user_id=? AND capability_id=?",
                        Integer.class, f.tenantId(), f.userId(), capabilityId);
                assertThat(rows).as("inactive capability must fail closed (no projection row)").isZero();
            });
        }
    }

    @Test
    void crossTenantSubjectCannotBeProjectedOrRead() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                EffectivePermissionProjectionService service = service(h.jdbc);

                service.rebuild(f.tenantId(), f.userId());
                List<EffectivePermissionProjectionService.EffectivePermissionRow> own = service.list(f.tenantId(), f.userId());
                assertThat(own).isNotEmpty();

                UUID otherTenant = UUID.randomUUID();
                List<EffectivePermissionProjectionService.EffectivePermissionRow> foreign =
                        service.list(otherTenant, f.userId());
                assertThat(foreign).as("tenant-jailed read of a foreign subject must be empty").isEmpty();
            });
        }
    }

    @Test
    void projectionNeverGrantsAuthorityTheCanonicalEvaluatorDenies() throws Exception {
        try (Connection connection = openMigratedConnection()) {
            Harness h = openSignedHarness(connection);
            Fixture f = h.tx.execute(status -> findFixture(h.jdbc, h.ctx));

            h.tx.executeWithoutResult(status -> {
                h.ctx.applyForCurrentTransaction(f.tenantId());
                assignRole(h.jdbc, f.tenantId(), f.userId(), f.roleId());
                EffectivePermissionProjectionService service = service(h.jdbc);

                List<EffectivePermissionProjectionService.EffectivePermissionRow> rows =
                        service.rebuild(f.tenantId(), f.userId());

                // Safe-direction consistency: every projected TENANT_ALL role ALLOW row
                // must correspond to an evaluator ALLOW for the same decision context
                // (the DENY direction is covered by the dominance test).
                for (EffectivePermissionProjectionService.EffectivePermissionRow row : rows) {
                    if (!"ROLE".equals(row.source()) || !"ALLOW".equals(row.effect())
                            || !"TENANT_ALL".equals(row.scopeType())) {
                        continue;
                    }
                    Integer roleHasCap = h.jdbc.queryForObject(
                            "SELECT COUNT(*) FROM role_capabilities rc "
                            + "JOIN user_role_assignments ura ON ura.role_id = rc.role_id AND ura.tenant_id = rc.tenant_id "
                            + "WHERE ura.tenant_id = ? AND ura.user_id = ? AND ura.status = 'ACTIVE' AND rc.capability_id = ?",
                            Integer.class, f.tenantId(), f.userId(), row.capabilityId());
                    assertThat(roleHasCap).as("projected role ALLOW must trace to a real active assignment")
                            .isGreaterThanOrEqualTo(1);
                }
            });
        }
    }

    // ------------------------------------------------------------------

    private record Harness(JdbcTemplate jdbc, TransactionTemplate tx, TenantRlsTransactionContext ctx) {}

    private static EffectivePermissionProjectionService service(JdbcTemplate jdbc) {
        return new EffectivePermissionProjectionService(jdbc, new AuthorizationVersionService(jdbc), new TenantRlsTransactionContext(jdbc));
    }

    /**
     * G1 REV3 — signed-bound management harness over the single migrated
     * connection: the fixture probe, seeding and verification segments each run
     * inside a Spring-managed transaction whose HMAC-signed tenant context
     * replaces the untrusted raw session GUC (V20261124_2 fail-closed policy).
     */
    private static Harness openSignedHarness(Connection connection) {
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(FIXTURE_KEY_HEX), true), true));
        SingleConnectionDataSource mgmtDs = new SingleConnectionDataSource(connection, true);
        JdbcTemplate jdbc = new JdbcTemplate(mgmtDs);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(mgmtDs));
        return new Harness(jdbc, tx, new TenantRlsTransactionContext(jdbc));
    }

    private static Connection openMigratedConnection() throws Exception {
        Flyway flyway = Flyway.configure().dataSource(isolatedUrl(), USER, PASSWORD)
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql").cleanDisabled(false).validateOnMigrate(true).load();
        flyway.clean();
        flyway.migrate();
        flyway.validate();
        return DriverManager.getConnection(isolatedUrl(), USER, PASSWORD);
    }

    /** G1 REV3 — signed-context fixture probe across tenants (last call wins). */
    private static Fixture findFixture(JdbcTemplate jdbc, TenantRlsTransactionContext ctx) {
        List<UUID> tenantIds = jdbc.queryForList("SELECT id FROM tenants ORDER BY id", UUID.class);
        for (UUID tenant : tenantIds) {
            ctx.applyForCurrentTransaction(tenant);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT u.id AS uid, r.id AS rid, rc.capability_id AS cap FROM users u "
                    + "JOIN roles r ON r.tenant_id = u.tenant_id AND r.status='ACTIVE' "
                    + "JOIN role_capabilities rc ON rc.tenant_id = r.tenant_id AND rc.role_id = r.id "
                    + "JOIN access_capabilities ac ON ac.id = rc.capability_id AND ac.status='ACTIVE' "
                    + "WHERE u.tenant_id = ? AND u.status='ACTIVE' "
                    + "ORDER BY u.id, r.id, rc.capability_id LIMIT 1", tenant);
            if (!rows.isEmpty()) {
                Map<String, Object> row = rows.get(0);
                return new Fixture(tenant, (UUID) row.get("uid"), (UUID) row.get("rid"), (UUID) row.get("cap"));
            }
        }
        throw new AssertionError("No tenant/user/role-capability fixture after migrations");
    }

    private static void insertAssignment(JdbcTemplate jdbc, UUID id, UUID tenantId, UUID userId,
                                         UUID roleId, String status) {
        jdbc.update(
                "INSERT INTO user_role_assignments (id, tenant_id, user_id, role_id, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id, tenantId, userId, roleId, status);
    }

    private static void assignRole(JdbcTemplate jdbc, UUID tenantId, UUID userId, UUID roleId) {
        insertAssignment(jdbc, UUID.randomUUID(), tenantId, userId, roleId, "ACTIVE");
    }

    private static void insertCapability(JdbcTemplate jdbc, UUID id, String code, String status) {
        jdbc.update(
                "INSERT INTO access_capabilities (id, code, name, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id, code, code, status);
    }

    private static void insertRoleCapability(JdbcTemplate jdbc, UUID tenantId, UUID roleId, UUID capabilityId) {
        jdbc.update(
                "INSERT INTO role_capabilities (id, tenant_id, role_id, capability_id, created_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), tenantId, roleId, capabilityId);
    }

    private static void insertOverride(JdbcTemplate jdbc, UUID tenantId, UUID userId, UUID capabilityId,
                                       String effect, String scopeType, UUID scopeReference, String reason,
                                       java.sql.Timestamp validFrom, java.sql.Timestamp validUntil) {
        jdbc.update(
                "INSERT INTO user_permission_overrides "
                + "(id, tenant_id, user_id, capability_id, effect, scope_type, scope_reference, reason, "
                + "valid_from, valid_until, created_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, CURRENT_TIMESTAMP), ?, ?)",
                UUID.randomUUID(), tenantId, userId, capabilityId, effect, scopeType, scopeReference, reason,
                validFrom, validUntil, userId);
    }

    private static String isolatedUrl() {
        return MigrationTestSchemaSupport.getIsolatedJdbcUrl(SOURCE_URL);
    }

    private record Fixture(UUID tenantId, UUID userId, UUID roleId, UUID capabilityId) {}
}
