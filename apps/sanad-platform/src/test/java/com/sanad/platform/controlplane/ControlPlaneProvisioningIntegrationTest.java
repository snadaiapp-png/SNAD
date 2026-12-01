package com.sanad.platform.controlplane;

import com.sanad.platform.admin.api.AdminDtos.CreateTenantRequest;
import com.sanad.platform.admin.api.AdminDtos.TenantResponse;
import com.sanad.platform.admin.service.AdminPlatformService;
import com.sanad.platform.crm.test.RlsTestSupport;
import com.sanad.platform.security.SecurityPermitAllTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(SecurityPermitAllTestConfig.class)
@ActiveProfiles("local")
@Transactional
class ControlPlaneProvisioningIntegrationTest {

    @Autowired private AdminPlatformService platformService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void createsTenantOrganizationAdministratorRoleCapabilitiesSubscriptionAndAuditInOneTransaction() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        CreateTenantRequest request = new CreateTenantRequest(
                "منشأة اختبار " + suffix,
                "Test Legal Entity " + suffix,
                "tenant-" + suffix,
                "billing-" + suffix + "@example.test",
                "admin-" + suffix + "@example.test",
                "مسؤول الاختبار",
                "SA",
                "ar-SA",
                "Asia/Riyadh",
                "SAR",
                14,
                "STARTER",
                null,
                "MONTHLY",
                1,
                true
        );

        UsernamePasswordAuthenticationToken authentication =
                UsernamePasswordAuthenticationToken.authenticated("operator", "n/a", List.of());
        UUID operatorTenantId = UUID.randomUUID();
        UUID operatorUserId = UUID.randomUUID();
        authentication.setDetails(Map.of(
                "tenant_id", operatorTenantId.toString(),
                "user_id", operatorUserId.toString()
        ));

        // Establish the environment the production caller provides: tenant
        // provisioning runs under an authenticated control-plane operator
        // request — the JWT filter places the operator identity into the
        // SecurityContextHolder and TenantRlsConnectionHandler binds the
        // HMAC-signed tenant context from it at the first in-transaction
        // statement (ensureSubdomainAvailable's tenants lookup). The service's
        // documented trusted re-scope then moves the transaction onto the
        // freshly provisioned tenant, under which the verification reads below
        // run. Fixture-only identity, cleared in finally; no RLS bypass.
        RlsTestSupport.setSecurityContext(operatorTenantId, operatorUserId);

        try {
            TenantResponse tenant = platformService.createTenant(request, authentication);

            // Operational tenant state is deliberately distinct from the commercial
            // subscription lifecycle. A trial subscription does not turn the tenant
            // account row itself into the subscription state machine.
            assertThat(tenant.status()).isEqualTo("ACTIVE");
            assertThat(tenant.trialEndsAt()).isNotNull();
            assertThat(count("organizations", tenant.id())).isEqualTo(1);
            assertThat(count("users", tenant.id())).isEqualTo(1);
            // Tenant provisioning creates 1 administrator role + 9 canonical SNAD
            // role templates (CRM_SALES, HR_MANAGER, ERP_PURCHASER, ERP_APPROVER,
            // FINANCE_USER, FINANCE_APPROVER, STORE_MANAGER, WORKFLOW_APPROVER,
            // EXECUTIVE_VIEWER) plus the canonical protected TENANT_ADMIN template
            // (V20261001_9 lifecycle-gap closure) via RoleTemplateProvisioner —
            // 11 roles total.
            assertThat(count("roles", tenant.id())).isEqualTo(11);
            assertThat(count("organization_memberships", tenant.id())).isEqualTo(1);
            assertThat(count("user_role_assignments", tenant.id())).isEqualTo(1);

            Long roleCapabilityCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM role_capabilities WHERE tenant_id = ?",
                    Long.class,
                    tenant.id()
            );
            assertThat(roleCapabilityCount).isNotNull().isGreaterThan(0);

            Long effectiveSubscriptionCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM tenant_subscriptions WHERE tenant_id = ? "
                            + "AND status NOT IN ('CANCELLED','EXPIRED','TERMINATED')",
                    Long.class,
                    tenant.id());
            assertThat(effectiveSubscriptionCount).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT status FROM tenant_subscriptions WHERE tenant_id = ?",
                    String.class,
                    tenant.id())).isEqualTo("TRIALING");

            Long auditCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM platform_audit_logs WHERE target_tenant_id = ? AND action = 'TENANT.PROVISION'",
                    Long.class,
                    tenant.id()
            );
            assertThat(auditCount).isEqualTo(1);
        } finally {
            RlsTestSupport.clearSecurityContext();
        }
    }

    private long count(String tableName, UUID tenantId) {
        if (!List.of(
                "organizations", "users", "roles", "organization_memberships", "user_role_assignments")
                .contains(tableName)) {
            throw new IllegalArgumentException("Unsupported table");
        }
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + tableName + " WHERE tenant_id = ?",
                Long.class,
                tenantId
        );
        return value == null ? 0 : value;
    }
}
