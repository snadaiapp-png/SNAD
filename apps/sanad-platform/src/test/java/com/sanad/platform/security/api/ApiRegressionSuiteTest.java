package com.sanad.platform.security.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sanad.platform.access.capability.AccessCapability;
import com.sanad.platform.access.capability.AccessCapabilityRepository;
import com.sanad.platform.access.grant.UserRoleGrant;
import com.sanad.platform.access.grant.UserRoleGrantRepository;
import com.sanad.platform.access.role.Role;
import com.sanad.platform.access.role.RoleCapability;
import com.sanad.platform.access.role.RoleCapabilityRepository;
import com.sanad.platform.access.role.RoleRepository;
import com.sanad.platform.organization.domain.Organization;
import com.sanad.platform.organization.domain.OrganizationStatus;
import com.sanad.platform.organization.membership.domain.MembershipStatus;
import com.sanad.platform.organization.membership.domain.OrganizationMembership;
import com.sanad.platform.organization.membership.repository.OrganizationMembershipRepository;
import com.sanad.platform.organization.repository.OrganizationRepository;
import com.sanad.platform.security.dto.AuthResponse;
import com.sanad.platform.security.dto.ChangeCredentialRequest;
import com.sanad.platform.security.dto.LoginRequest;
import com.sanad.platform.security.domain.RefreshTokenRepository;
import com.sanad.platform.security.rls.TenantRlsPreAuthScope;
import com.sanad.platform.tenant.domain.Tenant;
import com.sanad.platform.tenant.domain.TenantStatus;
import com.sanad.platform.tenant.repository.TenantRepository;
import com.sanad.platform.user.domain.User;
import com.sanad.platform.user.domain.UserStatus;
import com.sanad.platform.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * DEFECT-010: API Regression Suite — Auth, Organizations, Users, Memberships
 *
 * <p>Comprehensive regression tests covering the full authentication lifecycle,
 * organization access, user management, and membership operations.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class ApiRegressionSuiteTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMembershipRepository membershipRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleGrantRepository userRoleGrantRepository;
    @Autowired private AccessCapabilityRepository accessCapabilityRepository;
    @Autowired private RoleCapabilityRepository roleCapabilityRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID tenantId;
    private UUID orgId;
    private String testEmail;
    private String testPassword;
    private UUID userId;

    /**
     * Canonical login-eligibility fixture: authentication gates require an
     * ACTIVE tenant with exactly one login-eligible effective subscription.
     */
    private void seedLoginEligibleSubscription(UUID tenantId) {
        UUID planId = UUID.randomUUID();
        jdbc.update("""
                        INSERT INTO saas_plans (id, code, name, status, currency_code,
                                                monthly_price_minor, annual_price_minor, trial_days,
                                                max_users, max_organizations, storage_mb, created_at, updated_at)
                        VALUES (?, ?, 'Auth Test Plan', 'ACTIVE', 'SAR', 1000, 10000, 0, 10, 5, 1024, NOW(), NOW())
                        """,
                planId, "login-" + tenantId.toString().substring(0, 8));
        jdbc.update("""
                        INSERT INTO tenant_subscriptions (id, tenant_id, plan_id, status,
                                                          billing_cycle, seat_quantity, credit_balance_minor,
                                                          started_at, current_period_start, current_period_end,
                                                          cancel_at_period_end, billing_state, created_at, updated_at)
                        VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 1, 0,
                                NOW(), NOW(), NOW() + INTERVAL '30 days', false, 'CURRENT', NOW(), NOW())
                        """,
                UUID.randomUUID(), tenantId, planId);
    }

    @BeforeEach
    void setUp() {
        // Tenant itself is platform-scoped control-plane data: creation is a
        // pre-authentication bootstrap, so the save is explicitly classified
        // via TenantRlsPreAuthScope (V20261124_1/_2 signed-binding contract).
        // The scope is kept tight — only the tenant row INSERT runs inside it.
        Tenant[] tenantBox = new Tenant[1];
        TenantRlsPreAuthScope.run(() -> tenantBox[0] = tenantRepository.save(new Tenant(
                "Regression Test Tenant",
                "regression-" + UUID.randomUUID(),
                TenantStatus.ACTIVE)));
        Tenant tenant = tenantBox[0];
        tenantId = tenant.getId();

        testEmail = "regression-" + UUID.randomUUID() + "@example.com";
        testPassword = UUID.randomUUID().toString();

        // All tenant-scoped fixture writes share one transaction/connection. SET LOCAL
        // (via set_config(..., true)) therefore applies to the same connection used by
        // the repositories and JDBC inserts, satisfying FORCE ROW LEVEL SECURITY.
        TransactionTemplate tenantTransaction = new TransactionTemplate(transactionManager);
        tenantTransaction.executeWithoutResult(status -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);

            User user = new User(tenantId, testEmail, "Regression User", UserStatus.ACTIVE);
            user.setPasswordHash(passwordEncoder.encode(testPassword));
            userId = userRepository.save(user).getId();

            // Canonical login-eligibility gate (fail-closed): seed the exactly-one
            // effective subscription the authentication flow requires.
            seedLoginEligibleSubscription(tenantId);

            Organization org = organizationRepository.save(new Organization(
                    tenant, "Regression Org", "Test organization", OrganizationStatus.ACTIVE));
            orgId = org.getId();

            OrganizationMembership membership = new OrganizationMembership(
                    tenantId, orgId, testEmail, "Regression User", MembershipStatus.ACTIVE);
            membership.setUserId(userId);
            membershipRepository.save(membership);

            // Grant ADMIN role with all capabilities for regression testing.
            Role adminRole = roleRepository.findByTenantIdAndCode(tenantId, "ADMIN")
                    .orElseGet(() -> roleRepository.save(new Role(
                            tenantId, "ADMIN", "Administrator", "Full access")));
            // Add all active capabilities to the admin role.
            for (AccessCapability cap : accessCapabilityRepository.findAll()) {
                if (!roleCapabilityRepository.existsByTenantIdAndRoleIdAndCapabilityId(
                        tenantId, adminRole.getId(), cap.getId())) {
                    roleCapabilityRepository.save(new RoleCapability(
                            tenantId, adminRole.getId(), cap.getId()));
                }
            }
            UserRoleGrant grant = new UserRoleGrant(tenantId, userId, adminRole.getId(), null);
            userRoleGrantRepository.save(grant);
        });
    }

    // ================================================================
    // Auth Regression
    // ================================================================

    @Nested
    @DisplayName("Auth: Login/Logout/Me/Refresh regression")
    class AuthRegression {

        @Test
        @DisplayName("Full login → me → logout → me(401) cycle")
        void fullAuthCycle() throws Exception {
            String accessToken = loginAndGetToken();

            // /me works
            mockMvc.perform(get("/api/v1/auth/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value(testEmail));

            // Logout
            mockMvc.perform(post("/api/v1/auth/logout")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // /me after logout = 401 (DEFECT-001)
            mockMvc.perform(get("/api/v1/auth/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Change credential revokes all tokens")
        void changeCredentialRevokesTokens() throws Exception {
            String accessToken = loginAndGetToken();
            String newPassword = UUID.randomUUID().toString();

            ChangeCredentialRequest changeRequest = new ChangeCredentialRequest();
            changeRequest.setCurrentCredential(testPassword);
            changeRequest.setNewCredential(newPassword);

            mockMvc.perform(post("/api/v1/auth/change-credential")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(changeRequest)))
                    .andExpect(status().isNoContent());

            // Old token revoked
            mockMvc.perform(get("/api/v1/auth/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isUnauthorized());

            // Login with new password works
            LoginRequest newLogin = new LoginRequest(testEmail, newPassword);
            newLogin.setTenantId(tenantId);
            MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(newLogin)))
                    .andExpect(status().isOk())
                    .andReturn();

            String newToken = objectMapper.readValue(
                    result.getResponse().getContentAsString(), AuthResponse.class).getAccessToken();
            mockMvc.perform(get("/api/v1/auth/me")
                            .header("Authorization", "Bearer " + newToken))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("Invalid credentials return 401")
        void invalidCredentials() throws Exception {
            LoginRequest request = new LoginRequest(testEmail, "WrongPassword");
            request.setTenantId(tenantId);
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("No auth header returns 401")
        void noAuthHeader() throws Exception {
            mockMvc.perform(get("/api/v1/auth/me"))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ================================================================
    // Organization Regression
    // ================================================================

    @Nested
    @DisplayName("Organizations: Access regression")
    class OrganizationRegression {

        @Test
        @DisplayName("Authenticated user can list organizations")
        void listOrganizations() throws Exception {
            String accessToken = loginAndGetToken();

            mockMvc.perform(get("/api/v1/organizations")
                            .param("tenantId", tenantId.toString())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("Tenant mismatch returns 403")
        void tenantMismatch() throws Exception {
            String accessToken = loginAndGetToken();

            mockMvc.perform(get("/api/v1/organizations")
                            .param("tenantId", UUID.randomUUID().toString())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isForbidden());
        }
    }

    // ================================================================
    // Membership Regression
    // ================================================================

    @Nested
    @DisplayName("Memberships: Access regression")
    class MembershipRegression {

        @Test
        @DisplayName("Authenticated user can list memberships")
        void listMemberships() throws Exception {
            String accessToken = loginAndGetToken();

            mockMvc.perform(get("/api/v1/organizations/" + orgId + "/memberships")
                            .param("tenantId", tenantId.toString())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("User memberships endpoint works")
        void userMemberships() throws Exception {
            String accessToken = loginAndGetToken();

            mockMvc.perform(get("/api/v1/users/" + userId + "/memberships")
                            .param("tenantId", tenantId.toString())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());
        }
    }

    // ================================================================
    // Session Version Regression (DEFECT-001)
    // ================================================================

    @Nested
    @DisplayName("Session Version: Token revocation regression")
    class SessionVersionRegression {

        @Test
        @DisplayName("Session version increments on each logout")
        void sessionVersionIncrements() throws Exception {
            long initialVersion = readSessionVersionAsTenant();

            String token = loginAndGetToken();
            mockMvc.perform(post("/api/v1/auth/logout")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            assertThat(readSessionVersionAsTenant()).isEqualTo(initialVersion + 1);
        }
    }

    // ================================================================
    // Helpers
    // ================================================================

    /**
     * Direct reads of public.users are tenant-scoped under FORCE ROW LEVEL
     * SECURITY (V20261011_3): with no app.tenant_id GUC the users_tenant_isolation
     * policy returns no rows (fail closed), which is why the unscoped pre-login
     * read in sessionVersionIncrements threw NoSuchElementException. Bind the
     * tenant GUC on the same transaction-bound connection — the identical
     * contract the seed block above and the production SessionVersionCache
     * use. Test-only helper: orElseThrow strictness and every assertion are
     * unchanged.
     */
    private long readSessionVersionAsTenant() {
        Long version = new TransactionTemplate(transactionManager).execute(status -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);
            return userRepository.findByTenantIdAndId(tenantId, userId)
                    .orElseThrow()
                    .getSessionVersion();
        });
        return version == null ? 0L : version;
    }

    private String loginAndGetToken() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readValue(
                result.getResponse().getContentAsString(), AuthResponse.class).getAccessToken();
    }
}
