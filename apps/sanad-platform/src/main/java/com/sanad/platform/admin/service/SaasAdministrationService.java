package com.sanad.platform.admin.service;

import com.sanad.platform.admin.api.SaasAdminDtos.CancelSubscriptionRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.ChangeSeatsRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.ChangeSubscriptionPlanRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.CreatePlanRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.CreateSubscriptionRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.EntitlementRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.EntitlementResponse;
import com.sanad.platform.admin.api.SaasAdminDtos.InvoiceResponse;
import com.sanad.platform.admin.api.SaasAdminDtos.MarkInvoicePaidRequest;
import com.sanad.platform.admin.api.SaasAdminDtos.PlanResponse;
import com.sanad.platform.admin.api.SaasAdminDtos.SubscriptionEventResponse;
import com.sanad.platform.admin.api.SaasAdminDtos.SubscriptionResponse;
import com.sanad.platform.admin.api.SaasAdminDtos.UpdatePlanRequest;
import com.sanad.platform.module.entitlement.SubscriptionEntitlementListener;
import com.sanad.platform.subscription.change.SubscriptionChangeService;
import com.sanad.platform.subscription.lifecycle.ExpiredSuccessorGate;
import com.sanad.platform.subscription.lifecycle.SubscriptionCommandService;
import com.sanad.platform.subscription.lifecycle.SubscriptionResolutionService;
import com.sanad.platform.subscription.billing.application.BillingOutbox;
import com.sanad.platform.subscription.billing.domain.SubscriptionFinancePort;
import com.sanad.platform.subscription.item.SubscriptionItemRepository;
import com.sanad.platform.subscription.pricing.PriceCalculator;
import com.sanad.platform.subscription.pricing.PriceEntity;
import com.sanad.platform.subscription.pricing.PriceRepository;
import com.sanad.platform.subscription.pricing.PriceResolver;
import com.sanad.platform.subscription.pricing.PriceTier;
import com.sanad.platform.security.rls.AdministrativeWriteContext;
import com.sanad.platform.security.rls.TenantRlsTransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** SaaS administration engine for plans, entitlements, subscriptions, upgrades, and invoices. */
@Service
public class SaasAdministrationService {

    private static final Logger log = LoggerFactory.getLogger(SaasAdministrationService.class);

    private static final Set<String> PLAN_STATUSES = Set.of("ACTIVE", "INACTIVE", "ARCHIVED");
    private static final Set<String> COMMERCIAL_MUTATION_STATUSES = Set.of(
            "TRIAL", "TRIALING", "ACTIVE", "PAST_DUE", "GRACE_PERIOD");
    private static final Set<String> BILLING_CYCLES = Set.of("MONTHLY", "ANNUAL");
    private static final DateTimeFormatter INVOICE_DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final JdbcTemplate jdbcTemplate;
    private final PlatformAuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final BillingStateService billingStateService;
    private final SubscriptionChangeService changeService;
    private final SubscriptionCommandService commandService;
    private final SubscriptionResolutionService resolution;
    private final ExpiredSuccessorGate successorGate;
    private final SubscriptionFinancePort subscriptionFinancePort;
    private final BillingOutbox billingOutbox;
    private final TenantRlsTransactionContext tenantRlsContext;

    @Autowired
    public SaasAdministrationService(JdbcTemplate jdbcTemplate, PlatformAuditService auditService,
                                     ApplicationEventPublisher eventPublisher,
                                     BillingStateService billingStateService,
                                     SubscriptionChangeService changeService,
                                     SubscriptionCommandService commandService,
                                     SubscriptionResolutionService resolution,
                                     ExpiredSuccessorGate successorGate,
                                     SubscriptionFinancePort subscriptionFinancePort,
                                     BillingOutbox billingOutbox,
                                     TenantRlsTransactionContext tenantRlsContext) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.billingStateService = billingStateService;
        this.changeService = changeService;
        this.commandService = commandService;
        this.resolution = resolution;
        this.successorGate = successorGate;
        this.subscriptionFinancePort = java.util.Objects.requireNonNull(
                subscriptionFinancePort, "subscriptionFinancePort");
        this.billingOutbox = java.util.Objects.requireNonNull(
                billingOutbox, "billingOutbox");
        this.tenantRlsContext = java.util.Objects.requireNonNull(
                tenantRlsContext, "tenantRlsContext");
    }

    /**
     * Backward-compatible direct-instantiation constructor used by legacy tests.
     * Production Spring wiring always uses the @Autowired constructor above and
     * therefore cannot omit the R0C13 Finance port.
     */
    public SaasAdministrationService(JdbcTemplate jdbcTemplate, PlatformAuditService auditService,
                                     ApplicationEventPublisher eventPublisher,
                                     BillingStateService billingStateService,
                                     SubscriptionChangeService changeService,
                                     SubscriptionCommandService commandService,
                                     SubscriptionResolutionService resolution,
                                     ExpiredSuccessorGate successorGate) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.billingStateService = billingStateService;
        this.changeService = changeService;
        this.commandService = commandService;
        this.resolution = resolution;
        this.successorGate = successorGate;
        this.subscriptionFinancePort = null;
        this.billingOutbox = null;
        this.tenantRlsContext = null;
    }

    /**
     * Backward-compatible constructor for direct instantiation (tests):
     * self-wires the canonical authorities from the same JdbcTemplate.
     * R0C-4 (recovery STAGE-3): every effective PLAN composition change in
     * this engine is delegated to that authority. R0C-7: every lifecycle
     * status transition is delegated to the canonical command service.
     */
    public SaasAdministrationService(JdbcTemplate jdbcTemplate, PlatformAuditService auditService,
                                     ApplicationEventPublisher eventPublisher,
                                     BillingStateService billingStateService) {
        this(jdbcTemplate, auditService, eventPublisher, billingStateService,
                new SubscriptionChangeService(jdbcTemplate,
                        new SubscriptionItemRepository(jdbcTemplate),
                        new PriceResolver(new PriceRepository(jdbcTemplate))),
                new SubscriptionCommandService(jdbcTemplate, auditService, eventPublisher),
                new SubscriptionResolutionService(jdbcTemplate),
                new ExpiredSuccessorGate());
    }

    /**
     * Backward-compatible constructor (tests) with explicit canonical
     * collaborators: self-wires the R0C-10 authorities from the same
     * JdbcTemplate.
     */
    public SaasAdministrationService(JdbcTemplate jdbcTemplate, PlatformAuditService auditService,
                                     ApplicationEventPublisher eventPublisher,
                                     BillingStateService billingStateService,
                                     SubscriptionChangeService changeService,
                                     SubscriptionCommandService commandService) {
        this(jdbcTemplate, auditService, eventPublisher, billingStateService,
                changeService, commandService,
                new SubscriptionResolutionService(jdbcTemplate),
                new ExpiredSuccessorGate());
    }

    // Billing recovery is intentionally AFTER COMMIT. Running the
    // BillingStateService inside the payment transaction would join it; a
    // downstream runtime/SQL failure could mark it rollback-only even if
    // caught here and undo the successful payment.
    private void scheduleBillingReevaluationAfterCommit(UUID tenantId) {
        Runnable reevaluate = () -> {
            try {
                billingStateService.evaluateAndTransitionAfterCommit(tenantId);
            } catch (Exception e) {
                log.error("Invoice payment committed but billing-state re-evaluation failed for tenant {}",
                        tenantId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    reevaluate.run();
                }
            });
        } else {
            reevaluate.run();
        }
    }

    /**
     * Publish an entitlement recalculation event AFTER the current transaction commits.
     * This ensures the entitlement cache is only refreshed if the subscription
     * change actually persisted.
     */
    private void publishEntitlementRecalculationAfterCommit(UUID tenantId, UUID subscriptionId, UUID planId,
                                                              String eventType) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    switch (eventType) {
                        case "SUBSCRIPTION_ACTIVATED" -> eventPublisher.publishEvent(
                                new SubscriptionEntitlementListener.SubscriptionActivatedEvent(tenantId, subscriptionId, planId));
                        case "SUBSCRIPTION_PLAN_CHANGED" -> eventPublisher.publishEvent(
                                new SubscriptionEntitlementListener.SubscriptionPlanChangedEvent(tenantId, subscriptionId, null, planId));
                        case "SUBSCRIPTION_SUSPENDED" -> eventPublisher.publishEvent(
                                new SubscriptionEntitlementListener.SubscriptionSuspendedEvent(tenantId, subscriptionId));
                        case "SUBSCRIPTION_RESUMED" -> eventPublisher.publishEvent(
                                new SubscriptionEntitlementListener.SubscriptionResumedEvent(tenantId, subscriptionId));
                        case "SUBSCRIPTION_CANCELLED" -> eventPublisher.publishEvent(
                                new SubscriptionEntitlementListener.SubscriptionCancelledEvent(tenantId, subscriptionId));
                        default -> { /* no event for unrecognized types */ }
                    }
                }
            });
        } else {
            // No transaction active — publish immediately
            switch (eventType) {
                case "SUBSCRIPTION_ACTIVATED" -> eventPublisher.publishEvent(
                        new SubscriptionEntitlementListener.SubscriptionActivatedEvent(tenantId, subscriptionId, planId));
                case "SUBSCRIPTION_PLAN_CHANGED" -> eventPublisher.publishEvent(
                        new SubscriptionEntitlementListener.SubscriptionPlanChangedEvent(tenantId, subscriptionId, null, planId));
                case "SUBSCRIPTION_SUSPENDED" -> eventPublisher.publishEvent(
                        new SubscriptionEntitlementListener.SubscriptionSuspendedEvent(tenantId, subscriptionId));
                case "SUBSCRIPTION_RESUMED" -> eventPublisher.publishEvent(
                        new SubscriptionEntitlementListener.SubscriptionResumedEvent(tenantId, subscriptionId));
                case "SUBSCRIPTION_CANCELLED" -> eventPublisher.publishEvent(
                        new SubscriptionEntitlementListener.SubscriptionCancelledEvent(tenantId, subscriptionId));
                default -> { }
            }
        }
    }

    @Transactional(readOnly = true)
    public List<PlanResponse> listPlans() {
        return jdbcTemplate.query(
                "SELECT id, code, name, description, status, currency_code, monthly_price_minor, "
                        + "annual_price_minor, trial_days, max_users, max_organizations, storage_mb, created_at, updated_at "
                        + "FROM saas_plans ORDER BY monthly_price_minor, code",
                this::mapPlanCore
        ).stream().map(this::toPlanResponse).toList();
    }

    @Transactional(readOnly = true)
    public PlanResponse getPlan(UUID planId) {
        List<PlanCore> rows = jdbcTemplate.query(
                "SELECT id, code, name, description, status, currency_code, monthly_price_minor, "
                        + "annual_price_minor, trial_days, max_users, max_organizations, storage_mb, created_at, updated_at "
                        + "FROM saas_plans WHERE id = ?",
                this::mapPlanCore,
                planId
        );
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        }
        return toPlanResponse(rows.get(0));
    }

    @Transactional
    public PlanResponse createPlan(CreatePlanRequest request, Authentication authentication) {
        String code = normalizeCode(request.code());
        if (count("SELECT COUNT(*) FROM saas_plans WHERE code = ?", code) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Plan code already exists");
        }
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        AdministrativeWriteContext.bind(jdbcTemplate, "saas_plans", "INSERT");
        jdbcTemplate.update(
                "INSERT INTO saas_plans "
                        + "(id, code, name, description, status, currency_code, monthly_price_minor, annual_price_minor, "
                        + "trial_days, max_users, max_organizations, storage_mb, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, code, request.name().trim(), blankToNull(request.description()),
                normalizeCurrency(request.currencyCode()), request.monthlyPriceMinor(), request.annualPriceMinor(),
                request.trialDays(), request.maxUsers(), request.maxOrganizations(), request.storageMb(), Timestamp.from(now), Timestamp.from(now));
        replaceEntitlements(id, request.entitlements());
        PlanResponse created = getPlan(id);
        auditService.success(authentication, null, "PLAN.CREATE", "SAAS_PLAN", id.toString(),
                "Created from control plane", null, created);
        return created;
    }

    @Transactional
    public PlanResponse updatePlan(UUID planId, UpdatePlanRequest request, Authentication authentication) {
        PlanResponse before = getPlan(planId);
        // tenant_subscriptions / organizations are FORCE RLS (V20261029_1):
        // the plan-limit guard aggregates across ALL subscriber tenants, which
        // a single ambient GUC cannot see. Enumerate the platform tenant
        // directory (non-RLS) and fold the per-tenant maximums through the
        // trusted scoped path — fail-closed RLS stays fully enforced.
        long highestSeatUsage = 0;
        long highestOrganizationUsage = 0;
        List<UUID> subscriberTenantIds = jdbcTemplate.queryForList(
                "SELECT id FROM tenants ORDER BY id", UUID.class);
        for (UUID subscriberTenantId : subscriberTenantIds) {
            if (tenantRlsContext != null) {
                tenantRlsContext.applyForCurrentTransaction(subscriberTenantId);
            }
            Long seatUsage = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(seat_quantity), 0) FROM tenant_subscriptions "
                            + "WHERE plan_id = ? AND status NOT IN ('CANCELLED', 'EXPIRED', 'TERMINATED')",
                    Long.class, planId);
            if (seatUsage != null && seatUsage > highestSeatUsage) {
                highestSeatUsage = seatUsage;
            }
            Long organizationUsage = jdbcTemplate.queryForObject(
                    "SELECT COUNT(o.id) FROM tenant_subscriptions s "
                            + "LEFT JOIN organizations o ON o.tenant_id = s.tenant_id AND o.status <> 'ARCHIVED' "
                            + "WHERE s.plan_id = ? AND s.tenant_id = ? "
                            + "  AND s.status NOT IN ('CANCELLED', 'EXPIRED', 'TERMINATED')",
                    Long.class, planId, subscriberTenantId);
            if (organizationUsage != null && organizationUsage > highestOrganizationUsage) {
                highestOrganizationUsage = organizationUsage;
            }
        }
        if (tenantRlsContext != null && authentication != null
                && authentication.getDetails() instanceof Map<?, ?> details
                && details.get("tenant_id") != null) {
            // Restore the actor's own tenant scope for the remainder of the
            // control-plane transaction (saas_plans reads are not RLS-bound,
            // but later tenant-scoped writes in the same request must target
            // the actor's tenant, not the last enumerated subscriber).
            tenantRlsContext.applyForCurrentTransaction(
                    UUID.fromString(details.get("tenant_id").toString()));
        }
        if (request.maxUsers() < highestSeatUsage || request.maxOrganizations() < highestOrganizationUsage) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Plan limits cannot be reduced below current subscriber usage");
        }

        AdministrativeWriteContext.bind(jdbcTemplate, "saas_plans", "UPDATE");
        jdbcTemplate.update(
                "UPDATE saas_plans SET name = ?, description = ?, currency_code = ?, monthly_price_minor = ?, "
                        + "annual_price_minor = ?, trial_days = ?, max_users = ?, max_organizations = ?, storage_mb = ?, "
                        + "updated_at = ? WHERE id = ?",
                request.name().trim(), blankToNull(request.description()), normalizeCurrency(request.currencyCode()),
                request.monthlyPriceMinor(), request.annualPriceMinor(), request.trialDays(), request.maxUsers(),
                request.maxOrganizations(), request.storageMb(), Timestamp.from(Instant.now()), planId);
        replaceEntitlements(planId, request.entitlements());
        PlanResponse after = getPlan(planId);
        auditService.success(authentication, null, "PLAN.UPDATE", "SAAS_PLAN", planId.toString(),
                "Updated from control plane", before, after);
        return after;
    }

    @Transactional
    public PlanResponse changePlanStatus(
            UUID planId,
            String requestedStatus,
            String reason,
            Authentication authentication
    ) {
        PlanResponse before = getPlan(planId);
        String status = normalize(requestedStatus);
        if (!PLAN_STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported plan status");
        }
        AdministrativeWriteContext.bind(jdbcTemplate, "saas_plans", "UPDATE");
        jdbcTemplate.update("UPDATE saas_plans SET status = ?, updated_at = ? WHERE id = ?",
                status, Timestamp.from(Instant.now()), planId);
        PlanResponse after = getPlan(planId);
        auditService.success(authentication, null, "PLAN.STATUS.CHANGE", "SAAS_PLAN", planId.toString(),
                reason, before, after);
        return after;
    }

    @Transactional(readOnly = true)
    public List<SubscriptionResponse> listSubscriptions(UUID tenantId) {
        String base = subscriptionSelect();
        if (tenantId == null) {
            return jdbcTemplate.query(base + " ORDER BY s.created_at DESC", this::mapSubscription);
        }
        return jdbcTemplate.query(base + " WHERE s.tenant_id = ? ORDER BY s.created_at DESC",
                this::mapSubscription, tenantId);
    }

    @Transactional(readOnly = true)
    public SubscriptionResponse getSubscription(UUID subscriptionId) {
        // D5 (UAT-07/17/18, 2026-11-16): control-plane operations are addressed
        // by subscription id while the HTTP transaction is RLS-bound to the
        // ACTING tenant. tenant_subscriptions is fail-closed FORCE RLS, so the
        // read below returns zero rows for any other tenant's subscription
        // ("Subscription not found") even for the EXECUTIVE_MANAGE operator.
        // Resolve the owner through the trusted security-definer primitive
        // (V20261116_2) and re-scope; authorization was already enforced
        // upstream (control-plane guard + @RequireCapability).
        scopeToSubscriptionOwner(subscriptionId);
        List<SubscriptionResponse> rows = jdbcTemplate.query(
                subscriptionSelect() + " WHERE s.id = ?",
                this::mapSubscription,
                subscriptionId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Subscription not found");
        }
        return rows.get(0);
    }

    /**
     * Trusted control-plane re-scoping to the owning tenant of a subscription.
     * No-op when no RLS context is wired (bare test harnesses).
     */
    private void scopeToSubscriptionOwner(UUID subscriptionId) {
        if (tenantRlsContext == null) {
            return;
        }
        List<UUID> owners = jdbcTemplate.queryForList(
                "SELECT tenant_id FROM platform_subscription_owners WHERE subscription_id = ?",
                UUID.class, subscriptionId);
        if (owners.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Subscription not found");
        }
        tenantRlsContext.applyForCurrentTransaction(owners.get(0));
    }

    @Transactional(readOnly = true)
    public List<EntitlementResponse> subscriptionEntitlements(UUID subscriptionId) {
        SubscriptionResponse subscription = getSubscription(subscriptionId);
        return jdbcTemplate.query(
                "SELECT e.id, e.feature_code, e.enabled, e.limit_value FROM saas_plan_entitlements e "
                        + "WHERE e.plan_id = ? ORDER BY e.feature_code",
                this::mapEntitlement,
                subscription.planId());
    }

    @Transactional(readOnly = true)
    public List<SubscriptionEventResponse> subscriptionEvents(UUID subscriptionId) {
        getSubscription(subscriptionId);
        return jdbcTemplate.query(
                "SELECT id, subscription_id, action, old_plan_id, new_plan_id, effective_mode, adjustment_minor, "
                        + "reason, effective_at, created_at FROM subscription_change_events "
                        + "WHERE subscription_id = ? ORDER BY created_at DESC",
                this::mapSubscriptionEvent,
                subscriptionId);
    }

    @Transactional
    public SubscriptionResponse createSubscription(
            CreateSubscriptionRequest request,
            Authentication authentication
    ) {
        ensureTenant(request.tenantId());
        // Control-plane subscription birth writes/reads the TARGET tenant's
        // FORCE-RLS rows (tenant_subscriptions, billing_invoices,
        // subscription_* tables — V20261029_1) while the actor's SecurityContext
        // carries the control-plane tenant. Re-scope the transaction to the
        // target tenant through the trusted path: the id is validated by
        // ensureTenant (platform tenant directory, non-RLS) and guarded
        // upstream by ControlPlaneAccessGuard.
        if (tenantRlsContext != null) {
            tenantRlsContext.applyForCurrentTransaction(request.tenantId());
        }
        // R0C-10 MODEL_B creation guard (replaces the legacy all-history
        // COUNT(*)-per-tenant guard). Decisions, in order:
        //   1. effective subscription exists -> CONFLICT (unchanged contract);
        //   2. no effective subscription, no history -> first creation;
        //   3. latest historical state (deterministic created_at DESC, id DESC):
        //      EXPIRED  -> gate OFF: legacy fail-closed rejection (R0C-9 dead
        //                 end preserved bit-for-bit);
        //                 gate ON: approved continuation — a NEW row is
        //                 inserted through the existing creation contract with
        //                 the trial FORCED OFF (no automatic second trial);
        //                 the partial unique index is the concurrency backstop;
        //      CANCELLED-> create-new rejected (resume is the sanctioned path);
        //      TERMINATED-> re-subscription deferred (fail closed).
        if (resolution.hasEffectiveSubscription(request.tenantId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant already has a subscription");
        }
        boolean successorCreation = false;
        SubscriptionResolutionService.HistoricalSubscription latest =
                resolution.findLatestHistorical(request.tenantId()).orElse(null);
        if (latest != null) {
            switch (latest.status()) {
                case "EXPIRED" -> {
                    if (!successorGate.isEnabled()) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant already has a subscription");
                    }
                    successorCreation = true;
                }
                case "CANCELLED" -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Tenant has a CANCELLED subscription; resume it instead of creating a new subscription");
                case "TERMINATED" -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Re-subscription after TERMINATED is deferred");
                default -> throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant already has a subscription");
            }
        }
        PlanResponse plan = activePlan(request.planId());
        // R0C-4: canonical target version resolution — fail closed BEFORE any
        // row is written when the plan has no ACTIVE version.
        UUID planVersionId = changeService.resolveActivePlanVersion(request.planId());
        String planVersionCurrency = planVersionCurrency(planVersionId);
        String billingCycle = normalizeCycle(request.billingCycle());
        validateUsageAgainstPlan(request.tenantId(), request.seatQuantity(), plan);

        // R0C-10 Task E: an EXPIRED successor NEVER silently receives another
        // trial — the trial decision is forced off for the continuation path,
        // regardless of plan default or request payload. Trial grants for
        // successors as a manual/product policy are deferred (out of scope).
        int trialDays = successorCreation ? 0
                : (request.trialDays() == null ? plan.trialDays() : request.trialDays());
        Instant now = Instant.now();
        Instant trialEndsAt = trialDays > 0 ? now.plus(Duration.ofDays(trialDays)) : null;
        Instant periodEnd = trialEndsAt != null ? trialEndsAt : nextPeriod(now, billingCycle);
        String status = trialEndsAt == null ? "ACTIVE" : "TRIALING";
        UUID id = UUID.randomUUID();
        try {
            jdbcTemplate.update(
                    "INSERT INTO tenant_subscriptions "
                            + "(id, tenant_id, plan_id, plan_version_id, pending_plan_id, status, billing_cycle, pending_billing_cycle, "
                            + "seat_quantity, credit_balance_minor, started_at, trial_ends_at, current_period_start, "
                            + "current_period_end, cancel_at_period_end, cancelled_at, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, NULL, ?, ?, NULL, ?, 0, ?, ?, ?, ?, FALSE, NULL, ?, ?)",
                    id, request.tenantId(), request.planId(), planVersionId, status, billingCycle, request.seatQuantity(),
                    Timestamp.from(now), trialEndsAt == null ? null : Timestamp.from(trialEndsAt),
                    Timestamp.from(now), Timestamp.from(periodEnd), Timestamp.from(now), Timestamp.from(now));
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // R0C-10 Task J: the partial unique index
            // uk_tenant_subscriptions_effective is the final concurrency
            // backstop. A lost creation race is translated into the
            // repository-standard deterministic domain outcome — the same
            // CONFLICT a sequential caller would receive. No raw PostgreSQL
            // constraint details leak to API consumers.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant already has a subscription");
        }
        // R0C-4: canonical birth of the initial ACTIVE PLAN item — every
        // subscription is born inside the canonical composition model.
        changeService.insertInitialPlanItem(id, request.tenantId(), request.planId(), planVersionId,
                price(plan, billingCycle), planVersionCurrency, request.seatQuantity());
        recordEvent(id, request.tenantId(), "SUBSCRIPTION.CREATED", null, request.planId(), "IMMEDIATE", 0,
                "Subscription created", now, authentication);
        SubscriptionResponse created = getSubscription(id);
        if (trialEndsAt == null) {
            issueRecurringInvoice(created, plan, "Initial subscription period");
        }
        auditService.success(authentication, request.tenantId(), "SUBSCRIPTION.CREATE", "TENANT_SUBSCRIPTION",
                id.toString(), "Created from control plane", null, created);
        publishEntitlementRecalculationAfterCommit(request.tenantId(), id, request.planId(),
                "SUBSCRIPTION_ACTIVATED");
        return getSubscription(id);
    }

    @Transactional
    public SubscriptionResponse changePlan(
            UUID subscriptionId,
            ChangeSubscriptionPlanRequest request,
            Authentication authentication
    ) {
        SubscriptionResponse before = getSubscription(subscriptionId);
        ensureCommerciallyMutableSubscription(before);
        PlanResponse targetPlan = activePlan(request.planId());
        validateUsageAgainstPlan(before.tenantId(), before.seatQuantity(), targetPlan);
        String targetCycle = normalizeCycle(request.billingCycle());
        String mode = normalize(request.effectiveMode());
        if (!Set.of("IMMEDIATE", "NEXT_CYCLE").contains(mode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported effective mode");
        }
        if (mode.equals("NEXT_CYCLE")) {
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET pending_plan_id = ?, pending_billing_cycle = ?, updated_at = ? WHERE id = ?",
                    targetPlan.id(), targetCycle, Timestamp.from(Instant.now()), subscriptionId);
            recordEvent(subscriptionId, before.tenantId(), "PLAN.CHANGE.SCHEDULED", before.planId(), targetPlan.id(),
                    mode, 0, request.reason(), before.currentPeriodEnd(), authentication);
        } else {
            PlanResponse oldPlan = getPlan(before.planId());
            // R0C-4: canonical target version resolution — fail closed before
            // any mutation when the target plan has no ACTIVE version.
            UUID targetVersionId = changeService.resolveActivePlanVersion(targetPlan.id());
            String targetVersionCurrency = planVersionCurrency(targetVersionId);
            if (!targetVersionCurrency.equals(before.currencyCode())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Immediate plan change cannot prorate across different pinned currencies");
            }
            long adjustment = proratedAdjustment(before, oldPlan, targetPlan, targetVersionId, targetCycle);
            if (adjustment < 0) {
                jdbcTemplate.update(
                        "UPDATE tenant_subscriptions SET credit_balance_minor = credit_balance_minor + ?, "
                                + "billing_cycle = ?, pending_plan_id = NULL, pending_billing_cycle = NULL, updated_at = ? "
                                + "WHERE id = ?",
                        Math.abs(adjustment), targetCycle, Timestamp.from(Instant.now()), subscriptionId);
            } else {
                jdbcTemplate.update(
                        "UPDATE tenant_subscriptions SET billing_cycle = ?, pending_plan_id = NULL, "
                                + "pending_billing_cycle = NULL, updated_at = ? WHERE id = ?",
                        targetCycle, Timestamp.from(Instant.now()), subscriptionId);
            }
            // R0C-4: plan composition (item swap + anchors + command ledger)
            // flows through the canonical authority — this engine no longer
            // writes plan_id directly. Billing, proration, invoices, events,
            // audit and entitlement publishing stay exactly as before.
            changeService.applyCanonicalPlanCompositionChange(subscriptionId, targetPlan.id(), targetVersionId,
                    price(targetPlan, targetCycle), targetVersionCurrency, before.seatQuantity(),
                    request.reason(), before.tenantId(), null);
            if (adjustment > 0) {
                issueInvoice(getSubscription(subscriptionId), adjustment,
                        "Prorated immediate plan upgrade", before.currentPeriodStart(), before.currentPeriodEnd());
            }
            recordEvent(subscriptionId, before.tenantId(), "PLAN.CHANGE.APPLIED", before.planId(), targetPlan.id(),
                    mode, adjustment, request.reason(), Instant.now(), authentication);
        }
        SubscriptionResponse after = getSubscription(subscriptionId);
        auditService.success(authentication, before.tenantId(), "SUBSCRIPTION.PLAN.CHANGE", "TENANT_SUBSCRIPTION",
                subscriptionId.toString(), request.reason(), before, after);
        publishEntitlementRecalculationAfterCommit(before.tenantId(), subscriptionId, after.planId(),
                "SUBSCRIPTION_PLAN_CHANGED");
        return after;
    }

    @Transactional
    public SubscriptionResponse changeSeats(
            UUID subscriptionId,
            ChangeSeatsRequest request,
            Authentication authentication
    ) {
        SubscriptionResponse before = getSubscription(subscriptionId);
        ensureCommerciallyMutableSubscription(before);
        PlanResponse plan = getPlan(before.planId());
        validateUsageAgainstPlan(before.tenantId(), request.seatQuantity(), plan);
        int oldSeats = before.seatQuantity();
        int newSeats = request.seatQuantity();
        long adjustment = 0;
        if (oldSeats != newSeats) {
            UUID planVersionId = currentPlanVersionId(subscriptionId);
            long oldAmount = recurringAmount(before, planVersionId, plan, before.billingCycle(), oldSeats);
            long newAmount = recurringAmount(before, planVersionId, plan, before.billingCycle(), newSeats);
            adjustment = prorate(newAmount - oldAmount,
                    before.currentPeriodStart(), before.currentPeriodEnd());
            if (adjustment < 0) {
                jdbcTemplate.update(
                        "UPDATE tenant_subscriptions SET seat_quantity = ?, credit_balance_minor = credit_balance_minor + ?, updated_at = ? WHERE id = ?",
                        newSeats, Math.abs(adjustment), Timestamp.from(Instant.now()), subscriptionId);
            } else {
                jdbcTemplate.update(
                        "UPDATE tenant_subscriptions SET seat_quantity = ?, updated_at = ? WHERE id = ?",
                        newSeats, Timestamp.from(Instant.now()), subscriptionId);
            }
            // R0C-6: the compatibility-anchored ACTIVE PLAN item quantity is
            // the item-model mirror of the seat count and must converge in
            // the SAME transaction (canonical authority owns the operation;
            // secondary PLAN items are never touched). Fail-closed — a
            // missing/anchor-mismatched item aborts the seat change before
            // any billing side effect.
            changeService.syncAnchoredPlanSeatQuantity(subscriptionId, before.planId(), newSeats);
            if (adjustment > 0) {
                issueInvoice(getSubscription(subscriptionId), adjustment,
                        "Prorated seat increase", before.currentPeriodStart(), before.currentPeriodEnd());
            }
            recordEvent(subscriptionId, before.tenantId(), "SEATS.CHANGED", before.planId(), before.planId(),
                    "IMMEDIATE", adjustment, request.reason(), Instant.now(), authentication);
        }
        SubscriptionResponse after = getSubscription(subscriptionId);
        auditService.success(authentication, before.tenantId(), "SUBSCRIPTION.SEATS.CHANGE", "TENANT_SUBSCRIPTION",
                subscriptionId.toString(), request.reason(), before, after);
        return after;
    }

    @Transactional
    public SubscriptionResponse cancelSubscription(
            UUID subscriptionId,
            CancelSubscriptionRequest request,
            Authentication authentication
    ) {
        SubscriptionResponse before = getSubscription(subscriptionId);
        String cancelCommand = request.immediate() ? "CANCEL" : "SCHEDULE_CANCELLATION";
        if (!com.sanad.platform.subscription.lifecycle.SubscriptionLifecycle.isLegal(
                cancelCommand, before.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cancellation is not allowed in subscription state " + before.status());
        }
        Instant now = Instant.now();
        if (request.immediate()) {
            // R0C-7: the status transition flows through the canonical command
            // authority (validation + status + cancelled_at + command ledger);
            // the legacy engine keeps its own events, audit, entitlement
            // publishing and the cancel_at_period_end flag.
            canonicalTransition(subscriptionId, "CANCEL", request.reason(), authentication);
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET cancel_at_period_end = FALSE, updated_at = ? WHERE id = ?",
                    Timestamp.from(now), subscriptionId);
            recordEvent(subscriptionId, before.tenantId(), "SUBSCRIPTION.CANCELLED", before.planId(), null,
                    "IMMEDIATE", 0, request.reason(), now, authentication);
        } else {
            // Scheduling is not a status transition: the canonical no-op
            // SCHEDULE_CANCELLATION command ledgers the operation (design doc
            // G3 command list) while the status stays untouched.
            canonicalTransition(subscriptionId, "SCHEDULE_CANCELLATION", request.reason(), authentication);
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET cancel_at_period_end = TRUE, updated_at = ? WHERE id = ?",
                    Timestamp.from(now), subscriptionId);
            recordEvent(subscriptionId, before.tenantId(), "SUBSCRIPTION.CANCELLATION.SCHEDULED", before.planId(), null,
                    "NEXT_CYCLE", 0, request.reason(), before.currentPeriodEnd(), authentication);
        }
        SubscriptionResponse after = getSubscription(subscriptionId);
        auditService.success(authentication, before.tenantId(), "SUBSCRIPTION.CANCEL", "TENANT_SUBSCRIPTION",
                subscriptionId.toString(), request.reason(), before, after);
        publishEntitlementRecalculationAfterCommit(before.tenantId(), subscriptionId, before.planId(),
                "SUBSCRIPTION_CANCELLED");
        return after;
    }

    @Transactional
    public SubscriptionResponse resumeSubscription(UUID subscriptionId, Authentication authentication) {
        SubscriptionResponse before = getSubscription(subscriptionId);
        // R0C-10 Task G (P1 defect fix): resume(EXPIRED) was a false success —
        // the status stayed EXPIRED while a misleading SUBSCRIPTION.RESUMED
        // change event, a SUBSCRIPTION.RESUME audit row and an entitlement
        // recalculation were emitted. TERMINATED is equally terminal. Both now
        // FAIL CLOSED before ANY side effect: no status mutation, no RESUMED
        // change event, no misleading audit, no entitlement recalculation, no
        // billing side effect, no provisioning side effect. resume() never
        // creates a successor (the gated continuation path is createSubscription).
        if ("EXPIRED".equals(before.status()) || "TERMINATED".equals(before.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Subscription is terminal (" + before.status() + ") and cannot be resumed");
        }
        Instant now = Instant.now();
        if (!"CANCELLED".equals(before.status())) {
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET cancel_at_period_end = FALSE, updated_at = ? WHERE id = ?",
                    Timestamp.from(now), subscriptionId);
        } else {
            // R0C-10 Task F: CANCELLED resume keeps the R0C-7 revival contract
            // ONLY while no effective successor exists — a cancelled row may
            // never resurrect alongside the tenant's effective subscription.
            if (resolution.hasEffectiveSubscription(before.tenantId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "An effective subscription already exists for this tenant; the CANCELLED subscription cannot be resumed");
            }
            PlanResponse plan = activePlan(before.planId());
            validateUsageAgainstPlan(before.tenantId(), before.seatQuantity(), plan);
            Instant periodEnd = nextPeriod(now, before.billingCycle());
            // R0C-7: the CANCELLED -> ACTIVE revival is the proven legacy
            // resume contract (renew refuses CANCELLED with "must be resumed
            // first"); the transition flows through the canonical RESUME
            // authority which also clears cancelled_at. The legacy engine
            // keeps the period reset, the resumption invoice and its own
            // events, audit and entitlement publishing.
            canonicalTransition(subscriptionId, "RESUME", "Resumed from control plane", authentication);
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET cancel_at_period_end = FALSE, "
                            + "current_period_start = ?, current_period_end = ?, updated_at = ? WHERE id = ?",
                    Timestamp.from(now), Timestamp.from(periodEnd), Timestamp.from(now), subscriptionId);
            issueRecurringInvoice(getSubscription(subscriptionId), plan, "Subscription resumed");
        }
        recordEvent(subscriptionId, before.tenantId(), "SUBSCRIPTION.RESUMED", before.planId(), before.planId(),
                "IMMEDIATE", 0, "Resumed from control plane", now, authentication);
        SubscriptionResponse after = getSubscription(subscriptionId);
        auditService.success(authentication, before.tenantId(), "SUBSCRIPTION.RESUME", "TENANT_SUBSCRIPTION",
                subscriptionId.toString(), "Resumed from control plane", before, after);
        publishEntitlementRecalculationAfterCommit(before.tenantId(), subscriptionId, before.planId(),
                "SUBSCRIPTION_RESUMED");
        return after;
    }

    @Transactional
    public SubscriptionResponse renewSubscription(UUID subscriptionId, Authentication authentication) {
        SubscriptionResponse before = getSubscription(subscriptionId);
        if ("CANCELLED".equals(before.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cancelled subscription must be resumed first");
        }
        Instant now = Instant.now();
        if (before.cancelAtPeriodEnd()) {
            // R0C-7: the scheduled cancellation application is an actual
            // CANCELLED status transition and flows through the canonical
            // CANCEL authority (status + cancelled_at + command ledger);
            // the legacy engine keeps the flag cleanup, its own event and
            // the early return wire behavior.
            canonicalTransition(subscriptionId, "CANCEL", "Scheduled cancellation applied", authentication);
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET cancel_at_period_end = FALSE, updated_at = ? WHERE id = ?",
                    Timestamp.from(now), subscriptionId);
            recordEvent(subscriptionId, before.tenantId(), "SUBSCRIPTION.CANCELLED", before.planId(), null,
                    "NEXT_CYCLE", 0, "Scheduled cancellation applied", now, authentication);
            return getSubscription(subscriptionId);
        }

        UUID planId = before.pendingPlanId() == null ? before.planId() : before.pendingPlanId();
        String billingCycle = before.pendingBillingCycle() == null ? before.billingCycle() : before.pendingBillingCycle();
        PlanResponse plan = activePlan(planId);
        validateUsageAgainstPlan(before.tenantId(), before.seatQuantity(), plan);
        Instant periodEnd = nextPeriod(now, billingCycle);
        if (before.pendingPlanId() != null) {
            // R0C-4: a scheduled plan change is applied through the canonical
            // authority. The legacy engine keeps ownership of billing_cycle,
            // periods, the renewal invoice, events and audit.
            // R0C-7: the lifecycle status change (RENEW, e.g. TRIALING -> ACTIVE)
            // flows through the canonical command authority too.
            UUID pendingVersionId = changeService.resolveActivePlanVersion(planId);
            String pendingVersionCurrency = planVersionCurrency(pendingVersionId);
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET billing_cycle = ?, pending_plan_id = NULL, "
                            + "pending_billing_cycle = NULL, trial_ends_at = NULL, "
                            + "current_period_start = ?, current_period_end = ?, updated_at = ? WHERE id = ?",
                    billingCycle, Timestamp.from(now), Timestamp.from(periodEnd), Timestamp.from(now), subscriptionId);
            canonicalTransition(subscriptionId, "RENEW", "Renewal processed", authentication);
            changeService.applyCanonicalPlanCompositionChange(subscriptionId, planId, pendingVersionId,
                    price(plan, billingCycle), pendingVersionCurrency, before.seatQuantity(),
                    "Scheduled plan change applied at renewal", before.tenantId(), null);
        } else {
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET plan_id = ?, billing_cycle = ?, pending_plan_id = NULL, "
                            + "pending_billing_cycle = NULL, trial_ends_at = NULL, "
                            + "current_period_start = ?, current_period_end = ?, updated_at = ? WHERE id = ?",
                    planId, billingCycle, Timestamp.from(now), Timestamp.from(periodEnd), Timestamp.from(now), subscriptionId);
            canonicalTransition(subscriptionId, "RENEW", "Renewal processed", authentication);
        }
        SubscriptionResponse renewed = getSubscription(subscriptionId);
        issueRecurringInvoice(renewed, plan, "Subscription renewal");
        recordEvent(subscriptionId, before.tenantId(), "SUBSCRIPTION.RENEWED", before.planId(), planId,
                "NEXT_CYCLE", 0, "Renewal processed", now, authentication);
        SubscriptionResponse after = getSubscription(subscriptionId);
        auditService.success(authentication, before.tenantId(), "SUBSCRIPTION.RENEW", "TENANT_SUBSCRIPTION",
                subscriptionId.toString(), "Renewal processed", before, after);
        return after;
    }

    /**
     * R0C-7: routes a lifecycle status transition through the canonical
     * command authority inside the caller's transaction. Canonical
     * rejections (IllegalStateException from SubscriptionLifecycle) surface
     * as 409 CONFLICT — the same contract shape as the legacy CANCELLED
     * guard, e.g. renewing a SUSPENDED subscription (RENEW-from-SUSPENDED is
     * unit-tested illegal in the canonical table).
     */
    private void canonicalTransition(
            UUID subscriptionId,
            String command,
            String reason,
            Authentication authentication
    ) {
        try {
            PrincipalIds actor = principal(authentication);
            commandService.applyCanonicalTransition(
                    subscriptionId, command, reason, actor.tenantId(), actor.userId());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    public List<InvoiceResponse> listInvoices(UUID tenantId) {
        String sql = invoiceSelect();
        if (tenantId == null) {
            return jdbcTemplate.query(sql + " ORDER BY i.created_at DESC", this::mapInvoice);
        }
        return jdbcTemplate.query(sql + " WHERE i.tenant_id = ? ORDER BY i.created_at DESC",
                this::mapInvoice, tenantId);
    }

    @Transactional
    public InvoiceResponse markInvoicePaid(
            UUID invoiceId,
            MarkInvoicePaidRequest request,
            Authentication authentication
    ) {
        InvoiceResponse before = getInvoice(invoiceId);
        if ("VOID".equals(before.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Void invoice cannot be paid");
        }
        Instant now = Instant.now();
        jdbcTemplate.update(
                "UPDATE billing_invoices SET status = 'PAID', amount_paid_minor = total_minor, paid_at = ?, "
                        + "payment_reference = ?, updated_at = ? WHERE id = ?",
                Timestamp.from(now), request.paymentReference().trim(), Timestamp.from(now), invoiceId);
        InvoiceResponse after = getInvoice(invoiceId);
        auditService.success(authentication, before.tenantId(), "INVOICE.MARK.PAID", "BILLING_INVOICE",
                invoiceId.toString(), request.reason(), before, after);
        // Billing recovery is intentionally AFTER COMMIT. Running the
        // BillingStateService inside this transaction would join the payment
        // transaction; a downstream runtime/SQL failure could mark it
        // rollback-only even if caught here and undo the successful payment.
        scheduleBillingReevaluationAfterCommit(before.tenantId());
        return after;
    }

    @Transactional(readOnly = true)
    public InvoiceResponse getInvoice(UUID invoiceId) {
        List<InvoiceResponse> rows = jdbcTemplate.query(invoiceSelect() + " WHERE i.id = ?", this::mapInvoice, invoiceId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        }
        return rows.get(0);
    }

    private PlanResponse activePlan(UUID planId) {
        PlanResponse plan = getPlan(planId);
        if (!"ACTIVE".equals(plan.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Selected plan is not active");
        }
        return plan;
    }

    private void ensureCommerciallyMutableSubscription(SubscriptionResponse subscription) {
        if (!COMMERCIAL_MUTATION_STATUSES.contains(subscription.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Plan and seat changes are not allowed in subscription state " + subscription.status());
        }
    }

    private void validateUsageAgainstPlan(UUID tenantId, int seats, PlanResponse plan) {
        if (seats > plan.maxUsers()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Seat quantity exceeds the selected plan limit");
        }
        long organizations = count(
                "SELECT COUNT(*) FROM organizations WHERE tenant_id = ? AND status <> 'ARCHIVED'",
                tenantId);
        if (organizations > plan.maxOrganizations()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Current organization count exceeds the selected plan limit");
        }
        long occupiedSeats = count(
                "SELECT COUNT(DISTINCT LOWER(email)) FROM organization_memberships "
                        + "WHERE tenant_id = ? AND status IN ('INVITED', 'ACTIVE')",
                tenantId);
        if (occupiedSeats > seats) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Seat quantity cannot be lower than current invited and active members");
        }
    }

    private void replaceEntitlements(UUID planId, List<EntitlementRequest> entitlements) {
        AdministrativeWriteContext.bind(jdbcTemplate, "saas_plan_entitlements", "DELETE");
        jdbcTemplate.update("DELETE FROM saas_plan_entitlements WHERE plan_id = ?", planId);
        if (entitlements == null) return;
        Instant now = Instant.now();
        Set<String> seen = new java.util.HashSet<>();
        for (EntitlementRequest entitlement : entitlements) {
            String featureCode = normalizeCode(entitlement.featureCode());
            if (!seen.add(featureCode)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate entitlement: " + featureCode);
            }
            AdministrativeWriteContext.bind(jdbcTemplate, "saas_plan_entitlements", "INSERT");
            jdbcTemplate.update(
                    "INSERT INTO saas_plan_entitlements "
                            + "(id, plan_id, feature_code, enabled, limit_value, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), planId, featureCode, entitlement.enabled(), entitlement.limitValue(), Timestamp.from(now), Timestamp.from(now));
        }
    }

    private PlanCore mapPlanCore(ResultSet rs, int rowNum) throws SQLException {
        return new PlanCore(
                rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("description"), rs.getString("status"), rs.getString("currency_code"),
                rs.getLong("monthly_price_minor"), rs.getLong("annual_price_minor"),
                rs.getInt("trial_days"), rs.getInt("max_users"), rs.getInt("max_organizations"),
                rs.getLong("storage_mb"), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private PlanResponse toPlanResponse(PlanCore plan) {
        List<EntitlementResponse> entitlements = jdbcTemplate.query(
                "SELECT id, feature_code, enabled, limit_value FROM saas_plan_entitlements "
                        + "WHERE plan_id = ? ORDER BY feature_code",
                this::mapEntitlement,
                plan.id());
        return new PlanResponse(plan.id(), plan.code(), plan.name(), plan.description(), plan.status(),
                plan.currencyCode(), plan.monthlyPriceMinor(), plan.annualPriceMinor(), plan.trialDays(),
                plan.maxUsers(), plan.maxOrganizations(), plan.storageMb(), entitlements,
                plan.createdAt(), plan.updatedAt());
    }

    private EntitlementResponse mapEntitlement(ResultSet rs, int rowNum) throws SQLException {
        Object limit = rs.getObject("limit_value");
        return new EntitlementResponse(
                rs.getObject("id", UUID.class), rs.getString("feature_code"), rs.getBoolean("enabled"),
                limit == null ? null : ((Number) limit).longValue());
    }

    private SubscriptionResponse mapSubscription(ResultSet rs, int rowNum) throws SQLException {
        return new SubscriptionResponse(
                rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("tenant_name"),
                rs.getObject("plan_id", UUID.class), rs.getString("plan_code"), rs.getString("plan_name"),
                rs.getObject("pending_plan_id", UUID.class), rs.getString("pending_plan_code"),
                rs.getString("status"), rs.getString("billing_cycle"), rs.getString("pending_billing_cycle"),
                rs.getInt("seat_quantity"), rs.getLong("credit_balance_minor"), rs.getString("currency_code"),
                instant(rs, "started_at"), instant(rs, "trial_ends_at"), instant(rs, "current_period_start"),
                instant(rs, "current_period_end"), rs.getBoolean("cancel_at_period_end"),
                instant(rs, "cancelled_at"), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private SubscriptionEventResponse mapSubscriptionEvent(ResultSet rs, int rowNum) throws SQLException {
        return new SubscriptionEventResponse(
                rs.getObject("id", UUID.class), rs.getObject("subscription_id", UUID.class),
                rs.getString("action"), rs.getObject("old_plan_id", UUID.class), rs.getObject("new_plan_id", UUID.class),
                rs.getString("effective_mode"), rs.getLong("adjustment_minor"), rs.getString("reason"),
                instant(rs, "effective_at"), instant(rs, "created_at"));
    }

    private InvoiceResponse mapInvoice(ResultSet rs, int rowNum) throws SQLException {
        return new InvoiceResponse(
                rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("tenant_name"),
                rs.getObject("subscription_id", UUID.class), rs.getString("invoice_number"), rs.getString("status"),
                rs.getString("currency_code"), rs.getLong("subtotal_minor"), rs.getLong("credit_applied_minor"),
                rs.getLong("tax_minor"), rs.getLong("total_minor"), rs.getLong("amount_paid_minor"),
                rs.getString("description"), instant(rs, "period_start"), instant(rs, "period_end"),
                instant(rs, "due_at"), instant(rs, "paid_at"), rs.getString("payment_reference"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    /**
     * Reconcile a change in ACTIVE BRANCH quantity against the subscription's
     * pinned PER_BRANCH price. The operating-unit mutation and this billing
     * adjustment run in the same transaction, so a billing/audit failure rolls
     * the branch change back instead of leaving an unbilled branch active.
     */
    @Transactional
    public void reconcilePerBranchQuantity(
            UUID subscriptionId,
            int previousBranchCount,
            int currentBranchCount,
            Authentication authentication
    ) {
        if (previousBranchCount < 0 || currentBranchCount < 0) {
            throw new IllegalArgumentException("branch counts must be non-negative");
        }
        if (previousBranchCount == currentBranchCount) {
            return;
        }

        SubscriptionResponse subscription = getSubscription(subscriptionId);
        ensureCommerciallyMutableSubscription(subscription);
        if ("TRIAL".equals(subscription.status()) || "TRIALING".equals(subscription.status())) {
            // Trial periods remain non-billable. Renewal/activation will price
            // the then-current branch quantity through issueRecurringInvoice.
            return;
        }

        UUID planVersionId = currentPlanVersionId(subscriptionId);
        if (planVersionId == null) {
            return; // Legacy unpinned subscriptions cannot claim PER_BRANCH authority.
        }

        String country = jdbcTemplate.queryForObject(
                "SELECT country_code FROM tenants WHERE id = ?",
                String.class,
                subscription.tenantId()
        );
        String priceCountry = country == null || country.isBlank()
                ? PriceResolver.GLOBAL
                : country.trim().toUpperCase(Locale.ROOT);
        Optional<PriceEntity> resolved = new PriceResolver(new PriceRepository(jdbcTemplate))
                .resolveForPlanVersion(
                        planVersionId,
                        priceCountry,
                        normalizeCycle(subscription.billingCycle()),
                        Instant.now()
                );
        if (resolved.isEmpty() || !"PER_BRANCH".equals(resolved.get().getPriceModel())) {
            return;
        }

        PriceEntity price = resolved.get();
        String pinnedCurrency = planVersionCurrency(planVersionId);
        if (!pinnedCurrency.equals(price.getCurrencyCode())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Effective PER_BRANCH price currency does not match pinned plan-version currency"
            );
        }

        List<PriceTier> tiers = PriceRepository.parseTiers(price.getTiersJson());
        long previousAmount = PriceCalculator.computeWithBounds(
                price.getPriceModel(), price.getBaseAmountMinor(), price.getUnitAmountMinor(),
                tiers.isEmpty() ? null : tiers, previousBranchCount, 0,
                price.getMinAmountMinor(), price.getMaxAmountMinor());
        long currentAmount = PriceCalculator.computeWithBounds(
                price.getPriceModel(), price.getBaseAmountMinor(), price.getUnitAmountMinor(),
                tiers.isEmpty() ? null : tiers, currentBranchCount, 0,
                price.getMinAmountMinor(), price.getMaxAmountMinor());

        long adjustment = prorate(
                Math.subtractExact(currentAmount, previousAmount),
                subscription.currentPeriodStart(),
                subscription.currentPeriodEnd());
        if (adjustment < 0) {
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions "
                            + "SET credit_balance_minor = credit_balance_minor + ?, updated_at = ? "
                            + "WHERE id = ?",
                    Math.abs(adjustment), Timestamp.from(Instant.now()), subscriptionId);
        } else if (adjustment > 0) {
            issueInvoice(
                    getSubscription(subscriptionId),
                    adjustment,
                    "Prorated branch quantity increase",
                    subscription.currentPeriodStart(),
                    subscription.currentPeriodEnd());
        }

        recordEvent(
                subscriptionId,
                subscription.tenantId(),
                "BRANCHES.CHANGED",
                subscription.planId(),
                subscription.planId(),
                "IMMEDIATE",
                adjustment,
                "branchQuantity=" + previousBranchCount + "->" + currentBranchCount,
                Instant.now(),
                authentication);
        auditService.success(
                authentication,
                subscription.tenantId(),
                "SUBSCRIPTION.BRANCHES.CHANGE",
                "TENANT_SUBSCRIPTION",
                subscriptionId.toString(),
                "branchQuantity=" + previousBranchCount + "->" + currentBranchCount,
                previousBranchCount,
                currentBranchCount);
    }

    private void issueRecurringInvoice(SubscriptionResponse subscription, PlanResponse plan, String description) {
        long subtotal = recurringSubtotal(subscription, plan);
        issueInvoice(subscription, subtotal, description, subscription.currentPeriodStart(), subscription.currentPeriodEnd());
    }

    /**
     * Prefer the governed price model pinned to the subscription's plan
     * version. Legacy inline plan pricing remains the backward-compatible
     * fallback. PER_BRANCH derives its quantity from ACTIVE BRANCH operating
     * units instead of incorrectly multiplying by licensed user seats.
     */
    private long recurringSubtotal(SubscriptionResponse subscription, PlanResponse plan) {
        UUID planVersionId = currentPlanVersionId(subscription.id());
        return recurringAmount(
                subscription,
                planVersionId,
                plan,
                subscription.billingCycle(),
                subscription.seatQuantity()
        );
    }

    /**
     * Resolve the immutable plan-version price model for a subscription.
     * PER_BRANCH is quantified from ACTIVE BRANCH operating units; other
     * models receive the licensed seat quantity. Legacy plan-row pricing is
     * only a compatibility fallback when no governed price exists.
     */
    private long recurringAmount(
            SubscriptionResponse subscription,
            UUID planVersionId,
            PlanResponse legacyPlan,
            String billingCycle,
            int seatQuantity
    ) {
        if (planVersionId != null) {
            String country = jdbcTemplate.queryForObject(
                    "SELECT country_code FROM tenants WHERE id = ?",
                    String.class,
                    subscription.tenantId()
            );
            String priceCountry = country == null || country.isBlank()
                    ? PriceResolver.GLOBAL
                    : country.trim().toUpperCase(Locale.ROOT);
            Optional<PriceEntity> resolved = new PriceResolver(new PriceRepository(jdbcTemplate))
                    .resolveForPlanVersion(
                            planVersionId,
                            priceCountry,
                            normalizeCycle(billingCycle),
                            Instant.now()
                    );
            if (resolved.isPresent()) {
                PriceEntity effectivePrice = resolved.get();
                String pinnedCurrency = planVersionCurrency(planVersionId);
                if (!pinnedCurrency.equals(effectivePrice.getCurrencyCode())) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Effective price currency does not match pinned plan-version currency"
                    );
                }
                int quantity = seatQuantity;
                if ("PER_BRANCH".equals(effectivePrice.getPriceModel())) {
                    // The operating-unit ledger is FORCE-RLS. Control-plane
                    // billing must establish the target tenant GUC before
                    // reading branch quantity or the query silently returns 0.
                    if (tenantRlsContext != null) {
                        tenantRlsContext.applyForCurrentTransaction(subscription.tenantId());
                    }
                    Integer branchCount = jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                              FROM subscription_operating_units sou
                              JOIN organizations o
                                ON o.tenant_id = sou.tenant_id
                               AND o.id = sou.organization_id
                             WHERE sou.subscription_id = ?
                               AND sou.tenant_id = ?
                               AND sou.status = 'ACTIVE'
                               AND o.status = 'ACTIVE'
                               AND o.unit_type = 'BRANCH'
                            """,
                            Integer.class,
                            subscription.id(),
                            subscription.tenantId()
                    );
                    quantity = branchCount == null ? 0 : branchCount;
                }
                List<PriceTier> tiers = PriceRepository.parseTiers(effectivePrice.getTiersJson());
                return PriceCalculator.computeWithBounds(
                        effectivePrice.getPriceModel(),
                        effectivePrice.getBaseAmountMinor(),
                        effectivePrice.getUnitAmountMinor(),
                        tiers.isEmpty() ? null : tiers,
                        quantity,
                        0,
                        effectivePrice.getMinAmountMinor(),
                        effectivePrice.getMaxAmountMinor()
                );
            }
        }
        return Math.multiplyExact(price(legacyPlan, billingCycle), seatQuantity);
    }

    private UUID currentPlanVersionId(UUID subscriptionId) {
        return jdbcTemplate.queryForObject(
                "SELECT plan_version_id FROM tenant_subscriptions WHERE id = ?",
                UUID.class,
                subscriptionId
        );
    }

    private String planVersionCurrency(UUID planVersionId) {
        String currency = jdbcTemplate.queryForObject(
                "SELECT currency_code FROM plan_versions WHERE id = ?",
                String.class,
                planVersionId
        );
        String normalized = normalizeCurrency(currency);
        return normalized;
    }

    private void issueInvoice(
            SubscriptionResponse subscription,
            long subtotal,
            String description,
            Instant periodStart,
            Instant periodEnd
    ) {
        if (subtotal <= 0) return;
        long credit = Math.min(subscription.creditBalanceMinor(), subtotal);
        long total = subtotal - credit;
        UUID invoiceId = UUID.randomUUID();
        String invoiceNumber = invoiceNumber();
        Instant now = Instant.now();
        jdbcTemplate.update(
                "INSERT INTO billing_invoices "
                        + "(id, tenant_id, subscription_id, invoice_number, status, currency_code, subtotal_minor, "
                        + "credit_applied_minor, tax_minor, total_minor, amount_paid_minor, description, period_start, "
                        + "period_end, due_at, paid_at, payment_reference, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'OPEN', ?, ?, ?, 0, ?, 0, ?, ?, ?, ?, NULL, NULL, ?, ?)",
                invoiceId, subscription.tenantId(), subscription.id(), invoiceNumber, subscription.currencyCode(),
                subtotal, credit, total, description, Timestamp.from(periodStart), Timestamp.from(periodEnd), Timestamp.from(now.plus(Duration.ofDays(14))), Timestamp.from(now), Timestamp.from(now));
        if (credit > 0) {
            jdbcTemplate.update(
                    "UPDATE tenant_subscriptions SET credit_balance_minor = credit_balance_minor - ?, updated_at = ? WHERE id = ?",
                    credit, Timestamp.from(now), subscription.id());
        }
        // R0C13 / G03: production Spring wiring requires this port. It joins
        // the current transaction, so any Finance/linkage failure rolls back
        // the billing invoice and related subscription credit mutation.
        // Legacy direct-instantiation constructors intentionally leave the
        // port null only to preserve historical isolated unit-test wiring.
        if (subscriptionFinancePort != null) {
            subscriptionFinancePort.ensureInvoice(subscription.tenantId(), invoiceId);
        }
        // R13-G07.0: typed/versioned billing fact for the real invoice-issuance
        // transition. Idempotent per invoice; joins the same transaction.
        if (billingOutbox != null) {
            billingOutbox.emit(
                    subscription.tenantId(),
                    BillingOutbox.TYPE_INVOICE_ISSUED,
                    invoiceId,
                    "INVOICE_ISSUED:" + invoiceId,
                    java.util.Map.of(
                            "subscriptionId", subscription.id(),
                            "invoiceNumber", invoiceNumber,
                            "totalMinor", total,
                            "creditAppliedMinor", credit,
                            "currencyCode", subscription.currencyCode()));
        }
    }

    private long proratedAdjustment(
            SubscriptionResponse subscription,
            PlanResponse oldPlan,
            PlanResponse newPlan,
            UUID targetPlanVersionId,
            String newCycle
    ) {
        UUID currentVersionId = currentPlanVersionId(subscription.id());
        long oldAmount = recurringAmount(
                subscription, currentVersionId, oldPlan,
                subscription.billingCycle(), subscription.seatQuantity());
        long newAmount = recurringAmount(
                subscription, targetPlanVersionId, newPlan,
                newCycle, subscription.seatQuantity());
        return prorate(newAmount - oldAmount, subscription.currentPeriodStart(), subscription.currentPeriodEnd());
    }

    private long prorate(long fullPeriodDelta, Instant periodStart, Instant periodEnd) {
        Instant now = Instant.now();
        long totalSeconds = Math.max(1, Duration.between(periodStart, periodEnd).getSeconds());
        long remainingSeconds = Math.max(0, Duration.between(now, periodEnd).getSeconds());
        return BigDecimal.valueOf(fullPeriodDelta)
                .multiply(BigDecimal.valueOf(remainingSeconds))
                .divide(BigDecimal.valueOf(totalSeconds), 0, RoundingMode.HALF_UP)
                .longValue();
    }

    private long price(PlanResponse plan, String billingCycle) {
        return "ANNUAL".equals(normalizeCycle(billingCycle)) ? plan.annualPriceMinor() : plan.monthlyPriceMinor();
    }

    private Instant nextPeriod(Instant start, String billingCycle) {
        ZonedDateTime value = ZonedDateTime.ofInstant(start, ZoneOffset.UTC);
        return ("ANNUAL".equals(normalizeCycle(billingCycle)) ? value.plusYears(1) : value.plusMonths(1)).toInstant();
    }

    private void recordEvent(
            UUID subscriptionId,
            UUID tenantId,
            String action,
            UUID oldPlanId,
            UUID newPlanId,
            String effectiveMode,
            long adjustment,
            String reason,
            Instant effectiveAt,
            Authentication authentication
    ) {
        PrincipalIds principal = principal(authentication);
        jdbcTemplate.update(
                "INSERT INTO subscription_change_events "
                        + "(id, subscription_id, tenant_id, action, old_plan_id, new_plan_id, effective_mode, "
                        + "adjustment_minor, reason, actor_tenant_id, actor_user_id, effective_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), subscriptionId, tenantId, action, oldPlanId, newPlanId, effectiveMode,
                adjustment, blankToNull(reason), principal.tenantId(), principal.userId(), Timestamp.from(effectiveAt), Timestamp.from(Instant.now()));
    }

    private void ensureTenant(UUID tenantId) {
        if (count("SELECT COUNT(*) FROM tenants WHERE id = ?", tenantId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found");
        }
    }

    private String subscriptionSelect() {
        return "SELECT s.id, s.tenant_id, t.name AS tenant_name, s.plan_id, p.code AS plan_code, p.name AS plan_name, "
                + "s.pending_plan_id, pp.code AS pending_plan_code, s.status, s.billing_cycle, s.pending_billing_cycle, "
                + "s.seat_quantity, s.credit_balance_minor, COALESCE(pv.currency_code, p.currency_code) AS currency_code, "
                + "s.started_at, s.trial_ends_at, s.current_period_start, s.current_period_end, "
                + "s.cancel_at_period_end, s.cancelled_at, s.created_at, s.updated_at FROM tenant_subscriptions s "
                + "JOIN tenants t ON t.id = s.tenant_id JOIN saas_plans p ON p.id = s.plan_id "
                + "LEFT JOIN plan_versions pv ON pv.id = s.plan_version_id "
                + "LEFT JOIN saas_plans pp ON pp.id = s.pending_plan_id";
    }

    private String invoiceSelect() {
        return "SELECT i.id, i.tenant_id, t.name AS tenant_name, i.subscription_id, i.invoice_number, i.status, "
                + "i.currency_code, i.subtotal_minor, i.credit_applied_minor, i.tax_minor, i.total_minor, "
                + "i.amount_paid_minor, i.description, i.period_start, i.period_end, i.due_at, i.paid_at, "
                + "i.payment_reference, i.created_at, i.updated_at FROM billing_invoices i "
                + "JOIN tenants t ON t.id = i.tenant_id";
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private long scalarLong(String sql, Object... args) {
        return count(sql, args);
    }

    private String invoiceNumber() {
        return "INV-" + INVOICE_DAY.format(Instant.now()) + "-"
                + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeCode(String value) {
        String normalized = normalize(value);
        if (normalized.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Code is required");
        }
        return normalized;
    }

    private static String normalizeCurrency(String value) {
        String normalized = normalize(value);
        if (!normalized.matches("^[A-Z]{3}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid currency code");
        }
        return normalized;
    }

    private static String normalizeCycle(String value) {
        String normalized = normalize(value);
        if (!BILLING_CYCLES.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported billing cycle");
        }
        return normalized;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) return null;
        if (value instanceof Instant instant) return instant;
        if (value instanceof OffsetDateTime offsetDateTime) return offsetDateTime.toInstant();
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        throw new SQLException("Unsupported timestamp type for " + column);
    }

    @SuppressWarnings("unchecked")
    private static PrincipalIds principal(Authentication authentication) {
        if (authentication == null || !(authentication.getDetails() instanceof Map<?, ?> details)) {
            return new PrincipalIds(null, null);
        }
        return new PrincipalIds(uuid(details.get("tenant_id")), uuid(details.get("user_id")));
    }

    private static UUID uuid(Object value) {
        if (value == null) return null;
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private record PrincipalIds(UUID tenantId, UUID userId) {
    }

    private record PlanCore(
            UUID id,
            String code,
            String name,
            String description,
            String status,
            String currencyCode,
            long monthlyPriceMinor,
            long annualPriceMinor,
            int trialDays,
            int maxUsers,
            int maxOrganizations,
            long storageMb,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}