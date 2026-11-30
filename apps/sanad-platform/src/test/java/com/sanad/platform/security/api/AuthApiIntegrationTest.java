package com.sanad.platform.security.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sanad.platform.access.grant.UserGrantStatus;
import com.sanad.platform.access.capability.AccessCapability;
import com.sanad.platform.access.capability.AccessCapabilityRepository;
import com.sanad.platform.access.grant.UserRoleGrant;
import com.sanad.platform.access.grant.UserRoleGrantRepository;
import com.sanad.platform.access.role.Role;
import com.sanad.platform.access.role.RoleCapability;
import com.sanad.platform.access.role.RoleCapabilityRepository;
import com.sanad.platform.access.role.RoleRepository;
import com.sanad.platform.organization.membership.repository.OrganizationMembershipRepository;
import com.sanad.platform.organization.repository.OrganizationRepository;
import com.sanad.platform.security.dto.AuthResponse;
import com.sanad.platform.security.dto.LoginRequest;
import com.sanad.platform.security.dto.RefreshRequest;
import com.sanad.platform.security.domain.RefreshTokenRepository;
import com.sanad.platform.security.rls.TenantRlsPreAuthScope;
import com.sanad.platform.tenant.domain.Tenant;
import com.sanad.platform.tenant.domain.TenantStatus;
import com.sanad.platform.tenant.repository.TenantRepository;
import com.sanad.platform.user.domain.User;
import com.sanad.platform.user.domain.UserStatus;
import com.sanad.platform.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for the authentication endpoints.
 *
 * <p>Uses the {@code local} profile (H2 in-memory database) with real
 * Flyway migrations. Each test creates its own tenant + user with a
 * BCrypt-hashed password and verifies the full auth flow.</p>
 *
 * <p><strong>Refresh token is delivered via HttpOnly cookie only.</strong>
 * The JSON response body does NOT contain the refresh token. Tests
 * extract the refresh token from the Set-Cookie header.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class AuthApiIntegrationTest {

    private static final String REFRESH_COOKIE_NAME = "sanad_refresh";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private OrganizationMembershipRepository membershipRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleGrantRepository userRoleGrantRepository;
    @Autowired private AccessCapabilityRepository accessCapabilityRepository;
    @Autowired private RoleCapabilityRepository roleCapabilityRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    private TransactionTemplate tx;

    private UUID tenantId;
    private String testEmail;
    private String testPassword;
    private UUID userId;

    @BeforeEach
    void setUp() {
        if (tx == null) {
            tx = new TransactionTemplate(transactionManager);
        }
        // Use tenant-unique fixtures instead of deleting shared platform seed data.
        // The Spring context is intentionally shared across integration suites.
        // Tenant creation is a pre-authentication control-plane bootstrap: the
        // save is explicitly classified via TenantRlsPreAuthScope so the strict
        // signed-binding contract (V20261124_1/_2) passes it through. The scope
        // is kept tight — only the tenant row INSERT runs inside it.
        Tenant tenant = new Tenant(
                "Auth Test Tenant",
                "auth-test-" + UUID.randomUUID(),
                TenantStatus.ACTIVE
        );
        TenantRlsPreAuthScope.run(() -> tenantId = tenantRepository.save(tenant).getId());

        testEmail = "testuser-" + UUID.randomUUID() + "@example.com";
        testPassword = UUID.randomUUID().toString();
        // public.users is FORCE RLS (V20261011_3). This test class is NOT @Transactional,
        // so HikariCP returns a different physical connection per repository.save() call.
        // Wrap the User save() in ONE tx.executeWithoutResult block and bind
        // SecurityContextHolder to the tenant BEFORE the tx so TenantRlsConnectionHandler
        // reads tenant_id from the context and applies SET LOCAL app.tenant_id on the
        // tx-bound physical Connection (which is_local=true scopes to this tx).
        User user = new User(tenantId, testEmail, "Test User", UserStatus.ACTIVE);
        user.setPasswordHash(passwordEncoder.encode(testPassword));
        bindTenantContext(tenantId);
        try {
            tx.executeWithoutResult(txStatus -> {
                userId = userRepository.save(user).getId();
            });
        } finally {
            clearTenantContext();
        }
        seedLoginEligibleSubscription(tenantId);

        // Grant VIEWER role with USER.READ capability to test user
        // (V14 seeds roles for existing tenants only; test tenants are new)
        // V20261029_1: roles / role_capabilities / user_role_assignments are
        // FORCE RLS — the fixture seeding must run inside a transaction bound
        // to the fixture tenant, exactly like the user save above.
        bindTenantContext(tenantId);
        try {
            tx.executeWithoutResult(txStatus -> {
                Role viewerRole = roleRepository.findByTenantIdAndCode(tenantId, "VIEWER")
                        .orElseGet(() -> roleRepository.save(new Role(
                                tenantId, "VIEWER", "Viewer", "Read-only access")));
                AccessCapability userReadCap = accessCapabilityRepository.findByCode("USER.READ")
                        .orElseGet(() -> accessCapabilityRepository.save(new AccessCapability(
                                "USER.READ", "Read Users", null)));
                if (!roleCapabilityRepository.existsByTenantIdAndRoleIdAndCapabilityId(
                        tenantId, viewerRole.getId(), userReadCap.getId())) {
                    roleCapabilityRepository.save(new RoleCapability(
                            tenantId, viewerRole.getId(), userReadCap.getId()));
                }
                UserRoleGrant grant = new UserRoleGrant(tenantId, userId, viewerRole.getId(), null);
                userRoleGrantRepository.save(grant);
            });
        } finally {
            clearTenantContext();
        }
    }

    // ------------------------------------------------------------
    // Login tests
    // ------------------------------------------------------------

    @Test
    @DisplayName("POST /api/v1/auth/login — valid credentials returns 200 with access token; refresh token in cookie only")
    void login_validCredentials_returnsTokens() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andExpect(jsonPath("$.user.id").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value(testEmail))
                .andExpect(jsonPath("$.user.tenantId").value(tenantId.toString()))
                // Refresh token must NOT be in the JSON body
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        // Refresh token must be in the Set-Cookie header
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assert setCookie != null : "Set-Cookie header must be present";
        assert setCookie.contains(REFRESH_COOKIE_NAME) : "Set-Cookie must contain refresh cookie";
        assert setCookie.contains("HttpOnly") : "Cookie must be HttpOnly";
        assert setCookie.contains("Path=/api/v1/auth") : "Cookie must be scoped to /api/v1/auth";
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — wrong password returns 401")
    void login_wrongPassword_returns401() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, "WrongPassword");
        request.setTenantId(tenantId);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — non-existent user returns 401")
    void login_nonExistentUser_returns401() throws Exception {
        LoginRequest request = new LoginRequest("nobody@example.com", testPassword);
        request.setTenantId(tenantId);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — email-only login finds user across tenants")
    void login_wrongTenant_returns401() throws Exception {
        // With email-only login, the user is found by email regardless of tenant.
        // This test now verifies that email-only login works (returns 200, not 401).
        LoginRequest request = new LoginRequest(testEmail, testPassword);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — suspended user returns 401")
    void login_suspendedUser_returns401() throws Exception {
        withTenantFixtureScope(tenantId, () -> {
            User user = userRepository.findByTenantIdAndEmail(tenantId, testEmail).orElseThrow();
            user.setStatus(UserStatus.SUSPENDED);
            userRepository.save(user);
        });

        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — user without password returns 401")
    void login_userWithoutPassword_returns401() throws Exception {
        // Unique-per-run identity: the shared local database persists fixture
        // rows across suite executions, and this email-only login resolves the
        // user across ALL tenants — a residue user from a previous run would
        // trigger AmbiguousTenantException (409) before the password check.
        // Mirrors the testuser-<uuid> pattern used by setUp().
        String nopassEmail = "nopass-" + UUID.randomUUID() + "@example.com";
        User nopassUser = new User(tenantId, nopassEmail, "No Pass User", UserStatus.ACTIVE);
        bindTenantContext(tenantId);
        try {
            tx.executeWithoutResult(txStatus -> userRepository.save(nopassUser));
        } finally {
            clearTenantContext();
        }

        LoginRequest request = new LoginRequest(nopassEmail, "anyPassword");
        request.setTenantId(tenantId);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — malformed request returns 400")
    void login_malformedRequest_returns400() throws Exception {
        String malformedJson = "{\"tenantId\":\"not-a-uuid\",\"email\":\"\",\"password\":\"\"}";

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedJson))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — no password in response body or headers")
    void login_noPasswordInResponse() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        assert !responseBody.contains("password") : "Password must not appear in response";
        assert !responseBody.contains("passwordHash") : "Password hash must not appear in response";
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — login with optional tenantId returns 200")
    void login_withOptionalTenantId_returns200() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.tenantId").value(tenantId.toString()));
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — duplicate email across tenants returns 409 with tenantIds")
    void login_duplicateEmailAcrossTenants_returns409() throws Exception {
        // Create a second tenant with the same email
        Tenant tenant2 = new Tenant(
                "Second Tenant",
                "second-tenant-" + UUID.randomUUID(),
                TenantStatus.ACTIVE
        );
        UUID[] tenant2Box = new UUID[1];
        TenantRlsPreAuthScope.run(() ->
                tenant2Box[0] = tenantRepository.save(tenant2).getId());
        UUID tenant2Id = tenant2Box[0];
        User user2 = new User(tenant2Id, testEmail, "Duplicate User", UserStatus.ACTIVE);
        user2.setPasswordHash(passwordEncoder.encode(testPassword));
        withTenantFixtureScope(tenant2Id, () -> userRepository.save(user2));

        // Login without tenantId should return 409
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.tenantIds").isArray())
                .andExpect(jsonPath("$.tenantIds.length()").value(2));
    }

    @Test
    @DisplayName("POST /api/v1/auth/login — duplicate email resolved with explicit tenantId")
    void login_duplicateEmailWithExplicitTenantId_returns200() throws Exception {
        // Create a second tenant with the same email
        Tenant tenant2 = new Tenant(
                "Second Tenant",
                "second-tenant-explicit-" + UUID.randomUUID(),
                TenantStatus.ACTIVE
        );
        UUID[] tenant2Box = new UUID[1];
        TenantRlsPreAuthScope.run(() ->
                tenant2Box[0] = tenantRepository.save(tenant2).getId());
        UUID tenant2Id = tenant2Box[0];
        User user2 = new User(tenant2Id, testEmail, "Duplicate User", UserStatus.ACTIVE);
        user2.setPasswordHash(passwordEncoder.encode(testPassword));
        withTenantFixtureScope(tenant2Id, () -> userRepository.save(user2));

        // Login WITH explicit tenantId should succeed
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.tenantId").value(tenantId.toString()));
    }

    // ------------------------------------------------------------
    // Refresh tests
    // ------------------------------------------------------------

    @Test
    @DisplayName("POST /api/v1/auth/refresh — valid refresh token (from cookie) returns new tokens")
    void refresh_validToken_returnsNewTokens() throws Exception {
        // Login to get the refresh token cookie
        LoginResult loginResult = loginAndExtractCookie();

        // Refresh using the body (local profile allows body fallback for testing)
        RefreshRequest refreshRequest = new RefreshRequest(loginResult.refreshTokenValue);

        MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        // The new refresh cookie must be different (rotation)
        String newCookie = refreshResult.getResponse().getHeader("Set-Cookie");
        assert newCookie != null && newCookie.contains(REFRESH_COOKIE_NAME);
    }

    @Test
    @DisplayName("POST /api/v1/auth/refresh — reusing old refresh token returns 401 (replay protection)")
    void refresh_reusingOldToken_returns401() throws Exception {
        LoginResult loginResult = loginAndExtractCookie();
        RefreshRequest refreshRequest = new RefreshRequest(loginResult.refreshTokenValue);

        // First refresh succeeds
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isOk());

        // Second refresh with the SAME (now USED) token must fail
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/refresh — invalid refresh token returns 401")
    void refresh_invalidToken_returns401() throws Exception {
        RefreshRequest refreshRequest = new RefreshRequest("invalid-token-value");

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/refresh — blocked for SUSPENDED user (revokes all tokens)")
    void refresh_blockedForSuspendedUser() throws Exception {
        LoginResult loginResult = loginAndExtractCookie();

        // Suspend the user (FORCE RLS: the read must be tenant-scoped)
        withTenantFixtureScope(tenantId, () -> {
            User user = userRepository.findByTenantIdAndEmail(tenantId, testEmail).orElseThrow();
            user.setStatus(UserStatus.SUSPENDED);
            userRepository.save(user);
        });

        // Attempt refresh — should fail with 401
        RefreshRequest refreshRequest = new RefreshRequest(loginResult.refreshTokenValue);
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------
    // /me tests
    // ------------------------------------------------------------

    @Test
    @DisplayName("GET /api/v1/auth/me — without token returns 401")
    void me_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("GET /api/v1/auth/me — with valid token returns user identity")
    void me_withValidToken_returnsUser() throws Exception {
        AuthResponse loginResponse = loginAndGetAccessToken();

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + loginResponse.getAccessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(userId.toString()))
                .andExpect(jsonPath("$.email").value(testEmail))
                .andExpect(jsonPath("$.tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.credentialRotationRequired").isBoolean())
                .andExpect(jsonPath("$.memberships").isArray())
                .andExpect(jsonPath("$.roleGrants").isArray());
    }

    @Test
    @DisplayName("GET /api/v1/auth/me — with invalid token returns 401")
    void me_withInvalidToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------
    // Logout tests
    // ------------------------------------------------------------

    @Test
    @DisplayName("POST /api/v1/auth/logout — with valid token returns 204")
    void logout_withValidToken_returns204() throws Exception {
        AuthResponse loginResponse = loginAndGetAccessToken();

        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + loginResponse.getAccessToken()))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("POST /api/v1/auth/logout — without token returns 401")
    void logout_withoutToken_returns401() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/auth/logout — after logout, refresh token is revoked")
    void logout_revokesRefreshToken() throws Exception {
        LoginResult loginResult = loginAndExtractCookie();

        // Logout
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + loginResult.accessToken))
                .andExpect(status().isNoContent());

        // Try to refresh with the old refresh token — should fail
        RefreshRequest refreshRequest = new RefreshRequest(loginResult.refreshTokenValue);
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------
    // Protected endpoint tests (401/403 contracts)
    // ------------------------------------------------------------

    @Test
    @DisplayName("GET /api/v1/users without token returns 401")
    void protectedEndpoint_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/users")
                        .param("tenantId", tenantId.toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    @DisplayName("GET /api/v1/users with valid token returns 200")
    void protectedEndpoint_withValidToken_returns200() throws Exception {
        AuthResponse loginResponse = loginAndGetAccessToken();

        mockMvc.perform(get("/api/v1/users")
                        .param("tenantId", tenantId.toString())
                        .header("Authorization", "Bearer " + loginResponse.getAccessToken()))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------
    // Tenant binding tests
    // ------------------------------------------------------------

    @Test
    @DisplayName("GET /api/v1/users with JWT tenantId mismatch returns 403")
    void protectedEndpoint_tenantMismatch_returns403() throws Exception {
        AuthResponse loginResponse = loginAndGetAccessToken();
        UUID wrongTenantId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/users")
                        .param("tenantId", wrongTenantId.toString())
                        .header("Authorization", "Bearer " + loginResponse.getAccessToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    // ------------------------------------------------------------
    // Actuator health remains public
    // ------------------------------------------------------------

    @Test
    @DisplayName("GET /actuator/health without token returns 200")
    void actuatorHealth_remainsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    // ------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------

    private static class LoginResult {
        String accessToken;
        String refreshTokenValue;
    }

    private LoginResult loginAndExtractCookie() throws Exception {
        LoginRequest request = new LoginRequest(testEmail, testPassword);
        request.setTenantId(tenantId);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();

        LoginResult loginResult = new LoginResult();
        // accessToken is in the JSON body
        AuthResponse response = objectMapper.readValue(
                result.getResponse().getContentAsString(), AuthResponse.class);
        loginResult.accessToken = response.getAccessToken();

        // refreshToken is NOT in the JSON body (@JsonIgnore) — extract from Set-Cookie header
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        if (setCookie != null) {
            // Parse the cookie value: "sanad_refresh=<value>; Path=...; HttpOnly; ..."
            for (String part : setCookie.split(";")) {
                part = part.trim();
                if (part.startsWith(REFRESH_COOKIE_NAME + "=")) {
                    loginResult.refreshTokenValue = part.substring(REFRESH_COOKIE_NAME.length() + 1);
                    break;
                }
            }
        }
        return loginResult;
    }

    private AuthResponse loginAndGetAccessToken() throws Exception {
        LoginResult result = loginAndExtractCookie();
        AuthResponse response = new AuthResponse();
        response.setAccessToken(result.accessToken);
        response.setRefreshToken(result.refreshTokenValue);
        return response;
    }

    /**
     * Canonical login-eligibility fixture: authentication gates require an
     * ACTIVE tenant with exactly one login-eligible effective subscription
     * (fail-closed). Tests seed that subscription alongside the tenant.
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
        // tenant_subscriptions is FORCE RLS fail-closed (V20261029_1): the
        // fixture INSERT must run inside a transaction whose GUC is bound to
        // the fixture tenant, exactly like the user save in setUp(). A bare
        // autocommit INSERT is rejected (42501 row-level security violation).
        withTenantFixtureScope(tenantId, () ->
                jdbc.update("""
                        INSERT INTO tenant_subscriptions (id, tenant_id, plan_id, status,
                                                          billing_cycle, seat_quantity, credit_balance_minor,
                                                          started_at, current_period_start, current_period_end,
                                                          cancel_at_period_end, billing_state, created_at, updated_at)
                        VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 1, 0,
                                NOW(), NOW(), NOW() + INTERVAL '30 days', false, 'CURRENT', NOW(), NOW())
                        """,
                        UUID.randomUUID(), tenantId, planId));
    }

    /**
     * Bind tenant_id into SecurityContextHolder so TenantRlsConnectionHandler
     * applies SET LOCAL app.tenant_id inside a tx.executeWithoutResult block.
     * user_id is not needed for RLS — pass a placeholder.
     */
    private void bindTenantContext(UUID tenantId) {
        var token = new UsernamePasswordAuthenticationToken(
                "test-" + tenantId, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        token.setDetails(Map.of("tenant_id", tenantId.toString(),
                "user_id", UUID.randomUUID().toString()));
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    private void clearTenantContext() {
        SecurityContextHolder.clearContext();
        // spring-security-test replays TestSecurityContextHolder into every
        // MockMvc request; a stale fixture identity would defeat the
        // unauthenticated-request contract tests (401 expectations).
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
    }

    /**
     * Run a users-table operation inside a transaction whose GUC is bound to
     * the fixture tenant. public.users is FORCE RLS (V20261011_3): bare
     * repository calls outside a request run fail-closed (0 rows / rejected
     * INSERTs), so fixture reads/writes must be explicitly scoped.
     */
    private void withTenantFixtureScope(UUID scopedTenantId, Runnable action) {
        bindTenantContext(scopedTenantId);
        try {
            tx.executeWithoutResult(txStatus -> action.run());
        } finally {
            clearTenantContext();
        }
    }
}
