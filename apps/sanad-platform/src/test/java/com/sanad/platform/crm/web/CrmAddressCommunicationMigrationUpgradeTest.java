package com.sanad.platform.crm.web;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import java.time.OffsetDateTime;
import java.util.UUID;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

class CrmAddressCommunicationMigrationUpgradeTest {
    private static final String PREVIOUS_VERSION = "20260717.3";


    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is required for the CRM address and communication upgrade test.");
        // G1 signed-context contract (V20261124_1/_2): no Spring context runs
        // here, so install the documented fixture signer (disposable fixture
        // topology only) — the raw GUC write is untrusted and fails closed at
        // the enforced HEAD schema, so the fixtures bind the HMAC-signed
        // tenant context instead.
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"), true),
                true));
        // Ensure the disposable test_migration database exists so that flyway.clean()
        // below only affects this isolated database (not the shared sanad database
        // that other @SpringBootTest contexts depend on).
        MigrationTestSchemaSupport.ensureDatabase(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
    }

    @Test
    void upgradesLegacyAddressesAndPrimaryCommunicationWithoutLoss() {
        Flyway previous = flyway(MigrationVersion.fromVersion(PREVIOUS_VERSION));
        previous.clean();
        previous.migrate();
        JdbcTemplate jdbc = jdbc();
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        UUID contactId = UUID.randomUUID();
        UUID addressId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.parse("2026-07-17T10:00:00Z");
        insertTenantAndUser(jdbc, tenantId, userId, "upgrade", now);
        jdbc.update(
                """
                INSERT INTO crm_accounts
                    (id,tenant_id,version,display_name,normalized_name,account_type,lifecycle_status,
                     primary_currency_code,preferred_locale,time_zone,source,owner_user_id,
                     primary_email,primary_phone,created_by,updated_by,created_at,updated_at)
                VALUES (?,?,?,?,?,'BUSINESS','ACTIVE','SAR','ar-SA','Asia/Riyadh','CRM006',?,?,?,?,?,?,?)
                """,
                accountId, tenantId, 0L, "شركة عربية", "شركة عربية", userId,
                "INFO@ARABIC.EXAMPLE", "+966501112233", userId, userId, now, now);
        jdbc.update(
                """
                INSERT INTO crm_contacts
                    (id,tenant_id,version,account_id,given_name,family_name,display_name,normalized_name,
                     primary_email,normalized_email,primary_phone,preferred_locale,time_zone,lifecycle_status,
                     owner_user_id,consent_summary,created_by,updated_by,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'ACTIVE',?,'GRANTED',?,?,?,?)
                """,
                contactId, tenantId, 0L, accountId, "سارة", "العربية", "سارة العربية", "سارة العربية",
                "Sara@Arabic.Example", "sara@arabic.example", "+966551234567",
                "ar-SA", "Asia/Riyadh", userId, userId, userId, now, now);
        jdbc.update(
                """
                INSERT INTO crm_account_addresses
                    (id,tenant_id,account_id,version,address_type,label,line1,line2,city,state_region,
                     postal_code,country_code,primary_address,active,created_by,updated_by,created_at,updated_at)
                VALUES (?,?,?,0,'REGISTERED','المقر الرئيسي','٢٥ طريق الملك فهد',NULL,'الرياض','منطقة الرياض',
                        '١٢٣٤٥','SA',TRUE,TRUE,?,?,?,?)
                """,
                addressId, tenantId, accountId, userId, userId, now, now);

        Flyway upgrade = flyway(null);
        upgrade.migrate();
        upgrade.validate();

        // V20261029_1: crm_party_addresses / crm_account_addresses /
        // crm_communication_methods are FORCE RLS fail-closed — the upgrade
        // verification reads must run inside the fixture tenant's
        // transaction-local GUC scope or they see zero rows. Not a bypass.
        inTenantScope(jdbc, tenantId, () -> {
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_party_addresses WHERE tenant_id=?", Long.class, tenantId)).isOne();
            assertThat(jdbc.queryForObject(
                    "SELECT line1 FROM crm_party_addresses WHERE tenant_id=? AND id=?", String.class,
                    tenantId, addressId)).isEqualTo("٢٥ طريق الملك فهد");
            assertThat(jdbc.queryForObject(
                    "SELECT city FROM crm_party_addresses WHERE tenant_id=? AND id=?", String.class,
                    tenantId, addressId)).isEqualTo("الرياض");
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_account_addresses WHERE tenant_id=?", Long.class, tenantId)).isOne();
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_communication_methods WHERE tenant_id=?", Long.class, tenantId)).isEqualTo(4L);
            assertThat(jdbc.queryForObject(
                    """
                    SELECT normalized_value FROM crm_communication_methods
                    WHERE tenant_id=? AND owner_type='ACCOUNT' AND owner_id=? AND method_type='EMAIL'
                    """, String.class, tenantId, accountId)).isEqualTo("info@arabic.example");
            assertThat(jdbc.queryForObject(
                    """
                    SELECT consent_state_reference FROM crm_communication_methods
                    WHERE tenant_id=? AND owner_type='PERSON' AND owner_id=? AND method_type='EMAIL'
                    """, String.class, tenantId, contactId)).isEqualTo("GRANTED");
        });

        upgrade.migrate();
        inTenantScope(jdbc, tenantId, () -> {
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_party_addresses WHERE tenant_id=?", Long.class, tenantId)).isOne();
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_communication_methods WHERE tenant_id=?", Long.class, tenantId)).isEqualTo(4L);
        });
    }

    @Test
    void databaseRejectsCrossTenantOwnerLinking() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();
        JdbcTemplate jdbc = jdbc();

        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID accountB = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.parse("2026-07-17T10:00:00Z");
        insertTenantAndUser(jdbc, tenantA, userA, "a", now);
        insertTenantAndUser(jdbc, tenantB, userB, "b", now);
        // V20261029_1: crm_accounts is FORCE RLS fail-closed — seed Tenant B's
        // account under Tenant B's transaction-local GUC scope. Not a bypass.
        inTenantScope(jdbc, tenantB, () -> jdbc.update(
                """
                INSERT INTO crm_accounts
                    (id,tenant_id,version,display_name,normalized_name,account_type,lifecycle_status,
                     primary_currency_code,preferred_locale,time_zone,owner_user_id,
                     created_by,updated_by,created_at,updated_at)
                VALUES (?,?,?,?,?,'BUSINESS','ACTIVE','SAR','ar-SA','Asia/Riyadh',?,?,?,?,?)
                """,
                accountB, tenantB, 0L, "Tenant B Account", "tenant b account",
                userB, userB, userB, now, now));

        // Cross-tenant owner linking is rejected by the composite FK
        // (tenant_id, account_id): the probe runs under Tenant A's GUC scope so
        // RLS admits the row attempt and the FK constraint itself fires.
        assertThatThrownBy(() -> inTenantScope(jdbc, tenantA, () -> jdbc.update(
                """
                INSERT INTO crm_party_addresses
                    (id,tenant_id,version,owner_type,owner_id,account_id,contact_id,address_type,
                     line1,city,country_code,primary_address,primary_slot,verified,status,
                     created_by,updated_by,created_at,updated_at)
                VALUES (?, ?, 0, 'ACCOUNT', ?, ?, NULL, 'OFFICE',
                        'Cross Tenant', 'Riyadh', 'SA', FALSE, NULL, FALSE, 'ACTIVE', ?, ?, ?, ?)
                """,
                UUID.randomUUID(), tenantA, accountB, accountB, userA, userA, now, now)))
                .hasMessageContaining("fk_crm_party_addresses_account");
    }

    private static void insertTenantAndUser(
            JdbcTemplate jdbc, UUID tenantId, UUID userId, String suffix, OffsetDateTime now) {
        jdbc.update(
                "INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                tenantId, "Tenant " + suffix,
                "tenant-" + suffix + "-" + tenantId.toString().substring(0, 8),
                "ACTIVE", now, now);
        // FORCE ROW LEVEL SECURITY on public.users (V20261011_3) rejects
        // INSERT INTO users unless the tenant context is bound on the same
        // transaction-bound Connection. The JdbcTemplate uses a
        // DriverManagerDataSource that returns a fresh Connection per call, so
        // a transaction-local context is reset immediately unless wrapped in
        // an explicit TransactionTemplate — the DataSourceTransactionManager
        // binds a Connection to the thread, and JdbcTemplate reuses it for
        // both calls.
        TransactionTemplate tx = new TransactionTemplate(
                new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.executeWithoutResult(s -> {
            bindSignedTenantContextIfAvailable(jdbc, tenantId);
            jdbc.update(
                    """
                    INSERT INTO users
                        (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,?,?)
                    """,
                    userId, tenantId, suffix + "-crm007@example.test", "User " + suffix,
                    "ACTIVE", "dummy", now, now);
        });
    }

    /** FORCE RLS (V20261029_1): tenant-owned CRM rows are fail-closed — run
     *  seed/verification statements inside the HMAC-SIGNED tenant context on
     *  the fixture connection (same pattern as insertTenantAndUser). This
     *  helper only ever runs against the HEAD schema, where the
     *  signed-context protocol objects exist. */
    private static void inTenantScope(JdbcTemplate jdbc, UUID tenantId, Runnable body) {
        TransactionTemplate tx = new TransactionTemplate(
                new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.executeWithoutResult(s -> {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            body.run();
        });
    }

    /**
     * Bind the HMAC-signed tenant context when the V20261124_1 protocol
     * objects exist (schema migrated to HEAD). During the legacy-schema phase
     * of this upgrade test (Flyway target 20260717.3) the protocol objects do
     * not exist yet and public.users carries no RLS at all, so the legacy
     * seed needs no tenant context and none is written (the raw
     * {@code set_config('app.tenant_id', ...)} GUC write is untrusted and
     * fails closed at the enforced HEAD schema, so it is never used).
     */
    private static void bindSignedTenantContextIfAvailable(JdbcTemplate jdbc, UUID tenantId) {
        Boolean protocolInstalled = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                        + " WHERE n.nspname = 'public' AND p.proname = 'app_bind_tenant_ctx')",
                Boolean.class);
        if (Boolean.TRUE.equals(protocolInstalled)) {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
        }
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
}
