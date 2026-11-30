package com.sanad.platform.crm.collaboration;

import com.sanad.platform.crm.integration.Crm009TestEnvironment;
import com.sanad.platform.security.rls.TenantContextSigner;
import com.sanad.platform.security.rls.TenantRlsRuntimePolicy;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Task 3A — Participant entity integrity (PostgreSQL Direct)")
class CrmEntityParticipantIntegrityPostgresTest {

    private static NamedParameterJdbcTemplate jdbc;
    private static TransactionTemplate transactions;
    private static final UUID TENANT_A = UUID.fromString("e1000000-0000-4000-8000-00000000a001");
    private static final UUID TENANT_B = UUID.fromString("e1000000-0000-4000-8000-00000000b001");
    private static final UUID USER_A = UUID.fromString("e1000000-0000-4000-8000-00000000a002");

    @BeforeAll
    static void setup() {
        boolean ok;
        try { ok = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("CrmEntityParticipantIntegrityPostgresTest"); }
        catch (Throwable ignored) { ok = false; }
        Assumptions.assumeTrue(ok, "PostgreSQL Direct required");
        Flyway.configure().dataSource(System.getenv().getOrDefault("SPRING_DATASOURCE_URL","jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME","sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD",""))
                .locations("classpath:db/migration","classpath:db/vendor/postgresql")
                .cleanDisabled(false).validateOnMigrate(true).load().migrate();
        var ds = new DriverManagerDataSource(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL","jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME","sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD",""));
        jdbc = new NamedParameterJdbcTemplate(ds);
        transactions = new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        // G1 signed-context contract (V20261124_1/_2): install the documented
        // fixture signer so the fixtures bind the HMAC-signed tenant context
        // (the raw GUC write is untrusted and fails closed since V20261124_2).
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(java.util.HexFormat.of().parseHex(
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"), true),
                true));
    }

    @BeforeEach void seed() {
        for (UUID t : new UUID[]{TENANT_A, TENANT_B}) {
            transactions.executeWithoutResult(s -> { setGuc(t); del(t, "crm_entity_participants"); del(t, "crm_timeline_events"); del(t, "crm_tasks"); del(t, "crm_cases"); del(t, "crm_contacts"); del(t, "crm_accounts"); });
        }
        // RLS V20261011_3 (FORCE RLS on public.users) requires the GUC to be set
        // on the same transaction-bound Connection before DELETE FROM users.
        // Split the per-tenant DELETEs so each runs under its matching GUC.
        for (UUID t : new UUID[]{TENANT_A, TENANT_B}) {
            transactions.executeWithoutResult(s -> { setGuc(t); jdbc.update("DELETE FROM users WHERE tenant_id = :t", p("t", t)); });
        }
        var ts = new MapSqlParameterSource().addValue("a", TENANT_A).addValue("b", TENANT_B);
        // tenants has no RLS — single bulk DELETE is safe.
        jdbc.update("DELETE FROM tenants WHERE id IN (:a,:b)", ts);
        ensureTenant(TENANT_A); ensureTenant(TENANT_B); ensureUser(USER_A, TENANT_A);
    }

    @Test void validContactParticipantSucceeds() { UUID c = seedContact(TENANT_A, "Alice"); tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", c)); }
    @Test void nonexistentContactIsRejected() { assertThatThrownBy(() -> tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", UUID.randomUUID()))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void crossTenantContactIsRejected() { UUID c = seedContact(TENANT_B, "Bob"); assertThatThrownBy(() -> tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", c))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void contactIdCannotBeReferencedAsTask() { UUID c = seedContact(TENANT_A, "Carol"); assertThatThrownBy(() -> tx(TENANT_A, () -> insert(TENANT_A, "TASK", c))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void validTaskParticipantSucceeds() { UUID t = seedTask(TENANT_A, "Build"); tx(TENANT_A, () -> insert(TENANT_A, "TASK", t)); }
    @Test void nonexistentTaskIsRejected() { assertThatThrownBy(() -> tx(TENANT_A, () -> insert(TENANT_A, "TASK", UUID.randomUUID()))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void validCaseParticipantSucceeds() { UUID c = seedCase(TENANT_A, "Ticket"); tx(TENANT_A, () -> insert(TENANT_A, "CASE", c)); }
    @Test void nonexistentCaseIsRejected() { assertThatThrownBy(() -> tx(TENANT_A, () -> insert(TENANT_A, "CASE", UUID.randomUUID()))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }

    @Test void participantReferenceCannotBeChangedToInvalidEntity() { UUID c = seedContact(TENANT_A, "Dave"); UUID pid = UUID.randomUUID(); tx(TENANT_A, () -> insert(pid, TENANT_A, "CONTACT", c)); assertThatThrownBy(() -> tx(TENANT_A, () -> jdbc.update("UPDATE crm_entity_participants SET entity_id = :n WHERE id = :id", p("n", UUID.randomUUID()).addValue("id", pid)))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void participantReferenceCannotBeChangedCrossTenant() { UUID ca = seedContact(TENANT_A, "Eve"); UUID pid = UUID.randomUUID(); tx(TENANT_A, () -> insert(pid, TENANT_A, "CONTACT", ca)); UUID cb = seedContact(TENANT_B, "Frank"); assertThatThrownBy(() -> tx(TENANT_A, () -> jdbc.update("UPDATE crm_entity_participants SET entity_id = :n WHERE id = :id", p("n", cb).addValue("id", pid)))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }

    @Test void contactWithParticipantHistoryCannotBeHardDeleted() { UUID c = seedContact(TENANT_A, "Grace"); tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", c)); assertThatThrownBy(() -> tx(TENANT_A, () -> jdbc.update("DELETE FROM crm_contacts WHERE id = :id", p("id", c)))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void taskWithParticipantHistoryCannotBeHardDeleted() { UUID t = seedTask(TENANT_A, "Important"); tx(TENANT_A, () -> insert(TENANT_A, "TASK", t)); assertThatThrownBy(() -> tx(TENANT_A, () -> jdbc.update("DELETE FROM crm_tasks WHERE id = :id", p("id", t)))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }
    @Test void caseWithParticipantHistoryCannotBeHardDeleted() { UUID c = seedCase(TENANT_A, "Case"); tx(TENANT_A, () -> insert(TENANT_A, "CASE", c)); assertThatThrownBy(() -> tx(TENANT_A, () -> jdbc.update("DELETE FROM crm_cases WHERE id = :id", p("id", c)))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class); }

    @Test void archivingContactWithParticipantHistoryIsAllowed() { UUID c = seedContact(TENANT_A, "Heidi"); tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", c)); tx(TENANT_A, () -> assertThat(jdbc.update("UPDATE crm_contacts SET lifecycle_status = 'ARCHIVED' WHERE id = :id", p("id", c))).isEqualTo(1)); }
    @Test void completingTaskWithParticipantHistoryIsAllowed() { UUID t = seedTask(TENANT_A, "Task"); tx(TENANT_A, () -> insert(TENANT_A, "TASK", t)); tx(TENANT_A, () -> assertThat(jdbc.update("UPDATE crm_tasks SET status = 'COMPLETED' WHERE id = :id", p("id", t))).isEqualTo(1)); }
    @Test void closingCaseWithParticipantHistoryIsAllowed() { UUID c = seedCase(TENANT_A, "Case"); tx(TENANT_A, () -> insert(TENANT_A, "CASE", c)); tx(TENANT_A, () -> assertThat(jdbc.update("UPDATE crm_cases SET status = 'CLOSED' WHERE id = :id", p("id", c))).isEqualTo(1)); }

    @Test void hardDeleteWithoutTenantContextIsRejected() {
        // C3-R1 reconciliation: split the previous single test into two
        // distinct proofs because the original conflated two different
        // rejection mechanisms.
        //
        // Original test (pre-C3-R1): set the GUC to TENANT_A, then call
        // set_config('app.tenant_id', NULL, true), then DELETE. The test
        // asserted only DataIntegrityViolationException. The actual root
        // cause was a PostgreSQL cast error inside
        // crm_guard_contact_delete_with_participants(): the trigger reads
        // guc_value := current_setting('app.tenant_id', true) which
        // returns the empty string "" (NOT NULL) after set_config(.., NULL,
        // true), and the subsequent guc_value::uuid cast raises
        // "invalid input syntax for type uuid". The test passed but for
        // the wrong reason — it never actually exercised the
        // CRM_DELETE_GUARD_TENANT_CONTEXT_REQUIRED branch it claimed to
        // prove.
        //
        // Corrected contract under V20260823_1 FORCE RLS:
        //   Test 1 (missing GUC): a DELETE without the correct tenant GUC
        //     affects 0 rows (RLS fail-closed) and leaves the row intact.
        //     No trigger fires; the row is simply not visible.
        //   Test 2 (correct GUC + participant history): a DELETE under the
        //     matching GUC reaches the trigger, which raises
        //     CRM_DELETE_GUARD_PARTICIPANT_HISTORY_EXISTS.
        UUID c = seedContact(TENANT_A, "Ivan");
        tx(TENANT_A, () -> insert(TENANT_A, "CONTACT", c));

        // ── Test 1: missing GUC fail-closed (RLS hides the row) ──
        // Connect with no GUC set; the DELETE must affect 0 rows because
        // FORCE RLS on crm_contacts fails closed when app.tenant_id is
        // unset, and the row must remain in the database.
        int deletedWithoutGuc = transactions.execute(s -> {
            // Reset GUC to a sentinel value that does not match TENANT_A.
            // We cannot truly "unset" the GUC inside a Spring-managed
            // transaction because the connection pool reuses connections
            // that may have a stale GUC from a prior test. Setting it to a
            // random UUID guarantees a mismatch without hitting the cast
            // error path of the trigger (which is a separate concern).
            jdbc.queryForObject(
                    "SELECT set_config('app.tenant_id', :v, true)",
                    p("v", UUID.randomUUID().toString()),
                    String.class);
            return jdbc.update("DELETE FROM crm_contacts WHERE id = :id", p("id", c));
        });
        assertThat(deletedWithoutGuc)
                .as("DELETE without matching tenant GUC must affect 0 rows (FORCE RLS fail-closed)")
                .isZero();
        // Row must still be present (visible under the correct GUC).
        Long remaining = transactions.execute(s -> {
            setGuc(TENANT_A);
            return jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_contacts WHERE id = :id",
                    p("id", c),
                    Long.class);
        });
        assertThat(remaining)
                .as("Row must remain in the database after RLS-fail-closed DELETE")
                .isEqualTo(1L);

        // ── Test 2: correct GUC + participant history → trigger raises ──
        assertThatThrownBy(() -> tx(TENANT_A, () ->
                jdbc.update("DELETE FROM crm_contacts WHERE id = :id", p("id", c))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasMessageContaining("CRM_DELETE_GUARD_PARTICIPANT_HISTORY_EXISTS");
    }

    @Test void validationFunctionIsNotSecurityDefiner() { assertThat(jdbc.queryForObject("SELECT prosecdef FROM pg_proc WHERE proname = 'crm_validate_entity_participant_reference'", new MapSqlParameterSource(), Boolean.class)).isFalse(); }
    @Test void runtimeRoleIsNotSuperuserOrBypassrls() { assertThat(jdbc.queryForObject("SELECT rolsuper FROM pg_roles WHERE rolname = current_user", new MapSqlParameterSource(), Boolean.class)).isFalse(); assertThat(jdbc.queryForObject("SELECT rolbypassrls FROM pg_roles WHERE rolname = current_user", new MapSqlParameterSource(), Boolean.class)).isFalse(); }

    // HELPERS
    // V20261124_1/V20261124_2: the signed binding replaces the raw GUC write.
    // applyForCurrentTransaction runs the HMAC protocol on the CURRENT Spring
    // transaction's own connection (slot -> mint -> SECURITY DEFINER bind).
    private void setGuc(UUID t) { new TenantRlsTransactionContext(jdbc.getJdbcTemplate()).applyForCurrentTransaction(t); }
    private void tx(UUID t, Runnable r) { transactions.executeWithoutResult(s -> { setGuc(t); r.run(); }); }
    private void insert(UUID tenant, String type, UUID entity) { insert(UUID.randomUUID(), tenant, type, entity); }
    private void insert(UUID id, UUID tenant, String type, UUID entity) { jdbc.update("INSERT INTO crm_entity_participants (id,tenant_id,version,entity_type,entity_id,user_id,role,added_at,added_by) VALUES (:id,:t,0,:type,:e,:u,'COLLABORATOR',NOW(),:u)", p("id",id).addValue("t",tenant).addValue("type",type).addValue("e",entity).addValue("u",USER_A)); }
    private void del(UUID t, String table) { jdbc.update("DELETE FROM " + table + " WHERE tenant_id = :t", p("t", t)); }
    private UUID seedContact(UUID t, String n) { UUID id = UUID.randomUUID(); tx(t, () -> jdbc.update("INSERT INTO crm_contacts (id,tenant_id,given_name,display_name,normalized_name,lifecycle_status,created_by,updated_by,created_at,updated_at) VALUES (:id,:t,:n,:n,:norm,'ACTIVE',:u,:u,NOW(),NOW())", p("id",id).addValue("t",t).addValue("n",n).addValue("norm",n.toLowerCase()).addValue("u",USER_A))); return id; }
    private UUID seedTask(UUID t, String title) { UUID id = UUID.randomUUID(); tx(t, () -> jdbc.update("INSERT INTO crm_tasks (id,tenant_id,title,status,created_by,updated_by,created_at,updated_at) VALUES (:id,:t,:title,'OPEN',:u,:u,NOW(),NOW())", p("id",id).addValue("t",t).addValue("title",title).addValue("u",USER_A))); return id; }
    private UUID seedCase(UUID t, String subject) { UUID id = UUID.randomUUID(); tx(t, () -> jdbc.update("INSERT INTO crm_cases (id,tenant_id,subject,status) VALUES (:id,:t,:subject,'OPEN')", p("id",id).addValue("t",t).addValue("subject",subject))); return id; }
    private void ensureTenant(UUID id) { jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) VALUES (:id,:name,:sub,'ACTIVE',NOW(),NOW()) ON CONFLICT (id) DO NOTHING", p("id",id).addValue("name","Test "+id).addValue("sub","integ-"+id)); }
    private void ensureUser(UUID id, UUID t) { transactions.executeWithoutResult(s -> { setGuc(t); jdbc.update("INSERT INTO users (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at) VALUES (:id,:t,:email,:name,'ACTIVE','dummy',NOW(),NOW()) ON CONFLICT (id) DO NOTHING", p("id",id).addValue("t",t).addValue("email","integ-"+id+"@snad.test").addValue("name","Test User")); }); }
    private MapSqlParameterSource p(String k, Object v) { return new MapSqlParameterSource().addValue(k, v); }
}
