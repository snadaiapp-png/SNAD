package com.sanad.platform.workflow;

import com.sanad.platform.security.SecurityPermitAllTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wave 0 / Task 3 — Y2 fine-grained Workflow capability catalog.
 *
 * <p>Verifies the additive capability seed in
 * {@code V20260902_1__workflow_y2_identity_and_capabilities.sql}:
 * the thirteen new WORKFLOW.* capability codes exist after Flyway migration,
 * the legacy coarse capabilities remain, and the ADMIN compatibility mapping
 * grants every new capability to every tenant's ADMIN role.</p>
 */
@SpringBootTest
@ActiveProfiles("local")
@Import(SecurityPermitAllTestConfig.class)
class WorkflowY2CapabilityMigrationTest {

    private static final List<String> Y2_CAPABILITY_CODES = List.of(
            "WORKFLOW.DESIGN", "WORKFLOW.VALIDATE", "WORKFLOW.PUBLISH",
            "WORKFLOW.START", "WORKFLOW.TASK_EXECUTE", "WORKFLOW.REASSIGN",
            "WORKFLOW.DELEGATE", "WORKFLOW.CANCEL", "WORKFLOW.INCIDENT_MANAGE",
            "WORKFLOW.MONITOR", "WORKFLOW.AUDIT_VIEW", "WORKFLOW.BREAK_GLASS",
            "WORKFLOW.SELF_APPROVAL_OVERRIDE");

    private static final List<String> LEGACY_CAPABILITY_CODES = List.of(
            "WORKFLOW.VIEW", "WORKFLOW.WRITE", "WORKFLOW.ADMIN", "WORKFLOW.APPROVE");

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager txManager;

    private <T> T tenantRead(UUID tenantId, java.util.function.Supplier<T> action) {
        return new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(status -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);
                    return action.get();
                });
    }

    private UUID existingTenant() {
        return jdbc.queryForObject("SELECT id FROM tenants ORDER BY created_at, id LIMIT 1",
                UUID.class);
    }

    @Test
    void y2CapabilitiesExistAfterFlywayMigration() {
        List<String> codes = tenantRead(existingTenant(), () -> jdbc.queryForList(
                "SELECT code FROM access_capabilities WHERE code LIKE 'WORKFLOW.%'",
                String.class));
        assertThat(codes).contains(Y2_CAPABILITY_CODES.toArray(new String[0]));
    }

    @Test
    void legacyWorkflowCapabilitiesRemainActiveDuringMigration() {
        List<String> codes = tenantRead(existingTenant(), () -> jdbc.queryForList(
                "SELECT code FROM access_capabilities "
                        + "WHERE code IN ('WORKFLOW.VIEW','WORKFLOW.WRITE','WORKFLOW.ADMIN','WORKFLOW.APPROVE') "
                        + "AND status = 'ACTIVE'",
                String.class));
        assertThat(codes).containsExactlyInAnyOrderElementsOf(LEGACY_CAPABILITY_CODES);
    }

    @Test
    void adminCompatibilityMappingCoversEveryY2Capability() {
        // Platform invariant "ADMIN gets all active capabilities": the Y2 seed
        // must bind each new capability to every ADMIN role that existed when
        // the compatibility mapping migration ran. The mapping's contract is
        // bounded by its execution time — fixture tenants created later by
        // other test classes (raw SQL inserts that bypass role-template
        // provisioning) are outside the migration's reach by construction and
        // would otherwise make this global assertion order-dependent.
        String placeholders = String.join(", ", java.util.Collections.nCopies(Y2_CAPABILITY_CODES.size(), "?"));
        String sql = """
                SELECT t.id AS tenant_id, ac.code AS capability_code
                FROM tenants t
                JOIN roles r ON r.tenant_id = t.id AND r.code = 'ADMIN'
                JOIN access_capabilities ac ON ac.status = 'ACTIVE'
                    AND ac.code IN ("""
                + placeholders
                + """
                )
                WHERE t.created_at <= COALESCE((
                        SELECT installed_on FROM flyway_schema_history
                        WHERE version = '20260902.1' AND success = TRUE
                        ORDER BY installed_rank DESC LIMIT 1), t.created_at)
                AND NOT EXISTS (
                    SELECT 1 FROM role_capabilities rc
                    WHERE rc.tenant_id = t.id
                      AND rc.role_id = r.id
                      AND rc.capability_id = ac.id
                )
                """;
        // A single runtime connection must never inspect every tenant under
        // a global, unverified scope. Enumerate tenant IDs from the control
        // catalog, then verify each tenant independently under its signed RLS
        // scope. This still proves the migration mapping for every pre-existing
        // ADMIN tenant, not merely for the first matching tenant.
        List<UUID> tenants = jdbc.queryForList(
                "SELECT id FROM tenants WHERE created_at <= COALESCE(("
                        + "SELECT installed_on FROM flyway_schema_history "
                        + "WHERE version = '20260902.1' AND success = TRUE "
                        + "ORDER BY installed_rank DESC LIMIT 1), created_at)",
                UUID.class);
        for (UUID tenantId : tenants) {
            Object[] args = new Object[Y2_CAPABILITY_CODES.size() + 1];
            for (int i = 0; i < Y2_CAPABILITY_CODES.size(); i++) {
                args[i] = Y2_CAPABILITY_CODES.get(i);
            }
            args[Y2_CAPABILITY_CODES.size()] = tenantId;
            List<Map<String, Object>> missing = tenantRead(tenantId,
                    () -> jdbc.queryForList(sql + " AND t.id = ?", args));
            assertThat(missing)
                    .as("Tenant %s ADMIN role must hold all migrated Y2 capabilities", tenantId)
                    .isEmpty();
        }
    }
}
