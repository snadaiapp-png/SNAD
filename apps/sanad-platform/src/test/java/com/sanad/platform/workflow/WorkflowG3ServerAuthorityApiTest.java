package com.sanad.platform.workflow;

import com.sanad.platform.security.SecurityPermitAllTestConfig;
import com.sanad.platform.test.TestIsolation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Gate G3 — direct API proof that the legacy activation endpoint cannot mutate
 * a Y2 definition. UI hiding is not authority; the server/domain must reject it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(SecurityPermitAllTestConfig.class)
class WorkflowG3ServerAuthorityApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.springframework.transaction.PlatformTransactionManager txManager;

    private UUID tenantId;
    private UUID userId;

    @BeforeEach
    void setUp() {
        TestIsolation.truncateAll("workflow_transition_audit", "workflow_approval_requests", "workflow_step_instances", "workflow_instances", "workflow_steps", "workflow_definitions");
        tenantId = UUID.randomUUID();
        userId = UUID.randomUUID();
        var now = Timestamp.from(Instant.now());

        jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) "
                        + "VALUES (?, 'G3 Test', ?, 'ACTIVE', ?, ?)",
                tenantId, "g3-" + tenantId.toString().substring(0, 8), now, now);
        new org.springframework.transaction.support.TransactionTemplate(txManager)
                .executeWithoutResult(status -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);
        jdbc.update("INSERT INTO users (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at) "
                        + "VALUES (?, ?, ?, 'G3 User', 'ACTIVE', 'dummy', ?, ?)",
                userId, tenantId, "g3-" + userId.toString().substring(0, 8) + "@test", now, now);
        grantWorkflowEntitlement();

        var roleId = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at) "
                        + "VALUES (?, ?, 'G3_ADMIN', 'G3 Admin', 'Test', 'ACTIVE', ?, ?)",
                roleId, tenantId, now, now);
        for (var cap : jdbc.queryForList("SELECT id FROM access_capabilities WHERE code LIKE 'WORKFLOW.%'")) {
            jdbc.update("INSERT INTO role_capabilities (id,tenant_id,role_id,capability_id,created_at) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    UUID.randomUUID(), tenantId, roleId, cap.get("id"), now);
        }
        });
    }

    private void grantWorkflowEntitlement() {
        UUID planId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO saas_plans (id, code, name, status, currency_code, monthly_price_minor,
                     annual_price_minor, trial_days, max_users, max_organizations, storage_mb,
                     created_at, updated_at)
                VALUES (?,?,?,?, 'SAR', 0, 0, 0, 10, 1, 0, NOW(), NOW())
                """, planId, "WFG3_" + UUID.randomUUID().toString().substring(0, 8),
                "Workflow G3 authority test plan", "ACTIVE");
        jdbc.update("""
                INSERT INTO tenant_subscriptions (id, tenant_id, plan_id, status, billing_cycle,
                     seat_quantity, credit_balance_minor, started_at, current_period_start,
                     current_period_end, cancel_at_period_end, created_at, updated_at)
                VALUES (?,?,?, 'ACTIVE', 'MONTHLY', 5, 0, NOW(), NOW(),
                        NOW() + INTERVAL '30 days', false, NOW(), NOW())
                """, UUID.randomUUID(), tenantId, planId);
        jdbc.update("""
                INSERT INTO plan_module_entitlements (id, plan_id, module_id, module_enabled,
                     capability_code, created_at, updated_at)
                SELECT ?, ?, id, true, NULL, NOW(), NOW() FROM modules WHERE code = 'WORKFLOW'
                """, UUID.randomUUID(), planId);
    }

    private <T> T withTenant(java.util.function.Supplier<T> action) {
        return new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(status -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);
                    return action.get();
                });
    }

    private Authentication auth() {
        var token = new UsernamePasswordAuthenticationToken(
                userId.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        token.setDetails(Map.of("tenant_id", tenantId.toString(), "user_id", userId.toString()));
        return token;
    }

    @Test
    void directLegacyActivateRequestCannotMutateY2Definition() throws Exception {
        mockMvc.perform(post("/api/v1/workflows/definitions")
                        .with(authentication(auth()))
                        .contentType("application/json")
                        .content("""
                                {"code":"G3-Y2-DIRECT","name":"G3 Y2 Direct","triggerType":"MANUAL"}
                                """))
                .andExpect(status().isOk());

        var definitionId = withTenant(() -> jdbc.queryForObject(
                "SELECT id FROM workflow_definitions WHERE tenant_id = ? AND code = ?",
                UUID.class, tenantId, "G3-Y2-DIRECT"));
        withTenant(() -> jdbc.update("UPDATE workflow_definitions SET engine_generation = 'Y2', publication_state = 'DRAFT' "
                        + "WHERE tenant_id = ? AND id = ?",
                tenantId, definitionId));

        mockMvc.perform(post("/api/v1/workflows/definitions/" + definitionId + "/activate")
                        .with(authentication(auth())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Y2")));

        assertThat(withTenant(() -> jdbc.queryForObject(
                "SELECT status FROM workflow_definitions WHERE tenant_id = ? AND id = ?",
                String.class, tenantId, definitionId))).isEqualTo("DRAFT");
        assertThat(withTenant(() -> jdbc.queryForObject(
                "SELECT engine_generation FROM workflow_definitions WHERE tenant_id = ? AND id = ?",
                String.class, tenantId, definitionId))).isEqualTo("Y2");
    }
}
