package com.sanad.platform.workflow.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;

import io.micrometer.core.instrument.MeterRegistry;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SLA Monitoring Scheduler for the Workflow Engine.
 *
 * <p>Periodically invokes {@link WorkflowMonitoringService#checkAllSlaBreaches(UUID)}
 * for every ACTIVE tenant. Designed to be:
 *
 * <ul>
 *   <li><strong>Idempotent</strong> — calling it N times produces the same result as 1 time.
 *       The monitoring service is read-only; it does not mutate workflow state.</li>
 *   <li><strong>Multi-tenant safe</strong> — iterates only ACTIVE tenants and runs each in
 *       its own short transaction to prevent one slow/failing tenant from blocking others.</li>
 *   <li><strong>FK-safe</strong> — no system-generated audit records (the monitoring service
 *       is read-only, so no actor_user_id is required).</li>
 *   <li><strong>Failure-isolated</strong> — a per-tenant failure is logged and swallowed;
 *       the scheduler continues with the next tenant. State is never corrupted.</li>
 *   <li><strong>Conditionally enabled</strong> — only runs when {@code scheduling.enabled=true}
 *       (inherited from {@link com.sanad.platform.config.SchedulingConfig}). In tests,
 *       the bean is created but {@code @Scheduled} methods are NOT invoked automatically.</li>
 * </ul>
 *
 * <p><strong>Testability:</strong> the {@link #runSlaCheck()} method is public so unit/integration
 * tests can invoke it directly to verify behavior without relying on Spring's scheduler.
 */
@Component
public class WorkflowSlaScheduler {

    private static final Logger log = LoggerFactory.getLogger(WorkflowSlaScheduler.class);

    /** Maximum number of tenants processed per scheduler tick (safety bound). */
    private static final int MAX_TENANTS_PER_TICK = 200;

    private final WorkflowMonitoringService monitoringService;
    private final WorkflowSlaEscalationService escalationService;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final TenantRlsTransactionContext tenantContext;
    private final boolean schedulerEnabled;
    private final long schedulingIntervalSeconds;

    // Observability (AG3): bounded counters/gauges only — no tenant, user,
    // instance, or free-text labels. Metric failure never fails a tick.
    private final io.micrometer.core.instrument.Counter tickCounter;
    private final io.micrometer.core.instrument.Counter tickFailureCounter;
    private final io.micrometer.core.instrument.Counter slaBreachCounter;
    private final AtomicLong lastSuccessfulTickEpoch = new AtomicLong(0);
    private final AtomicLong schedulerLagSeconds = new AtomicLong(0);

    @Autowired
    public WorkflowSlaScheduler(
            WorkflowMonitoringService monitoringService,
            WorkflowSlaEscalationService escalationService,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            TenantRlsTransactionContext tenantContext,
            @Value("${scheduling.enabled:false}") boolean schedulerEnabled,
            @Value("${sanad.workflow.sla.interval-ms:300000}") long schedulingIntervalMs,
            MeterRegistry meterRegistry) {
        this.monitoringService = monitoringService;
        this.escalationService = escalationService;
        this.jdbc = jdbc;
        this.transactionManager = transactionManager;
        this.tenantContext = tenantContext;
        this.schedulerEnabled = schedulerEnabled;
        this.schedulingIntervalSeconds = Math.max(1, (schedulingIntervalMs + 999) / 1000);
        this.tickCounter = meterRegistry.counter("workflow_scheduler_ticks_total");
        this.tickFailureCounter = meterRegistry.counter("workflow_scheduler_tick_failures_total");
        this.slaBreachCounter = meterRegistry.counter("workflow_sla_breach_total");
        meterRegistry.gauge("workflow_scheduler_last_success_epoch_seconds", lastSuccessfulTickEpoch);
        meterRegistry.gauge("workflow_scheduler_lag_seconds", schedulerLagSeconds);
    }

    /**
     * Periodically check SLA breaches for every active tenant.
     *
     * <p>Uses a fixed delay of 5 minutes (300_000 ms) with an initial delay of 60 seconds
     * to allow the application to fully start before the first check.
     *
     * <p>The delay is intentionally conservative to avoid overlapping executions on
     * slow Render instances. The delay can be overridden via {@code sanad.workflow.sla.interval-ms}.
     */
    @Scheduled(fixedDelayString = "${sanad.workflow.sla.interval-ms:300000}",
               initialDelayString = "${sanad.workflow.sla.initial-delay-ms:60000}")
    public void runSlaCheck() {
        if (!schedulerEnabled) {
            log.debug("WorkflowSlaScheduler: scheduling.enabled=false, skipping tick");
            return;
        }
        runSlaCheckInternal();
    }

    /**
     * Testable entry point — does NOT check {@code scheduling.enabled}.
     * Tests call this directly to verify behavior.
     */
    @Transactional(propagation = Propagation.NEVER)
    public SlaCheckResult runSlaCheckInternal() {
        long startedAt = System.currentTimeMillis();
        updateSchedulerLag(Instant.now().getEpochSecond());
        int tenantsProcessed = 0;
        int tenantsFailed = 0;
        int totalBreaches = 0;

        List<UUID> tenantIds;
        try {
            tenantIds = jdbc.queryForList(
                    "SELECT id FROM tenants WHERE status = 'ACTIVE' ORDER BY created_at ASC LIMIT ?",
                    UUID.class, MAX_TENANTS_PER_TICK);
        } catch (DataAccessException e) {
            log.error("WorkflowSlaScheduler: failed to load tenants list", e);
            return new SlaCheckResult(0, 0, 0, 0, System.currentTimeMillis() - startedAt);
        }

        // A self-call to @Transactional checkTenant() does NOT traverse a
        // Spring proxy. Open a real REQUIRES_NEW transaction explicitly and
        // attach the HMAC-verified tenant scope before any tenant-data SQL.
        // The selected tenant comes exclusively from this trusted scheduler's
        // bounded database enumeration, never from an HTTP caller.
        TransactionTemplate tenantTransaction = new TransactionTemplate(transactionManager);
        tenantTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (UUID tenantId : tenantIds) {
            try {
                Integer breaches = tenantTransaction.execute(status -> {
                    tenantContext.applyForCurrentTransaction(tenantId);
                    return checkTenant(tenantId);
                });
                if (breaches == null) {
                    throw new IllegalStateException("SLA tenant transaction returned no breach count");
                }
                totalBreaches += breaches;
                tenantsProcessed++;
            } catch (Exception e) {
                tenantsFailed++;
                log.error("WorkflowSlaScheduler: failed to check tenant {}: {}",
                        tenantId, e.getMessage(), e);
                // Continue with the next tenant — failure isolation.
            }
        }

        long durationMs = System.currentTimeMillis() - startedAt;
        log.info("WorkflowSlaScheduler: processed={} failed={} totalBreaches={} durationMs={}",
                tenantsProcessed, tenantsFailed, totalBreaches, durationMs);
        tickCounter.increment();
        slaBreachCounter.increment(totalBreaches);
        if (tenantsFailed > 0) {
            tickFailureCounter.increment(tenantsFailed);
        }
        lastSuccessfulTickEpoch.set(Instant.now().getEpochSecond());
        return new SlaCheckResult(tenantsProcessed, tenantsFailed, totalBreaches,
                tenantIds.size(), durationMs);
    }

    /**
     * Delay beyond the configured fixed-delay cadence since the previous
     * completed tick. First-run lag is defined as zero.
     */
    private void updateSchedulerLag(long startedEpoch) {
        long previousSuccess = lastSuccessfulTickEpoch.get();
        long lag = previousSuccess == 0
                ? 0
                : Math.max(0, startedEpoch - previousSuccess - schedulingIntervalSeconds);
        schedulerLagSeconds.set(lag);
    }

    /**
     * Check SLA breaches for a single tenant in its own transaction, then
     * run the escalation command worker for the same tenant (V3/G3/AF3):
     * overdue Y2 work items receive an idempotent SLA_BREACH incident and an
     * IN_APP SLA_BREACHED intent. The escalation never mutates the work item
     * (B1 dominance). Failures in one tenant's check do not pollute the
     * transaction state of other tenants.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int checkTenant(UUID tenantId) {
        int breaches = monitoringService.checkAllSlaBreaches(tenantId);
        if (breaches > 0) {
            escalationService.escalateTenant(tenantId);
        }
        return breaches;
    }

    /** Result of a single scheduler tick. Used for test assertions. */
    public record SlaCheckResult(
            int tenantsProcessed,
            int tenantsFailed,
            int totalBreaches,
            int tenantsSeen,
            long durationMs
    ) {}
}
