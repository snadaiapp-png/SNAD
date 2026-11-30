package com.sanad.platform.access.override;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantSignedConnectionBinder;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserPermissionOverrideJdbcRepositoryPostgresTest {
    private static final String SOURCE_URL = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad");
    private static final String USER = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_USERNAME", "sanad");
    private static final String PASSWORD = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_PASSWORD", "");

    /** Documented fixture signing key — disposable migration-fixture topology only (F-INT-05). */
    private static final String FIXTURE_KEY_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @BeforeAll
    static void requirePostgres() {
        boolean available;
        available = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip(
                    "UserPermissionOverrideJdbcRepositoryPostgresTest");
        Assumptions.assumeTrue(
                available,
                "PostgreSQL Direct is required for UserPermissionOverrideJdbcRepositoryPostgresTest");
        MigrationTestSchemaSupport.ensureDatabase(SOURCE_URL, USER, PASSWORD);
        // G1 signed-context contract (V20261124_1/_2): install the documented
        // fixture signer so the fixture binds use the HMAC-signed tenant
        // context — the raw set_config('app.tenant_id', ...) write is untrusted
        // and fails closed since V20261124_2.
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(FIXTURE_KEY_HEX), true),
                true));
    }

    @AfterEach
    void clearSignedTenantBindingMarker() {
        // TenantSignedConnectionBinder contract: manually managed unwrapped
        // connections must clear the thread-scoped binding marker after the
        // transaction ends (including rollback paths).
        TenantSignedConnectionBinder.clearThreadBinding();
    }

    @Test
    void insertBindsInstantValidityWindowWithoutDriverTypeInferenceFailure() throws Exception {
        migrate();
        try (Connection connection = DriverManager.getConnection(isolatedUrl(), USER, PASSWORD)) {
            UUID tenantId = firstUuid(connection, "SELECT id FROM tenants ORDER BY id LIMIT 1");
            // G1 REV3 — bind the HMAC-signed tenant context on an explicit
            // caller-managed transaction (the raw session GUC is untrusted after
            // V20261124_2); the seeded users row and the repository INSERT below
            // are only visible/allowed under the signed binding.
            connection.setAutoCommit(false);
            TenantSignedConnectionBinder.bind(connection, tenantId);
            UUID userId = firstUuid(
                    connection,
                    "SELECT id FROM users WHERE tenant_id = '" + tenantId + "' ORDER BY id LIMIT 1");
            UUID capabilityId = firstUuid(
                    connection,
                    "SELECT id FROM access_capabilities WHERE status = 'ACTIVE' ORDER BY code LIMIT 1");

            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            UserPermissionOverrideJdbcRepository repository =
                    new UserPermissionOverrideJdbcRepository(jdbc);

            Instant validFrom = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            Instant validUntil = validFrom.plus(30, ChronoUnit.DAYS);
            UUID id = UUID.randomUUID();

            repository.insert(new UserPermissionOverride(
                    id,
                    tenantId,
                    userId,
                    capabilityId,
                    "ALLOW",
                    "TENANT_ALL",
                    null,
                    "postgres temporal binding proof",
                    validFrom,
                    validUntil,
                    userId,
                    0));

            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT valid_from, valid_until FROM user_permission_overrides WHERE tenant_id = ? AND id = ?")) {
                ps.setObject(1, tenantId);
                ps.setObject(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getTimestamp("valid_from").toInstant()).isEqualTo(validFrom);
                    assertThat(rs.getTimestamp("valid_until").toInstant()).isEqualTo(validUntil);
                }
            }
            connection.commit();
        }
    }

    @Test
    void insertBindsNullValidUntilExplicitly() throws Exception {
        migrate();
        try (Connection connection = DriverManager.getConnection(isolatedUrl(), USER, PASSWORD)) {
            UUID tenantId = firstUuid(connection, "SELECT id FROM tenants ORDER BY id LIMIT 1");
            // G1 REV3 — bind the HMAC-signed tenant context on an explicit
            // caller-managed transaction (the raw session GUC is untrusted after
            // V20261124_2); the seeded users row and the repository INSERT below
            // are only visible/allowed under the signed binding.
            connection.setAutoCommit(false);
            TenantSignedConnectionBinder.bind(connection, tenantId);
            UUID userId = firstUuid(
                    connection,
                    "SELECT id FROM users WHERE tenant_id = '" + tenantId + "' ORDER BY id LIMIT 1");
            UUID capabilityId = firstUuid(
                    connection,
                    "SELECT id FROM access_capabilities WHERE status = 'ACTIVE' ORDER BY code LIMIT 1");

            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            UserPermissionOverrideJdbcRepository repository =
                    new UserPermissionOverrideJdbcRepository(jdbc);

            Instant validFrom = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            UUID id = UUID.randomUUID();

            repository.insert(new UserPermissionOverride(
                    id,
                    tenantId,
                    userId,
                    capabilityId,
                    "ALLOW",
                    "TENANT_ALL",
                    null,
                    "postgres null validity proof",
                    validFrom,
                    null,
                    userId,
                    0));

            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM user_permission_overrides "
                            + "WHERE tenant_id = ? AND id = ? AND valid_until IS NULL",
                    Integer.class,
                    tenantId,
                    id);
            assertThat(count).isEqualTo(1);
            connection.commit();
        }
    }

    private static void migrate() {
        Flyway flyway = Flyway.configure()
                .dataSource(isolatedUrl(), USER, PASSWORD)
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true)
                .load();
        flyway.clean();
        flyway.migrate();
        flyway.validate();
    }

    private static String isolatedUrl() {
        return MigrationTestSchemaSupport.getIsolatedJdbcUrl(SOURCE_URL);
    }

    private static UUID firstUuid(Connection connection, String sql) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            assertThat(rs.next()).isTrue();
            return rs.getObject(1, UUID.class);
        }
    }
}
