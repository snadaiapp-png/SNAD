package com.sanad.platform.crm.calls;

import com.sanad.platform.crm.calls.domain.CallDirection;
import com.sanad.platform.crm.calls.domain.CallDisposition;
import com.sanad.platform.crm.calls.domain.CallEvent;
import com.sanad.platform.crm.calls.domain.CallEventRepository;
import com.sanad.platform.crm.calls.domain.CallStatus;
import com.sanad.platform.crm.calls.infrastructure.JdbcCallEventRepository;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * crm_call_events PostgreSQL Direct tests (G8-03 §63): migration chain,
 * RLS + FORCE, tenant isolation, unique idempotency, indexes, transitions.
 */
class JdbcCallEventRepositoryPostgresTest {

    private JdbcTemplate jdbc;
    private NamedParameterJdbcTemplate namedJdbc;
    private TransactionTemplate transactions;
    private CallEventRepository repository;

    @BeforeAll
    static void requirePostgreSql() {
        boolean available;
        available = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(available,
                "PostgreSQL Direct is not available — skipping JdbcCallEventRepositoryPostgresTest.");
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

        DriverManagerDataSource ds = new DriverManagerDataSource(
                MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        ds.setDriverClassName("org.postgresql.Driver");
        jdbc = new JdbcTemplate(ds);
        namedJdbc = new NamedParameterJdbcTemplate(ds);
        transactions = new TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        repository = new JdbcCallEventRepository(namedJdbc);
        // G1 signed-context contract (V20261124_1/_2): no Spring context runs
        // here, so install the documented fixture signer (disposable fixture
        // topology only) — the raw GUC write is untrusted and fails closed,
        // so the fixtures bind the HMAC-signed tenant context instead.
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"), true),
                true));
    }

    /**
     * Execute work inside a Spring transaction with the HMAC-SIGNED tenant
     * context bound (slot → mint → SECURITY DEFINER verify) so that
     * FORCE-RLS table crm_call_events accepts INSERT/UPDATE/SELECT
     * operations for the tenant. The context is transaction-local and
     * automatically reset on commit/rollback.
     */
    private <T> T inTenant(UUID tenantId, Supplier<T> work) {
        return transactions.execute(status -> {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            return work.get();
        });
    }

    private void inTenantVoid(UUID tenantId, Runnable work) {
        transactions.executeWithoutResult(status -> {
            new TenantRlsTransactionContext(jdbc).applyForCurrentTransaction(tenantId);
            work.run();
        });
    }

    private CallEvent event(UUID tenant, String callId, CallStatus status) {
        return new CallEvent(UUID.randomUUID(), tenant, 0L, "NATIVE", callId,
                CallDirection.INBOUND, CallEvent.CallerSourceOfRecord.ANDROID_CALL,
                "+966541234567", null, CallEvent.MATCH_UNKNOWN, null, null, null, null,
                null, null, null, status, Instant.parse("2026-08-20T10:00:00Z"),
                status == CallStatus.ANSWERED ? Instant.parse("2026-08-20T10:00:05Z") : null,
                null, null, null, UUID.randomUUID(), UUID.randomUUID(),
                Instant.parse("2026-08-20T10:00:00Z"), Instant.parse("2026-08-20T10:00:00Z"));
    }

    @Test
    void migrationChainIncludesCallEventsWithRlsForced() {
        Map<String, Object> rls = jdbc.queryForMap(
                "SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE relname = 'crm_call_events'");
        assertThat(rls.get("relrowsecurity")).isEqualTo(true);
        assertThat(rls.get("relforcerowsecurity")).isEqualTo(true);
        List<Map<String, Object>> policies = jdbc.queryForList(
                "SELECT policyname FROM pg_policies WHERE tablename = 'crm_call_events'");
        assertThat(policies).extracting(p -> p.get("policyname"))
                .contains("call_events_tenant_isolation");
        List<Map<String, Object>> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE tablename = 'crm_call_events'");
        assertThat(indexes).extracting(i -> i.get("indexname"))
                .contains("uq_crm_call_events_provider_call",
                        "idx_crm_call_events_matched_entity",
                        "idx_crm_call_events_agent",
                        "idx_crm_call_events_status",
                        "idx_crm_call_events_from_number");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM access_capabilities " +
                "WHERE code IN ('CRM.CALL_EVENT.READ','CRM.CALL_EVENT.WRITE') AND status='ACTIVE'", Long.class))
                .isEqualTo(2L);
    }

    @Test
    void createGetAndFindByProviderCallId() {
        UUID tenant = tenant("ce-1");
        CallEvent created = inTenant(tenant, () -> repository.create(tenant, UUID.randomUUID(),
                event(tenant, "call-1", CallStatus.RINGING), Instant.parse("2026-08-20T10:00:00Z")));

        inTenantVoid(tenant, () -> {
            assertThat(repository.get(tenant, created.id())).isPresent();
            assertThat(repository.findByProviderCallId(tenant, "NATIVE", "call-1")).isPresent();
        });
        // Same provider call id in ANOTHER tenant is a DIFFERENT aggregate.
        UUID otherTenant = tenant("ce-other");
        inTenantVoid(otherTenant, () -> {
            assertThat(repository.findByProviderCallId(otherTenant, "NATIVE", "call-1")).isEmpty();
        });
    }

    @Test
    void duplicateProviderCallIdIsRejectedByUniqueConstraint() {
        UUID tenant = tenant("ce-2");
        inTenantVoid(tenant, () -> repository.create(tenant, UUID.randomUUID(),
                event(tenant, "dup-1", CallStatus.RINGING), Instant.parse("2026-08-20T10:00:00Z")));

        assertThatThrownBy(() -> inTenant(tenant, () -> repository.create(tenant, UUID.randomUUID(),
                event(tenant, "dup-1", CallStatus.RINGING), Instant.parse("2026-08-20T10:00:01Z"))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void transitionBumpsVersionAndCompleteSetsDuration() {
        UUID tenant = tenant("ce-3");
        CallEvent created = inTenant(tenant, () -> repository.create(tenant, UUID.randomUUID(),
                event(tenant, "t-1", CallStatus.RINGING), Instant.parse("2026-08-20T10:00:00Z")));

        CallEvent answered = inTenant(tenant, () -> repository.transition(tenant, created.id(),
                created.version(), UUID.randomUUID(), CallStatus.ANSWERED,
                Instant.parse("2026-08-20T10:00:05Z"), Instant.parse("2026-08-20T10:00:05Z")));
        assertThat(answered.version()).isEqualTo(1);
        assertThat(answered.answeredAt()).isEqualTo(Instant.parse("2026-08-20T10:00:05Z"));

        CallEvent completed = inTenant(tenant, () -> repository.complete(tenant, created.id(),
                answered.version(), UUID.randomUUID(), CallStatus.COMPLETED,
                Instant.parse("2026-08-20T10:00:30Z"), 25,
                CallDisposition.CONNECTED, Instant.parse("2026-08-20T10:00:30Z")));
        assertThat(completed.status()).isEqualTo(CallStatus.COMPLETED);
        assertThat(completed.durationSeconds()).isEqualTo(25);
        assertThat(completed.disposition()).isEqualTo(CallDisposition.CONNECTED);
    }

    @Test
    void listIsTenantScopedAndBounded() {
        UUID tenantA = tenant("ce-4a");
        UUID tenantB = tenant("ce-4b");
        for (int i = 0; i < 3; i++) {
            int idx = i;
            inTenantVoid(tenantA, () -> repository.create(tenantA, UUID.randomUUID(),
                    event(tenantA, "l-a-" + idx, CallStatus.RINGING),
                    Instant.parse("2026-08-20T10:00:0" + idx + "Z")));
        }
        inTenantVoid(tenantB, () -> repository.create(tenantB, UUID.randomUUID(),
                event(tenantB, "l-b-1", CallStatus.RINGING), Instant.parse("2026-08-20T10:00:00Z")));

        List<CallEvent> onlyA = inTenant(tenantA, () -> repository.list(tenantA, null, 0, null, 10));
        assertThat(onlyA).hasSize(3);
        List<CallEvent> onlyB = inTenant(tenantB, () -> repository.list(tenantB, null, 0, null, 10));
        assertThat(onlyB).hasSize(1);
    }

    private UUID tenant(String key) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) " +
                        "VALUES (?,?,?,'ACTIVE',?,?)",
                id, key, key + "-" + id.toString().substring(0, 8),
                java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        return id;
    }
}
