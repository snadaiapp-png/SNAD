package com.sanad.platform.crm.collaboration;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.test.MigrationTestSchemaSupport;
import com.sanad.platform.test.TenantGucDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 1 — CRM Collaboration & Event Foundation schema verification.
 *
 * <p>PostgreSQL Direct test that migrates the full CRM schema (including
 * V20260822_1 / V20260822_2) and verifies the foundation columns, CHECK
 * constraints, and FORCE RLS posture required by the collaboration
 * specification.
 *
 * <p>Uses the Crm009TestEnvironment PostgreSQL-Direct gate
 * (Docker/Testcontainers OUT_OF_SCOPE) and operates directly on the
 * configured {@code sanad} database (per the established
 * {@code CrmRepositoryPostgresTestBase} pattern). Flyway {@code clean()}
 * is enabled so each test class starts from a fully migrated schema.
 */
@DisplayName("Task 1 — CRM collaboration event foundation schema (PostgreSQL Direct)")
class CrmCollaborationSchemaPostgresTest {

    private static final String BASE_JDBC_URL = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad");
    private static final String USERNAME = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_USERNAME", "sanad");
    private static final String PASSWORD = System.getenv().getOrDefault(
            "SPRING_DATASOURCE_PASSWORD", "");
    private static final String JDBC_URL =
            MigrationTestSchemaSupport.getIsolatedJdbcUrl(BASE_JDBC_URL);

    private NamedParameterJdbcTemplate jdbc;

    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        try {
            postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip(
                    "CrmCollaborationSchemaPostgresTest");
        } catch (Throwable ignored) {
            postgresAvailable = false;
        }
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is not available — skipping CrmCollaborationSchemaPostgresTest.");
        MigrationTestSchemaSupport.ensureDatabase(BASE_JDBC_URL, USERNAME, PASSWORD);
    }

    @BeforeEach
    void migrateSchema() throws java.sql.SQLException {
        Flyway flyway = Flyway.configure()
                .dataSource(JDBC_URL, USERNAME, PASSWORD)
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true)
                .load();
        flyway.clean();
        flyway.migrate();
        flyway.validate();

        // Use a SingleConnectionDataSource so every JdbcTemplate operation in
        // the test shares one physical Connection (a fresh DriverManagerDataSource
        // would return a new physical Connection for every query).
        // G1 signed-context contract (V20261124_1/_2): the session-level raw GUC
        // write of the legacy fixture is untrusted and fails closed, so the
        // DataSource is wrapped in TenantGucDataSource, which executes the HMAC
        // SIGNED binding per acquisition (one explicit transaction per acquisition,
        // committed on release — the same persistence semantics the legacy
        // autocommit fixture had). Tenant-scoped statements select their tenant
        // via TenantGucDataSource.runAsTenant(...); acquisitions without an
        // override bind the seed tenant generated below.
        seedTenantId = java.util.UUID.randomUUID();
        SingleConnectionDataSource ds = new SingleConnectionDataSource(JDBC_URL, USERNAME, PASSWORD, true);
        ds.setDriverClassName("org.postgresql.Driver");
        TenantGucDataSource tenantBoundDs = new TenantGucDataSource(ds, seedTenantId);
        jdbc = new NamedParameterJdbcTemplate(tenantBoundDs);
        // Seed the RLS-off control-plane tenant row on the RAW connection —
        // tenants needs no tenant binding. The legacy "SET app.tenant_id"
        // statement is gone (replaced by the wrapper's signed binding).
        java.sql.Connection conn = ds.getConnection();
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    INSERT INTO tenants (id, name, subdomain, status, created_at, updated_at)
                    VALUES ('""" + seedTenantId + "', 'rls-seed', 'rls-seed', 'ACTIVE', "
                    + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
        }
        // do NOT close conn — SingleConnectionDataSource + suppressClose
        // means close() is a no-op on the proxy anyway, and we want the
        // physical Connection to stay with the DataSource.
    }

    private java.util.UUID seedTenantId;

    @Test
    @DisplayName("foundation schema has required columns and role constraint")
    void foundationSchemaHasRequiredColumnsAndRoleConstraint() {
        // role column on crm_entity_participants
        List<String> participantColumns = columnsOf("crm_entity_participants");
        assertThat(participantColumns).contains(
                "id", "tenant_id", "version", "entity_type", "entity_id",
                "user_id", "role", "added_at", "added_by",
                "removed_at", "removed_by");

        // CHECK constraint allows only COLLABORATOR / WATCHER — not OWNER / REVIEWER.
        java.util.UUID tenant = insertTenant();
        // Every tenant-scoped statement below runs under the HMAC SIGNED binding
        // for the freshly inserted tenant (TenantGucDataSource.runAsTenant). The
        // expected-failure assertions must be rejected by the schema constraints —
        // not by an RLS context mismatch — so the signed context is mandatory here.
        TenantGucDataSource.runAsTenant(tenant, () -> {
            java.util.UUID entity = java.util.UUID.randomUUID();
            java.util.UUID user = java.util.UUID.randomUUID();
            // Seed a real contact for the V3 integrity trigger (FOR KEY SHARE validation)
            // Note: the seeded contact owner is `user`, so the same user cannot also be a
            // CONTACT participant after V20260823_2 (CRM_CONTACT_OWNER_CANNOT_PARTICIPATE).
            // Use a second user for the participant role assertions.
            java.util.UUID participantUser = java.util.UUID.randomUUID();
            // Ensure participantUser exists so crm_entity_participants.added_by FK is satisfied.
            jdbc.update("""
                    INSERT INTO users (id, tenant_id, email, display_name, status, password_hash, created_at, updated_at)
                    VALUES (:id, :t, :email, :name, 'ACTIVE', 'dummy', NOW(), NOW())
                    ON CONFLICT (id) DO NOTHING
                    """, new MapSqlParameterSource()
                    .addValue("id", participantUser)
                    .addValue("t", tenant)
                    .addValue("email", "schema-" + participantUser + "@snad.test")
                    .addValue("name", "Schema Test User"));
            seedContactForParticipantTest(tenant, entity, user);
            // C3 (V20260823_2) makes one-active-role-per-user-per-CONTACT the rule:
            // a second active role for the same user on the same CONTACT is rejected
            // by the partial unique index `uk_crm_contact_participant_active_user`.
            insertActiveParticipant(tenant, entity, "CONTACT", participantUser, "COLLABORATOR");
            assertThatThrownBy(() -> insertActiveParticipant(tenant, entity, "CONTACT", participantUser, "WATCHER"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertActiveParticipant(tenant, entity, "CONTACT", participantUser, "OWNER"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertActiveParticipant(tenant, entity, "CONTACT", participantUser, "REVIEWER"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            // entity_type CHECK — CONTACT / TASK / CASE only.
            assertThatThrownBy(() -> insertActiveParticipant(tenant, entity, "LEAD", user, "COLLABORATOR"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insertActiveParticipant(tenant, entity, "ACCOUNT", user, "COLLABORATOR"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            // crm_event_outbox.correlation_id present.
            List<String> outboxColumns = columnsOf("crm_event_outbox");
            assertThat(outboxColumns).contains(
                    "id", "tenant_id", "version", "event_type", "summary_key",
                    "payload_json", "metadata_json", "correlation_id", "causation_id",
                    "schema_version", "status", "attempt_count", "last_error",
                    "available_at", "claimed_at", "published_at",
                    "created_at", "updated_at");

            // status CHECK — PENDING / PROCESSING / PUBLISHED / FAILED only.
            assertThatThrownBy(() -> insertOutboxRow(tenant, "ZOMBIE"))
                    .isInstanceOf(DataIntegrityViolationException.class);

            // schema_version CHECK — must be > 0.
            assertThatThrownBy(() -> insertOutboxRowWithSchemaVersion(tenant, 0))
                    .isInstanceOf(DataIntegrityViolationException.class);

            // attempt_count CHECK — must be >= 0.
            assertThatThrownBy(() -> insertOutboxRowWithAttemptCount(tenant, -1))
                    .isInstanceOf(DataIntegrityViolationException.class);

            // New crm_timeline_events structured columns.
            List<String> timelineColumns = columnsOf("crm_timeline_events");
            assertThat(timelineColumns).contains(
                    "summary_key", "metadata_json", "correlation_id", "causation_id", "schema_version");

            // Legacy columns preserved (the existing JdbcTimelineEventAdapter INSERT must not break).
            assertThat(timelineColumns).contains(
                    "id", "tenant_id", "subject_type", "subject_id", "event_type",
                    "summary", "source_type", "source_id", "occurred_at", "created_by");

            // schema_version has a NOT NULL DEFAULT 1 — legacy INSERTs that omit it
            // must still succeed.
            java.util.UUID timelineId = java.util.UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO crm_timeline_events (id, tenant_id, subject_type, subject_id, event_type,
                        summary, source_type, source_id, occurred_at, created_by)
                    VALUES (:id, :tenantId, 'CONTACT', :subjectId, 'crm.contact.created',
                        'Contact created', 'CRM_CONTACT', :subjectId, CURRENT_TIMESTAMP, :actorId)
                    """, new MapSqlParameterSource()
                    .addValue("id", timelineId)
                    .addValue("tenantId", tenant)
                    .addValue("subjectId", entity)
                    .addValue("actorId", user));
            Integer legacySchemaVersion = jdbc.queryForObject(
                    "SELECT schema_version FROM crm_timeline_events WHERE id = :id",
                    new MapSqlParameterSource("id", timelineId), Integer.class);
            assertThat(legacySchemaVersion).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("V4 outbox contract alignment: aggregate_type / aggregate_id columns + claim_due index")
    void v4OutboxContractAlignmentAddsAggregateColumnsAndClaimDueIndex() {
        // V4 additive columns — nullable at schema level so historical rows
        // remain valid. Domain enforcement (CrmEventEnvelope) guarantees
        // both fields are non-null on every Task 5 application append.
        List<String> outboxColumns = columnsOf("crm_event_outbox");
        assertThat(outboxColumns).contains("aggregate_type", "aggregate_id");

        // The new partial index must include 'FAILED' in its predicate so
        // failed events are picked up by retry claims. The old idx_crm_event_outbox_due
        // is intentionally NOT dropped in V4.
        Boolean claimDueIndexExists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pg_indexes
                    WHERE schemaname = 'public'
                      AND indexname = 'idx_crm_event_outbox_claim_due'
                )
                """, Map.of(), Boolean.class);
        assertThat(claimDueIndexExists)
                .as("V4 must create idx_crm_event_outbox_claim_due")
                .isTrue();

        // Verify the new index predicate includes 'FAILED' by inspecting
        // the indexdef returned by pg_indexes (which contains the full
        // CREATE INDEX statement including the WHERE clause).
        String indexDef = jdbc.queryForObject("""
                SELECT COALESCE(
                    (SELECT indexdef FROM pg_catalog.pg_indexes
                      WHERE schemaname = 'public'
                        AND indexname = 'idx_crm_event_outbox_claim_due'
                      LIMIT 1),
                    '')
                """, Map.of(), String.class);
        assertThat(indexDef)
                .as("idx_crm_event_outbox_claim_due predicate must include 'FAILED'")
                .contains("FAILED");
        assertThat(indexDef)
                .as("idx_crm_event_outbox_claim_due predicate must include 'PENDING'")
                .contains("PENDING");

        // The old idx_crm_event_outbox_due must NOT have been dropped by V4.
        Boolean oldDueIndexStillExists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pg_indexes
                    WHERE schemaname = 'public'
                      AND indexname = 'idx_crm_event_outbox_due'
                )
                """, Map.of(), Boolean.class);
        assertThat(oldDueIndexStillExists)
                .as("V4 must NOT drop the legacy idx_crm_event_outbox_due")
                .isTrue();
    }

    @Test
    @DisplayName("participant and outbox tables use forced RLS")
    void participantAndOutboxTablesUseForcedRls() {
        // COALESCE + LIMIT 1 — safe pattern that returns a single row even when
        // no pg_class entry is found, so queryForObject cannot throw
        // EmptyResultDataAccessException on a freshly migrated schema.
        Boolean participantForced = jdbc.queryForObject("""
                SELECT COALESCE(
                    (SELECT relforcerowsecurity
                       FROM pg_class
                      WHERE relname = 'crm_entity_participants'
                        AND relkind = 'r'
                      LIMIT 1),
                    false)
                """, Map.of(), Boolean.class);
        assertThat(participantForced)
                .as("crm_entity_participants must have FORCE ROW LEVEL SECURITY")
                .isTrue();

        Boolean outboxForced = jdbc.queryForObject("""
                SELECT COALESCE(
                    (SELECT relforcerowsecurity
                       FROM pg_class
                      WHERE relname = 'crm_event_outbox'
                        AND relkind = 'r'
                      LIMIT 1),
                    false)
                """, Map.of(), Boolean.class);
        assertThat(outboxForced)
                .as("crm_event_outbox must have FORCE ROW LEVEL SECURITY")
                .isTrue();

        Boolean timelineForced = jdbc.queryForObject("""
                SELECT COALESCE(
                    (SELECT relforcerowsecurity
                       FROM pg_class
                      WHERE relname = 'crm_timeline_events'
                        AND relkind = 'r'
                      LIMIT 1),
                    false)
                """, Map.of(), Boolean.class);
        assertThat(timelineForced)
                .as("crm_timeline_events must have FORCE ROW LEVEL SECURITY (legacy policy replaced)")
                .isTrue();
    }

    @Test
    @DisplayName("schema verification uses isolated test_migration database (not shared sanad)")
    void schemaVerificationUsesIsolatedMigrationDatabase() {
        String database = jdbc.queryForObject(
                "SELECT current_database()", Map.of(), String.class);
        assertThat(database)
                .as("schema test must operate on test_migration, not shared sanad")
                .isEqualTo(MigrationTestSchemaSupport.ISOLATED_DB_NAME);
    }

    // ---------- helpers ----------

    private List<String> columnsOf(String tableName) {
        return jdbc.query("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = :table
                ORDER BY ordinal_position
                """, new MapSqlParameterSource("table", tableName),
                (rs, rowNum) -> rs.getString("column_name"));
    }

    private java.util.UUID insertTenant() {
        java.util.UUID tenantId = java.util.UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tenants (id, name, subdomain, status, created_at, updated_at)
                VALUES (:id, :name, :subdomain, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, new MapSqlParameterSource()
                .addValue("id", tenantId)
                .addValue("name", "collab-" + tenantId.toString().substring(0, 8))
                .addValue("subdomain", "col-" + tenantId.toString().substring(0, 8)));
        // The tenant row itself is RLS-off control-plane data; the SIGNED RLS
        // scope for the FORCE-RLS tables (crm_entity_participants /
        // crm_event_outbox) is selected by the caller via
        // TenantGucDataSource.runAsTenant(tenant, ...) — the raw
        // set_config GUC write of the legacy fixture is gone (untrusted since
        // V20261124_2).
        return tenantId;
    }

    private void seedContactForParticipantTest(java.util.UUID tenantId, java.util.UUID contactId, java.util.UUID userId) {
        // Insert a real crm_contacts row so the V3 integrity trigger (PERFORM ... FOR KEY SHARE)
        // finds the authoritative entity during participant INSERT validation.
        jdbc.update("""
                INSERT INTO crm_contacts (id, tenant_id, version, given_name, display_name,
                    normalized_name, lifecycle_status, created_by, updated_by, created_at, updated_at)
                VALUES (:id, :tenantId, 0, 'Test', 'Test Contact', 'test-contact',
                    'ACTIVE', :userId, :userId, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, new MapSqlParameterSource()
                .addValue("id", contactId)
                .addValue("tenantId", tenantId)
                .addValue("userId", userId));
    }

    private void insertActiveParticipant(java.util.UUID tenantId, java.util.UUID entityId,
                                          String entityType, java.util.UUID userId, String role) {
        jdbc.update("""
                INSERT INTO crm_entity_participants
                    (id, tenant_id, version, entity_type, entity_id, user_id, role,
                     added_at, added_by)
                VALUES (:id, :tenantId, 0, :entityType, :entityId, :userId, :role,
                    CURRENT_TIMESTAMP, :userId)
                """, new MapSqlParameterSource()
                .addValue("id", java.util.UUID.randomUUID())
                .addValue("tenantId", tenantId)
                .addValue("entityType", entityType)
                .addValue("entityId", entityId)
                .addValue("userId", userId)
                .addValue("role", role));
    }

    private void insertOutboxRow(java.util.UUID tenantId, String status) {
        insertOutboxRowWithSchemaVersion(tenantId, status, 1, 0);
    }

    private void insertOutboxRowWithSchemaVersion(java.util.UUID tenantId, int schemaVersion) {
        insertOutboxRowWithSchemaVersion(tenantId, "PENDING", schemaVersion, 0);
    }

    private void insertOutboxRowWithAttemptCount(java.util.UUID tenantId, int attemptCount) {
        insertOutboxRowWithSchemaVersion(tenantId, "PENDING", 1, attemptCount);
    }

    private void insertOutboxRowWithSchemaVersion(java.util.UUID tenantId, String status,
                                                   int schemaVersion, int attemptCount) {
        jdbc.update("""
                INSERT INTO crm_event_outbox
                    (id, tenant_id, version, event_type, payload_json,
                     schema_version, status, attempt_count,
                     available_at, created_at, updated_at)
                VALUES (:id, :tenantId, 0, 'crm.collaboration.participant.added', '{}',
                    :schemaVersion, :status, :attemptCount,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, new MapSqlParameterSource()
                .addValue("id", java.util.UUID.randomUUID())
                .addValue("tenantId", tenantId)
                .addValue("schemaVersion", schemaVersion)
                .addValue("status", status)
                .addValue("attemptCount", attemptCount));
    }
}
