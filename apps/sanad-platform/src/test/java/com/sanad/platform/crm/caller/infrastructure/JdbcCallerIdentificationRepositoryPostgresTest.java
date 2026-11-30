package com.sanad.platform.crm.caller.infrastructure;

import com.sanad.platform.crm.caller.domain.CallerCandidate;
import com.sanad.platform.crm.caller.domain.CallerIdentificationRepository;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import com.sanad.platform.test.TenantGucDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G8 caller-candidate repository tests on PostgreSQL Direct (G8-02 §40).
 *
 * <p>Runs ONLY against a real PostgreSQL (CI service container or local dev);
 * skipped gracefully otherwise (mandatory in CI), per the established
 * Crm009 test-environment gate. No Testcontainers.
 */
class JdbcCallerIdentificationRepositoryPostgresTest {

    private static final String PHONE = "+966541234567";

    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private CallerIdentificationRepository repository;
    private TenantGucDataSource gucDs;

    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        try {
            postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        } catch (Throwable ignored) {
            postgresAvailable = false;
        }
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is not available — skipping JdbcCallerIdentificationRepositoryPostgresTest.");
        // G1 signed-context contract (V20261124_1/_2): install the documented
        // fixture signer (disposable fixture topology only) so the tenant-scoped
        // fixture blocks bind the HMAC-signed tenant context for the EXPLICIT
        // tenant parameter — the wrapper's default-tenant binding alone cannot
        // serve cross-tenant seed/verify scopes, and the raw GUC write is
        // untrusted and fails closed.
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

    @BeforeEach
    void migrateAndSeed() {
        Flyway flyway = Flyway.configure()
                .dataSource(MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")),
                        System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                        System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true)
                .load();
        flyway.clean();
        flyway.migrate();
        flyway.validate();

        // FORCE-RLS tenant binding (V20261029_1): every physical connection this
        // fixture hands out carries the session-scoped app.tenant_id GUC — the
        // same identity the application binds per authenticated request. Not a
        // bypass: the fail-closed policy predicate stays authoritative. The
        // default tenant is bound per generated tenant in tenant(...) below.
        DriverManagerDataSource rawDs = new DriverManagerDataSource(
                MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        rawDs.setDriverClassName("org.postgresql.Driver");
        gucDs = new TenantGucDataSource(rawDs, null);
        jdbc = new JdbcTemplate(gucDs);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(gucDs));
        repository = new JdbcCallerIdentificationRepository(new NamedParameterJdbcTemplate(gucDs));
    }

    @Test
    void exactNormalizedLookupFindsVerifiedContact() {
        UUID tenant = tenant("caller-a");
        UUID contactId = contact(tenant, "محمد أحمد", UUID.randomUUID());
        UUID methodId = communicationMethod(tenant, contactId, PHONE, true, "VERIFIED", true, "INTERNAL");

        List<CallerCandidate> candidates = inTenantTransaction(tenant,
                () -> repository.findActiveCallerCandidates(tenant, PHONE));

        assertThat(candidates).hasSize(1);
        CallerCandidate winner = candidates.get(0);
        assertThat(winner.communicationMethodId()).isEqualTo(methodId);
        assertThat(winner.ownerType()).isEqualTo("PERSON");
        assertThat(winner.contactId()).isEqualTo(contactId);
        assertThat(winner.displayName()).isEqualTo("محمد أحمد");
        assertThat(winner.verified()).isTrue();
        assertThat(winner.matchSource()).isEqualTo(CallerCandidate.SOURCE_CANONICAL);
    }

    @Test
    void sameNumberTwoTenantsAreIsolated() {
        UUID tenantA = tenant("caller-iso-a");
        UUID tenantB = tenant("caller-iso-b");
        UUID contactA = contact(tenantA, "عميل أ", UUID.randomUUID());
        UUID contactB = contact(tenantB, "عميل ب", UUID.randomUUID());
        // FORCE-RLS (V20261029_1): cross-tenant seeds run under the owning
        // tenant's scope — fail-closed predicate unchanged, not a bypass.
        TenantGucDataSource.runAsTenant(tenantA, () ->
                communicationMethod(tenantA, contactA, PHONE, false, "UNVERIFIED", false, "INTERNAL"));
        TenantGucDataSource.runAsTenant(tenantB, () ->
                communicationMethod(tenantB, contactB, PHONE, false, "UNVERIFIED", false, "INTERNAL"));

        List<CallerCandidate> onlyA = inTenantTransaction(tenantA,
                () -> repository.findActiveCallerCandidates(tenantA, PHONE));
        List<CallerCandidate> onlyB = inTenantTransaction(tenantB,
                () -> repository.findActiveCallerCandidates(tenantB, PHONE));

        assertThat(onlyA).hasSize(1);
        assertThat(onlyA.get(0).contactId()).isEqualTo(contactA);
        assertThat(onlyB).hasSize(1);
        assertThat(onlyB.get(0).contactId()).isEqualTo(contactB);
        assertThat(onlyA.get(0).contactId()).isNotEqualTo(onlyB.get(0).contactId());
    }

    @Test
    void methodTypeFilteringExcludesFaxAndSms() {
        UUID tenant = tenant("caller-mt");
        UUID contactId = contact(tenant, "شخص فاكس", UUID.randomUUID());
        UUID mobile = communicationMethodType(tenant, contactId, "MOBILE", PHONE);
        UUID fax = communicationMethodType(tenant, contactId, "FAX", PHONE);
        communicationMethodType(tenant, contactId, "SMS", PHONE);

        List<CallerCandidate> candidates = inTenantTransaction(tenant,
                () -> repository.findActiveCallerCandidates(tenant, PHONE));

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).communicationMethodId()).isEqualTo(mobile);
        assertThat(fax).isNotNull();
    }

    @Test
    void archivedAndInactiveRowsAreIgnored() {
        UUID tenant = tenant("caller-st");
        UUID contactId = contact(tenant, "شخص معطل", UUID.randomUUID());
        communicationMethodStatus(tenant, contactId, PHONE, "ARCHIVED");
        communicationMethodStatus(tenant, contactId, PHONE, "INACTIVE");

        List<CallerCandidate> candidates = inTenantTransaction(tenant,
                () -> repository.findActiveCallerCandidates(tenant, PHONE));
        assertThat(candidates).isEmpty();
    }

    @Test
    void inactiveOwnerIsIgnored() {
        UUID tenant = tenant("caller-owner");
        UUID inactiveContact = contact(tenant, "شخص شبيه محذوف", UUID.randomUUID());
        // UPDATE crm_contacts requires the signed tenant context under FORCE
        // RLS (V20260823_1) — raw GUC writes fail closed since V20261124_2.
        transactions.executeWithoutResult(s -> {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenant);
            jdbc.update("UPDATE crm_contacts SET lifecycle_status='INACTIVE' WHERE id=? AND tenant_id=?", inactiveContact, tenant);
        });
        communicationMethod(tenant, inactiveContact, PHONE, false, "UNVERIFIED", false, "INTERNAL");

        List<CallerCandidate> candidates = inTenantTransaction(tenant,
                () -> repository.findActiveCallerCandidates(tenant, PHONE));
        assertThat(candidates).isEmpty();
    }

    @Test
    void duplicateSameTenantReturnsBothRows() {
        UUID tenant = tenant("caller-dup");
        UUID first = contact(tenant, "أحمد الأول", UUID.randomUUID());
        UUID second = contact(tenant, "أحمد الثاني", UUID.randomUUID());
        communicationMethod(tenant, first, PHONE, true, "VERIFIED", false, "INTERNAL");
        communicationMethod(tenant, second, PHONE, true, "VERIFIED", false, "INTERNAL");

        List<CallerCandidate> candidates = inTenantTransaction(tenant,
                () -> repository.findActiveCallerCandidates(tenant, PHONE));

        assertThat(candidates).hasSize(2);
        // Deterministic repository ordering: same rank → updated_at ASC, id ASC.
        assertThat(candidates.get(0).contactId()).isNotEqualTo(candidates.get(1).contactId());
    }

    @Test
    void lookupQueryUsesTheCommittedIndex() {
        UUID tenant = tenant("caller-plan");
        // Enough rows that PostgreSQL chooses the index for an exact equality.
        for (int i = 0; i < 2000; i++) {
            UUID c = contact(tenant, "كثافة " + i, UUID.randomUUID());
            communicationMethod(tenant, c, "+9665" + String.format("%08d", (i % 89999999) + 10000000),
                    false, "UNVERIFIED", false, "INTERNAL");
        }
        UUID target = contact(tenant, "الهدف", UUID.randomUUID());
        communicationMethod(tenant, target, PHONE, true, "VERIFIED", true, "INTERNAL");

        // Deterministic planner state: the shared table accumulates rows from
        // other suites, so without ANALYZE the planner picks between the two
        // committed index candidates (lookup vs privacy) based on drifted
        // statistics — CI flake observed during G8-04 reintegration.
        jdbc.update("ANALYZE crm_communication_methods");
        List<Map<String, Object>> plan = jdbc.queryForList(
                "EXPLAIN SELECT cm.id FROM crm_communication_methods cm " +
                        "WHERE cm.tenant_id = ? AND cm.method_type IN ('PHONE','MOBILE') " +
                        "AND cm.normalized_value = ? AND cm.status = 'ACTIVE'",
                tenant, PHONE);
        String planText = plan.toString();
        assertThat(planText)
                .as("query plan must be served by a committed index on crm_communication_methods: %s", planText)
                .containsPattern("Index Scan using idx_crm_communication_methods_(lookup|privacy)");
        assertThat(planText).doesNotContain("Seq Scan");
    }

    @Test
    void leadFallbackMatchesExactLegacyFormsOnly() {
        UUID tenant = tenant("caller-lead");
        lead(tenant, "عميل محتمل", "شركة ناشئة", "0541234567", "NEW");
        lead(tenant, "مستبعد", "شركة مؤرشفة", PHONE, "ARCHIVED");

        List<CallerCandidate> leads = inTenantTransaction(tenant,
                () -> repository.findActiveLeadCandidates(tenant, PHONE));

        assertThat(leads).hasSize(1);
        assertThat(leads.get(0).displayName()).isEqualTo("عميل محتمل");
        assertThat(leads.get(0).matchSource()).isEqualTo(CallerCandidate.SOURCE_LEGACY_LEAD_PHONE);
        assertThat(leads.get(0).accountName()).isEqualTo("شركة ناشئة");
    }

    @Test
    void legacyPhoneFormsDerivationIsDeterministic() {
        // Saudi numbers derive four exact legacy representations.
        assertThat(CallerIdentificationRepository.legacyLeadPhoneForms("+966541234567"))
                .containsExactly("+966541234567", "966541234567", "541234567", "0541234567");
        // Non-966 numbers have no known national/CC split: the deterministic set
        // is {E.164, digits-with-CC, zero-prefixed digits} — exact equality only.
        assertThat(CallerIdentificationRepository.legacyLeadPhoneForms("+971501234567"))
                .containsExactly("+971501234567", "971501234567", "0971501234567");
        assertThat(CallerIdentificationRepository.legacyLeadPhoneForms(null)).isEmpty();
    }

    // ===== fixtures =====

    private UUID tenant(String key) {
        UUID id = UUID.randomUUID();
        // FORCE-RLS (V20261029_1): bind the fixture to the freshly generated
        // tenant — fail-closed predicate unchanged, not a bypass.
        gucDs.setDefaultTenant(id);
        Instant now = Instant.now();
        jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) " +
                        "VALUES (?,?,?,'ACTIVE',?,?)",
                id, key, key + "-" + id.toString().substring(0, 8),
                java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        return id;
    }

    private UUID contact(UUID tenantId, String displayName, UUID userId) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        transactions.executeWithoutResult(s -> {
            // Signed bind for the EXPLICIT tenant parameter (V20261124_2:
            // the raw set_config write is untrusted and fails closed, and the
            // wrapper's default-tenant binding may not match this call's
            // tenant in cross-tenant seed scopes).
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            jdbc.update("INSERT INTO crm_contacts (id,tenant_id,version,account_id,given_name,family_name,display_name," +
                            "normalized_name,preferred_locale,time_zone,lifecycle_status,owner_user_id,consent_summary," +
                            "created_by,updated_by,created_at,updated_at) " +
                            "VALUES (?,?,0,NULL,?,?,?,?,'ar-SA','Asia/Riyadh','ACTIVE',?,'GRANTED',?,?,?,?)",
                    id, tenantId, displayName.substring(0, 1), displayName.substring(Math.min(1, displayName.length() - 1)),
                    displayName, displayName.toLowerCase(), userId, userId, userId,
                    java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        });
        return id;
    }

    private UUID communicationMethod(UUID tenantId, UUID contactId, String phone,
                                     boolean verified, String verification, boolean preferred, String privacy) {
        return communicationMethod(tenantId, contactId, "MOBILE", phone, "ACTIVE",
                verified, verification, preferred, privacy);
    }

    private UUID communicationMethodType(UUID tenantId, UUID contactId, String type, String phone) {
        return communicationMethod(tenantId, contactId, type, phone, "ACTIVE",
                false, "UNVERIFIED", false, "INTERNAL");
    }

    private UUID communicationMethodStatus(UUID tenantId, UUID contactId, String phone, String status) {
        return communicationMethod(tenantId, contactId, "MOBILE", phone, status,
                false, "UNVERIFIED", false, "INTERNAL");
    }

    private UUID communicationMethod(UUID tenantId, UUID contactId, String type, String phone, String status,
                                     boolean verified, String verification, boolean preferred, String privacy) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        java.sql.Timestamp timestamp = java.sql.Timestamp.from(now);
        UUID actor = UUID.randomUUID();
        UUID updater = UUID.randomUUID();
        jdbc.update("INSERT INTO crm_communication_methods (id,tenant_id,version,owner_type,owner_id,account_id," +
                        "contact_id,method_type,raw_value,normalized_value,display_value,label,preferred,preferred_slot," +
                        "verified,verification_status,privacy_classification,consent_state_reference,usage_purpose,status," +
                        "created_by,updated_by,created_at,updated_at) " +
                        "VALUES (?,?,0,'PERSON',?,NULL,?,?,?,?,?,'Mobile',?,?,?,?,?,?,?,?,?,?,?,?)",
                id, tenantId, contactId, contactId, type, phone, phone, phone,
                preferred, preferred ? 1 : null, verified, verification, privacy, "C-REF-G8", "BUSINESS",
                status, actor, updater, timestamp, timestamp);
        return id;
    }

    private UUID lead(UUID tenantId, String displayName, String company, String phone, String status) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO crm_leads (id,tenant_id,version,display_name,normalized_name,company_name,phone," +
                        "source,status,owner_user_id,created_by,updated_by,created_at,updated_at) " +
                        "VALUES (?,?,0,?,?,?,?,'PHONE_CALL',?,?,?,?,?,?)",
                id, tenantId, displayName, displayName.toLowerCase(), company, phone, status,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        return id;
    }

    /**
     * Test-only helper: run an action inside a transaction with the
     * HMAC-SIGNED tenant context bound for the EXPLICIT tenant parameter (the
     * raw GUC write is untrusted and fails closed since V20261124_2, and the
     * {@link TenantGucDataSource} default-tenant binding cannot serve
     * cross-tenant scopes). Without this wrapper the manually-constructed
     * repository (no Spring proxy) skips
     * {@link com.sanad.platform.security.rls.TenantRlsConnectionHandler}
     * and RLS hides every tenant-scoped row.
     */
    private <T> T inTenantTransaction(UUID tenantId, java.util.function.Supplier<T> action) {
        return transactions.execute(s -> {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            return action.get();
        });
    }
}
