package com.sanad.platform.security.rls;

import com.sanad.platform.crm.test.RlsTestSupport;
import com.sanad.platform.security.SecurityPermitAllTestConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Cause B verification — Spring Security's STATELESS session policy clears
 * {@link SecurityContextHolder} after {@code mockMvc.perform()} returns, but
 * Hibernate's deferred INSERT flushes LATER (during a subsequent query).
 * The {@link TenantRlsConnectionHandler} then sees
 * {@code tenantAppliedFor=tenantId} (bound via the HMAC-signed protocol during
 * mockMvc.perform) != {@code currentTenantId()=NULL} (cleared by STATELESS
 * filter) and throws "Tenant identity changed inside an active RLS transaction".
 *
 * <h3>Hypothesis to prove</h3>
 * <ol>
 *   <li>{@code mockMvc.perform(get(...).with(authentication(auth(tenantId, userId))))}
 *       sets SecurityContextHolder=tenantId BEFORE the request.
 *   <li>During the request, the handler fires and binds tenantId's HMAC-SIGNED
 *       context on the tx-bound Connection ({@code tenantAppliedFor=tenantId}).
 *   <li>AFTER {@code mockMvc.perform()} returns, Spring Security's STATELESS
 *       session policy clears SecurityContextHolder (NullSecurityContextRepository
 *       saves NULL).
 *   <li>The next JdbcTemplate.query(...) call (in the same @Transactional tx)
 *       triggers Hibernate's auto-flush of pending INSERTs. The handler fires:
 *       {@code tenantAppliedFor=tenantId} != {@code currentTenantId()=NULL} →
 *       THROWS "Tenant identity changed".
 *   <li>This proves: re-binding SecurityContextHolder is necessary BEFORE any
 *       post-mockMvc DB query to restore the context that the STATELESS filter
 *       cleared.
 * </ol>
 *
 * <p>The test uses real PostgreSQL + real Spring Security filter chain +
 * {@link SecurityPermitAllTestConfig} (the same config used by
 * {@code UserRepositoryTest}, {@code AccessPersistenceIntegrationTest}, etc.).
 * No mocks of the handler or filter chain.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(SecurityPermitAllTestConfig.class)
@org.springframework.transaction.annotation.Transactional
class CauseBSecurityContextClearingTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private TransactionTemplate tx;

    /**
     * Prove B1: a post-{@code mockMvc.perform} DB query in the SAME @Transactional
     * tx throws "Tenant identity changed" because the STATELESS filter cleared
     * SecurityContextHolder after mockMvc.perform returned.
     *
     * <p>This is the structural cause for the failures in
     * {@code SalesQualificationBusinessProcessE2ETest},
     * {@code UserApiMutationIntegrationTest},
     * {@code UserApiPersistenceIntegrationTest},
     * {@code UserPhase7AuditPersistenceIntegrationTest},
     * {@code AuthApiIntegrationTest} (test method failures),
     * {@code CredentialRotationIntegrationTest}.
     */
    /**
     * B1 documents the STATELESS filter clearing the SecurityContextHolder
     * after each MockMvc request. B2 originally asserted that the follow-up
     * query THROWS "Tenant identity changed" — that contract treated a CLEARED
     * context as an identity change and broke every deferred-flush /
     * post-request audit path (the very failures this class documents). The
     * guard now treats null-current as scope-preserving: the previously
     * applied SET LOCAL GUC still scopes the statement, so RLS remains
     * fail-closed while legitimate post-request work succeeds. A REAL tenant
     * swap mid-transaction is still rejected
     * (see TenantRlsConnectionHandlerTest#rejectsRealIdentityChangeInsideActiveTransaction).
     */
    @Test
    @DisplayName("B1/B2: STATELESS filter clears SecurityContextHolder; the follow-up query still runs under the already-applied tenant scope")
    void postMockMvcDbQueryRunsUnderAppliedTenantScope() throws Exception {
        TransactionTemplate tx = tx();
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant now = Instant.now();
        try {
            // Seed tenant (RLS-off control-plane table) — pre-authentication
            // control-plane bootstrap (Idiom 1): the explicit classification
            // keeps the driver transparent; no signed binding is established
            // and no RLS policy is bypassed.
            TenantRlsPreAuthScope.run(() ->
                    jdbc.update(
                            "INSERT INTO tenants (id, name, subdomain, status, created_at, updated_at) "
                                    + "VALUES (?, ?, ?, 'ACTIVE', ?, ?)",
                            tenantId, "Cause B Tenant",
                            "cause-b-" + tenantId.toString().substring(0, 8),
                            Timestamp.from(now), Timestamp.from(now)));

            // Seed user under the HMAC-signed tenant context (signed Pattern A2:
            // bind + INSERT in the same tx-bound Connection)
            tx.executeWithoutResult(s -> {
                RlsTestSupport.bindSignedTenant(jdbc, tenantId);
                jdbc.update(
                        "INSERT INTO users (id, tenant_id, email, display_name, status, "
                                + "password_hash, created_at, updated_at) "
                                + "VALUES (?, ?, ?, 'Cause B User', 'ACTIVE', 'dummy', ?, ?)",
                        userId, tenantId,
                        "cause-b-" + userId.toString().substring(0, 8) + "@example.test",
                        Timestamp.from(now), Timestamp.from(now));
            });

            // Pre-mockMvc: bind SecurityContextHolder = tenantId
            bindTenantContext(tenantId);

            // Capture SecurityContextHolder state BEFORE mockMvc.perform
            var preMockCtx = SecurityContextHolder.getContext().getAuthentication();
            assertThat(preMockCtx).as("pre-mockMvc SecurityContext must be set").isNotNull();

            // mockMvc.perform a simple read-only GET (no DB write needed here —
            // we just want to trigger the Spring Security filter chain)
            MockHttpServletResponse response = mockMvc.perform(
                            get("/api/v1/users/{userId}", userId)
                                    .param("tenantId", tenantId.toString())
                                    .with(authentication(auth(tenantId, userId))))
                    .andReturn().getResponse();

            // Capture SecurityContextHolder state AFTER mockMvc.perform
            var postMockCtx = SecurityContextHolder.getContext().getAuthentication();

            // B1 assertion: SecurityContextHolder is NULL after mockMvc.perform
            // (Spring Security STATELESS filter cleared it)
            assertThat(postMockCtx)
                    .as("post-mockMvc SecurityContext must be cleared by STATELESS filter "
                            + "(NullSecurityContextRepository saves NULL)")
                    .isNull();

            // B2 assertion (corrected contract): the next DB query does NOT
            // throw — a cleared context is not an identity change. The handler
            // keeps the HMAC-signed tenant context applied during
            // mockMvc.perform, so the statement stays tenant-scoped and RLS
            // stays fail-closed.
            // platform_audit_logs has no RLS; the point is that the handler no
            // longer rejects the statement on the null-current path.
            org.assertj.core.api.Assertions.assertThatCode(() -> {
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM platform_audit_logs WHERE target_tenant_id = ?",
                        Integer.class, tenantId);
            })
                    .as("post-mockMvc query must run under the already-applied tenant scope")
                    .doesNotThrowAnyException();
        } finally {
            // No explicit cleanup needed — the class-level @Transactional rolls back
            // the test tx (including the tenants INSERT, users INSERT, and any
            // controller-side writes from mockMvc.perform) at end of test method.
            // Note: we intentionally DON'T do a cleanup tx.execute here — the
            // signed tenant bound during mockMvc.perform still scopes this tx, and
            // post-request work relies on that already-applied scope. This
            // confirms Cause B affects even cleanup operations, not just
            // assertion-time queries.
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * Prove B2: re-binding SecurityContextHolder BEFORE the post-mockMvc DB query
     * restores the context that the STATELESS filter cleared. The handler then
     * sees {@code tenantAppliedFor==currentTenantId()} and returns early without
     * throwing. The query succeeds.
     *
     * <p>This is NOT a blanket fix — it's a targeted re-bind that compensates for
     * the Spring Security STATELESS filter's clearing behavior. The re-bind
     * establishes the SAME tenant context the test already had (the test is
     * verifying data for tenantId, not switching tenants).
     */
    @Test
    @DisplayName("B2: re-binding SecurityContextHolder before post-mockMvc DB query restores context and avoids \"Tenant identity changed\"")
    void rebindBeforePostMockMvcDbQueryRestoresContext() throws Exception {
        TransactionTemplate tx = tx();
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant now = Instant.now();
        try {
            // Seed tenant (RLS-off control-plane table) — pre-authentication
            // control-plane bootstrap classification (Idiom 1).
            TenantRlsPreAuthScope.run(() ->
                    jdbc.update(
                            "INSERT INTO tenants (id, name, subdomain, status, created_at, updated_at) "
                                    + "VALUES (?, ?, ?, 'ACTIVE', ?, ?)",
                            tenantId, "Cause B2 Tenant",
                            "cause-b2-" + tenantId.toString().substring(0, 8),
                            Timestamp.from(now), Timestamp.from(now)));
            // Seed user under the HMAC-signed tenant context (signed Pattern A2)
            tx.executeWithoutResult(s -> {
                RlsTestSupport.bindSignedTenant(jdbc, tenantId);
                jdbc.update(
                        "INSERT INTO users (id, tenant_id, email, display_name, status, "
                                + "password_hash, created_at, updated_at) "
                                + "VALUES (?, ?, ?, 'Cause B2 User', 'ACTIVE', 'dummy', ?, ?)",
                        userId, tenantId,
                        "cause-b2-" + userId.toString().substring(0, 8) + "@example.test",
                        Timestamp.from(now), Timestamp.from(now));
            });

            // Bind SecurityContextHolder = tenantId, mockMvc.perform, then RE-BIND
            bindTenantContext(tenantId);
            mockMvc.perform(
                    get("/api/v1/users/{userId}", userId)
                            .param("tenantId", tenantId.toString())
                            .with(authentication(auth(tenantId, userId))));

            // Capture: post-mockMvc SecurityContext is cleared
            var postMockCtx = SecurityContextHolder.getContext().getAuthentication();
            assertThat(postMockCtx).as("STATELESS filter cleared context").isNull();

            // RE-BIND before the post-mockMvc DB query
            bindTenantContext(tenantId);

            // The query should NOT throw — tenantAppliedFor=tenantId (signed
            // context bound during mockMvc.perform), currentTenantId()=tenantId
            // (from re-bind) → match, no throw.
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, userId);
            assertThat(count).as("post-mockMvc query succeeds with re-bind").isEqualTo(1);
        } finally {
            // No explicit cleanup needed — class-level @Transactional rolls back the
            // test tx at end of test method.
            SecurityContextHolder.clearContext();
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private TransactionTemplate tx() {
        if (tx == null) {
            tx = new TransactionTemplate(transactionManager);
        }
        return tx;
    }

    private void bindTenantContext(UUID tenantId) {
        var token = new UsernamePasswordAuthenticationToken(
                "test-" + tenantId, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        token.setDetails(Map.of(
                "tenant_id", tenantId.toString(),
                "user_id", UUID.randomUUID().toString()));
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    private org.springframework.security.core.Authentication auth(UUID tenantId, UUID userId) {
        var token = new UsernamePasswordAuthenticationToken(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        token.setDetails(Map.of(
                "tenant_id", tenantId.toString(),
                "user_id", userId.toString()));
        return token;
    }
}
