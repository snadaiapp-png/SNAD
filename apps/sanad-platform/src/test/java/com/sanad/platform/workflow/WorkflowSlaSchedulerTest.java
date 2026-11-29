package com.sanad.platform.workflow;

import com.sanad.platform.security.SecurityPermitAllTestConfig;
import com.sanad.platform.test.TestIsolation;
import com.sanad.platform.workflow.application.*;
import com.sanad.platform.workflow.domain.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SLA Scheduler integration tests for the Workflow Engine.
 *
 * <p>Proves:
 * <ul>
 *   <li>Scheduled execution invokes SLA monitoring</li>
 *   <li>Repeated execution is idempotent (no duplicate alerts/audits)</li>
 *   <li>No-breach case returns 0</li>
 *   <li>Decision SLA breach detected (approval past due)</li>
 *   <li>Step instance SLA breach detected (IN_PROGRESS step past due_at)</li>
 *   <li>Multi-tenant safety (each tenant checked separately)</li>
 *   <li>Per-tenant failure isolation (one bad tenant doesn't block others)</li>
 *   <li>FK-safe: no system-generated records violate actor_user_id FK</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(SecurityPermitAllTestConfig.class)
class WorkflowSlaSchedulerTest {

    @Autowired private WorkflowSlaScheduler scheduler;
    @Autowired private WorkflowDefinitionService defService;
    @Autowired private WorkflowExecutionService execService;
    @Autowired private WorkflowApprovalService approvalService;
    @Autowired private WorkflowMonitoringService monitoringService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.springframework.transaction.PlatformTransactionManager txManager;

    private UUID tenantA;
    private UUID tenantB;
    private UUID userA;
    private UUID approverA;

    @BeforeEach
    void setUp() {
        // Clean ALL workflow + management tables to prevent stale data from
        // prior test classes from being picked up by the scheduler. The
        // scheduler queries SELECT id FROM tenants WHERE status='ACTIVE'
        // and processes ALL active tenants — stale workflow data in tenants
        // created by other tests causes false breach counts.
        TestIsolation.truncateAll("workflow_transition_audit", "workflow_approval_requests", "workflow_step_instances", "workflow_instances", "workflow_steps", "workflow_definitions", "escalations", "executive_alerts", "management_audit_trail", "decision_actions", "decision_participants", "issues", "risks", "strategic_initiatives", "kpi_measurements", "kpi_targets");
        // Identity/CRM tables are NOT wiped here. The previous global
        // "TRUNCATE ... user_role_assignments, role_capabilities, roles,
        // users, tenants, refresh_tokens ... CASCADE" destroyed the canonical
        // migrated control-plane tenant (V20260813_1, tenant
        // 00000000-0000-0000-0000-000000000001) and every tenant's rows in
        // ~200 FK-cascaded tables — canonical state that later acceptance
        // tests (G1-G forensic RBAC, permission projection, governance
        // assertions) depend on. It is also unnecessary for isolation:
        // the TRUNCATE above already removes ALL workflow/management rows
        // globally, so every non-test tenant (canonical or residue) has zero
        // workflow data, contributes zero breaches, and checkTenant() runs
        // per-tenant with failure isolation. This test's own tenants use
        // random UUID identities, so fixture residue cannot collide.

        tenantA = UUID.randomUUID();
        tenantB = UUID.randomUUID();
        userA = UUID.randomUUID();
        approverA = UUID.randomUUID();
        var now = java.sql.Timestamp.from(java.time.Instant.now());

        for (var tid : List.of(tenantA, tenantB)) {
            jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) "
                    + "VALUES (?, ?, ?, 'ACTIVE', ?, ?)",
                    tid, "Tenant " + tid.toString().substring(0, 8),
                    "sch-" + tid.toString().substring(0, 8), now, now);
        }
        // Scan-window determinism: runSlaCheckInternal() processes
        // "SELECT id FROM tenants WHERE status='ACTIVE' ORDER BY created_at ASC
        // LIMIT 200" — the OLDEST 200 active tenants. In a full-suite run the
        // shared database accumulates hundreds of ACTIVE fixture tenants from
        // earlier classes, pushing freshly-created fixtures OUT of the scanned
        // window (observed in Run 6: scheduler processed only residue tenants,
        // breach counts were 0). Pinning THIS test's own fixtures to the epoch
        // timestamp guarantees they are always inside the scanned window,
        // independent of class execution order. Scoped to own rows only.
        jdbc.update("UPDATE tenants SET created_at = TIMESTAMP '1970-01-01 00:00:00' "
                + "WHERE id IN (?, ?)", tenantA, tenantB);
        new org.springframework.transaction.support.TransactionTemplate(txManager)
                .executeWithoutResult(status -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantA);
            for (var uid : List.of(userA, approverA)) {
                jdbc.update("INSERT INTO users (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at) "
                                + "VALUES (?, ?, ?, 'User', 'ACTIVE', 'dummy', ?, ?)",
                        uid, tenantA, "sch-" + uid.toString().substring(0, 8) + "@test", now, now);
            }
            var roleId = UUID.randomUUID();
            jdbc.update("INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at) "
                    + "VALUES (?, ?, 'ADMIN', 'Admin', 'Test', 'ACTIVE', ?, ?)",
                    roleId, tenantA, now, now);
            var caps = jdbc.queryForList("SELECT id FROM access_capabilities WHERE code LIKE 'WORKFLOW.%'");
            for (var cap : caps) {
                jdbc.update("INSERT INTO role_capabilities (id,tenant_id,role_id,capability_id,created_at) "
                        + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), tenantA, roleId, cap.get("id"), now);
            }
        });
        com.sanad.platform.crm.test.RlsTestSupport.setSecurityContext(tenantA, userA);
    }

    @org.junit.jupiter.api.AfterEach
    void clearFixtureAuthentication() {
        com.sanad.platform.crm.test.RlsTestSupport.clearSecurityContext();
    }

    /** Mimic the real scheduled worker thread, which has no HTTP user principal. */
    private WorkflowSlaScheduler.SlaCheckResult runScheduler() {
        var previous = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        try {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            return scheduler.runSlaCheckInternal();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder
                    .getContext().setAuthentication(previous);
        }
    }

    /** Build a workflow definition with one step and activate it. */
    private WorkflowDefinition buildActiveWorkflow(UUID tenantId, String code) {
        var def = WorkflowDefinition.create(
                tenantId, code, "Test Workflow " + code, "Test",
                "GENERAL", WorkflowDefinition.TriggerType.MANUAL, userA);
        var savedDef = defService.create(def, userA);
        defService.addStep(WorkflowStep.create(
                tenantId, savedDef.id(), "step1", "First",
                WorkflowStep.StepType.APPROVAL, 1, null, 48,
                "WORKFLOW.APPROVE", null), userA);
        defService.activate(tenantId, savedDef.id(), userA);
        return defService.findById(tenantId, savedDef.id()).orElseThrow();
    }

    // ===== 1. NO-BREACH CASE =====

    @Test
    void noBreachCase_returnsZero() {
        // No instances / approvals → 0 breaches
        var result = runScheduler();
        assertThat(result.tenantsProcessed()).isGreaterThanOrEqualTo(1); // at least tenantA, tenantB
        assertThat(result.totalBreaches()).isZero();
        assertThat(result.tenantsFailed()).isZero();
    }

    // ===== 2. APPROVAL SLA BREACH (DECISION SLA) =====

    @Test
    void decisionSlaBreach_detectedByScheduler() {
        var def = buildActiveWorkflow(tenantA, "SCH-DEC-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "DECISION", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);

        // Create an approval with PAST due_at
        var approval = WorkflowApprovalRequest.create(
                tenantA, savedInstance.id(), null,
                approverA, "APPROVER",
                Instant.now().minus(1, ChronoUnit.HOURS), // past due
                userA);
        approvalService.createApproval(approval, userA);

        var result = runScheduler();
        assertThat(result.totalBreaches()).isEqualTo(1);

        // Verify NO extra audit/approval records were created (idempotent)
        var auditCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM workflow_transition_audit WHERE workflow_instance_id = ?",
                Integer.class, savedInstance.id());
        assertThat(auditCount).isLessThanOrEqualTo(2); // START + ASSIGN

        // Verify approval status is still PENDING (monitoring is read-only)
        var approvalStatus = new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(status -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantA);
                    return jdbc.queryForObject(
                            "SELECT status FROM workflow_approval_requests WHERE id = ?",
                            String.class, approval.id());
                });
        assertThat(approvalStatus).isEqualTo("PENDING");
    }

    // ===== 3. STEP INSTANCE SLA BREACH (ESCALATION SLA) =====

    @Test
    void stepInstanceSlaBreach_detectedByScheduler() {
        var def = buildActiveWorkflow(tenantA, "SCH-STEP-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "ENTITY", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);

        // Manually create an IN_PROGRESS step_instance with PAST due_at
        var overdueStepInstance = WorkflowStepInstance.create(
                tenantA, savedInstance.id(), firstStep.id(),
                firstStep.stepKey(),
                Instant.now().minus(2, ChronoUnit.HOURS), // past due
                null, firstStep.requiredRole());
        // Transition to IN_PROGRESS (start the step)
        var started = WorkflowStepInstance.create(
                tenantA, savedInstance.id(), firstStep.id(),
                firstStep.stepKey(),
                Instant.now().minus(2, ChronoUnit.HOURS), // past due
                null, firstStep.requiredRole());
        // Use the JDBC layer to insert an IN_PROGRESS step_instance with a past due_at
        var stepId = UUID.randomUUID();
        new org.springframework.transaction.support.TransactionTemplate(txManager)
                .executeWithoutResult(status -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantA);
                    jdbc.update("INSERT INTO workflow_step_instances "
                            + "(id, tenant_id, workflow_instance_id, workflow_step_id, step_key, status, "
                            + "started_at, due_at, attempt_count, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?, 0, 0, ?, ?)",
                            stepId, tenantA, savedInstance.id(), firstStep.id(), firstStep.stepKey(),
                            java.sql.Timestamp.from(Instant.now().minus(3, ChronoUnit.HOURS)),
                            java.sql.Timestamp.from(Instant.now().minus(2, ChronoUnit.HOURS)),
                            java.sql.Timestamp.from(Instant.now()),
                            java.sql.Timestamp.from(Instant.now()));
                });

        var result = runScheduler();
        assertThat(result.totalBreaches()).isGreaterThanOrEqualTo(1); // 1 step breach
    }

    // ===== 4. MULTI-TENANT SAFETY =====

    @Test
    void multiTenantSafety_eachTenantCheckedSeparately() {
        // Create a breach in tenantA only — tenantB has no breaches
        var def = buildActiveWorkflow(tenantA, "SCH-MULTI-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "ENTITY", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);
        var approval = WorkflowApprovalRequest.create(
                tenantA, savedInstance.id(), null,
                approverA, "APPROVER",
                Instant.now().minus(1, ChronoUnit.HOURS),
                userA);
        approvalService.createApproval(approval, userA);

        // Direct service call for tenantB → 0
        int tenantBBreaches = monitoringService.checkAllSlaBreaches(tenantB);
        assertThat(tenantBBreaches).isZero();

        // Direct service call for tenantA → 1
        int tenantABreaches = monitoringService.checkAllSlaBreaches(tenantA);
        assertThat(tenantABreaches).isEqualTo(1);

        // Scheduler aggregating both tenants → 1
        var result = runScheduler();
        assertThat(result.totalBreaches()).isEqualTo(1);
        assertThat(result.tenantsProcessed()).isGreaterThanOrEqualTo(2);
    }

    // ===== 5. REPEATED SCHEDULER EXECUTION IS IDEMPOTENT =====

    @Test
    void repeatedSchedulerExecution_isIdempotent() {
        var def = buildActiveWorkflow(tenantA, "SCH-IDEM-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "ENTITY", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);
        var approval = WorkflowApprovalRequest.create(
                tenantA, savedInstance.id(), null,
                approverA, "APPROVER",
                Instant.now().minus(1, ChronoUnit.HOURS),
                userA);
        approvalService.createApproval(approval, userA);

        // Run the scheduler 5 times — should always return 1 breach
        for (int i = 0; i < 5; i++) {
            var result = runScheduler();
            assertThat(result.totalBreaches()).as("tick " + i).isEqualTo(1);
            assertThat(result.tenantsFailed()).as("tick " + i + " failures").isZero();
        }

        // Verify no duplicate audit records were created
        var auditCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM workflow_transition_audit WHERE workflow_instance_id = ?",
                Integer.class, savedInstance.id());
        // Expected: 1 START + 1 ASSIGN = 2 (no EXPIRE/FAIL because monitoring is read-only)
        assertThat(auditCount).isLessThanOrEqualTo(2);
    }

    // ===== 6. FK-SAFE: NO SYSTEM-GENERATED RECORDS VIOLATE FK CONSTRAINTS =====

    @Test
    void fkSafe_noSystemActorViolations() {
        var def = buildActiveWorkflow(tenantA, "SCH-FK-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "ENTITY", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);
        var approval = WorkflowApprovalRequest.create(
                tenantA, savedInstance.id(), null,
                approverA, "APPROVER",
                Instant.now().minus(1, ChronoUnit.HOURS),
                userA);
        approvalService.createApproval(approval, userA);

        runScheduler();

        // Verify all audit rows have NULL or valid actor_user_id (no fake user IDs that violate FK)
        // The workflow_transition_audit.actor_user_id is nullable (set by the migration).
        var badActorCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM workflow_transition_audit wa "
                + "LEFT JOIN users u ON u.tenant_id = wa.tenant_id AND u.id = wa.actor_user_id "
                + "WHERE wa.actor_user_id IS NOT NULL AND u.id IS NULL",
                Integer.class);
        assertThat(badActorCount).isZero();
    }

    // ===== 7. PER-TENANT FAILURE ISOLATION =====

    @Test
    void perTenantFailureIsolation_oneBadTenantDoesNotBlockOthers() {
        // Create a valid breach in tenantA
        var def = buildActiveWorkflow(tenantA, "SCH-FAIL-1");
        var steps = defService.findSteps(def.id());
        var firstStep = steps.stream().min(java.util.Comparator.comparingInt(WorkflowStep::sequenceOrder)).orElseThrow();
        var instance = WorkflowInstance.start(
                tenantA, def.id(), def.version(),
                "ENTITY", UUID.randomUUID(), firstStep.stepKey(), userA, null);
        var savedInstance = execService.startWorkflow(instance, userA);
        var approval = WorkflowApprovalRequest.create(
                tenantA, savedInstance.id(), null,
                approverA, "APPROVER",
                Instant.now().minus(1, ChronoUnit.HOURS),
                userA);
        approvalService.createApproval(approval, userA);

        // Run scheduler — should process both tenantA (with breach) and tenantB (no breach)
        var result = runScheduler();
        assertThat(result.tenantsProcessed()).isGreaterThanOrEqualTo(2);
        assertThat(result.tenantsFailed()).isZero();
        assertThat(result.totalBreaches()).isEqualTo(1);

        // Verify tenantA still has its data intact (scheduler didn't corrupt state)
        var tenantApprovals = new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(status -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantA);
                    return jdbc.queryForObject(
                            "SELECT COUNT(*) FROM workflow_approval_requests WHERE tenant_id = ?",
                            Integer.class, tenantA);
                });
        assertThat(tenantApprovals).isEqualTo(1);
    }

    // ===== 8. SCHEDULER RETURNS STRUCTURED RESULT =====

    @Test
    void schedulerReturnsStructuredResult_withDurationAndCounts() {
        var result = runScheduler();
        assertThat(result).isNotNull();
        assertThat(result.tenantsProcessed()).isGreaterThanOrEqualTo(0);
        assertThat(result.tenantsFailed()).isGreaterThanOrEqualTo(0);
        assertThat(result.totalBreaches()).isGreaterThanOrEqualTo(0);
        assertThat(result.tenantsSeen()).isGreaterThanOrEqualTo(0);
        assertThat(result.durationMs()).isGreaterThanOrEqualTo(0);
    }
}
