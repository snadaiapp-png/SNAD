package com.sanad.platform.organization.membership.repository;

import com.sanad.platform.organization.domain.Organization;
import com.sanad.platform.organization.domain.OrganizationStatus;
import com.sanad.platform.organization.membership.domain.MembershipStatus;
import com.sanad.platform.organization.membership.domain.OrganizationMembership;
import com.sanad.platform.organization.repository.OrganizationRepository;
import com.sanad.platform.crm.test.RlsTestSupport;
import com.sanad.platform.security.rls.TenantRlsPreAuthScope;
import com.sanad.platform.tenant.domain.Tenant;
import com.sanad.platform.tenant.domain.TenantStatus;
import com.sanad.platform.tenant.repository.TenantRepository;
import com.sanad.platform.user.domain.User;
import com.sanad.platform.user.domain.UserStatus;
import com.sanad.platform.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import com.sanad.platform.security.SecurityPermitAllTestConfig;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(SecurityPermitAllTestConfig.class)
@ActiveProfiles("local")
@Transactional
class OrganizationMembershipUserLinkRepositoryTest {

    @Autowired
    private TenantRepository tenantRepository;
    @Autowired
    private OrganizationRepository organizationRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private OrganizationMembershipRepository membershipRepository;

    private UUID tenantAId;
    private UUID tenantBId;
    private UUID orgA1Id;
    private UUID orgA2Id;
    private UUID userAId;
    private UUID userBId;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        // saveAndFlush: the raw users INSERT below runs BEFORE any auto-flush
        // point, so the tenant rows must physically exist first or fk_users_tenant
        // would reject the fixture users. Tenant creation is a pre-authentication
        // control-plane bootstrap: the saves are explicitly classified via
        // TenantRlsPreAuthScope so the strict signed-binding contract
        // (V20261124_1/_2) passes them through.
        Tenant[] box = new Tenant[2];
        TenantRlsPreAuthScope.run(() -> {
            box[0] = tenantRepository.saveAndFlush(
                    new Tenant("Tenant A", "link-a-" + UUID.randomUUID(), TenantStatus.ACTIVE));
            box[1] = tenantRepository.saveAndFlush(
                    new Tenant("Tenant B", "link-b-" + UUID.randomUUID(), TenantStatus.ACTIVE));
        });
        tenantAId = box[0].getId();
        tenantBId = box[1].getId();

        // organizations is FORCE RLS (V20261029_1): seed under tenant A's signed
        // binding — the deferred INSERTs flush while the tenant A binding is
        // still applied.
        RlsTestSupport.bindSignedTenant(jdbc, tenantAId);
        orgA1Id = organizationRepository.save(new Organization(
                box[0], "Org A1", "desc", OrganizationStatus.ACTIVE)).getId();
        orgA2Id = organizationRepository.save(new Organization(
                box[0], "Org A2", "desc", OrganizationStatus.ACTIVE)).getId();

        // public.users is FORCE RLS (V20261011_3). Both fixture users are seeded
        // with an explicit HMAC-signed binding per INSERT (the same contract as
        // AccessPersistenceIntegrationTest#seedUserRaw). SecurityContextHolder is
        // deliberately NOT bound: JPA save() defers the INSERT until flush, by
        // which time the binding may already have been re-scoped for the second
        // tenant. The signed binding keeps each INSERT fail-closed-scoped to its
        // own tenant without guard state.
        userAId = seedUserRaw(tenantAId, "alice@example.com", "Alice");
        userBId = seedUserRaw(tenantBId, "alice@example.com", "Alice B");

        // The test bodies operate on tenant A (orgA1/orgA2 memberships); restore
        // the transaction's signed binding to tenant A after seeding the foreign
        // tenant ("last call wins" re-binds are legal mid-transaction).
        RlsTestSupport.bindSignedTenant(jdbc, tenantAId);
    }

    /**
     * Insert a user under an explicit HMAC-signed tenant binding.
     * Runs on the shared @Transactional test connection, so the row participates
     * in the test's rollback. SecurityContextHolder stays unbound: the signed
     * binding (not a guard state) scopes the fail-closed users_tenant_isolation
     * policy to the INSERT's own tenant.
     */
    private UUID seedUserRaw(UUID scopedTenantId, String email, String displayName) {
        UUID userId = UUID.randomUUID();
        RlsTestSupport.bindSignedTenant(jdbc, scopedTenantId);
        jdbc.update(
                "INSERT INTO users (id, tenant_id, email, display_name, status, "
                        + "password_hash, must_change_password, platform_admin, session_version, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', 'dummy', false, false, 0, NOW(), NOW())",
                userId, scopedTenantId, email, displayName);
        return userId;
    }

    /**
     * Bind tenant_id into SecurityContextHolder so TenantRlsConnectionHandler
     * applies SET LOCAL app.tenant_id inside the @Transactional boundary.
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
    }

    @Test
    void invitationWithoutUserLinkRemainsValid() {
        OrganizationMembership saved = membershipRepository.saveAndFlush(
                membership("invite@example.com", orgA1Id));
        assertThat(saved.getUserId()).isNull();
    }

    @Test
    void linkedMembershipCanBeFoundByTenantAndUser() {
        OrganizationMembership membership = membership("alice@example.com", orgA1Id);
        membership.setUserId(userAId);
        membershipRepository.saveAndFlush(membership);

        List<OrganizationMembership> result =
                membershipRepository.findByTenantIdAndUserId(tenantAId, userAId);
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getUserId()).isEqualTo(userAId);
    }

    @Test
    void linkedMembershipCanBeFoundByOrganizationAndUser() {
        OrganizationMembership membership = membership("alice@example.com", orgA1Id);
        membership.setUserId(userAId);
        membershipRepository.saveAndFlush(membership);

        assertThat(membershipRepository.findByTenantIdAndOrganizationIdAndUserId(
                tenantAId, orgA1Id, userAId)).isPresent();
    }

    @Test
    void tenantScopedUserLookupDoesNotLeakAcrossTenants() {
        OrganizationMembership membership = membership("alice@example.com", orgA1Id);
        membership.setUserId(userAId);
        membershipRepository.saveAndFlush(membership);

        assertThat(membershipRepository.findByTenantIdAndUserId(tenantBId, userAId))
                .isEmpty();
    }

    @Test
    void compositeForeignKeyRejectsCrossTenantUserLink() {
        OrganizationMembership membership = membership("alice@example.com", orgA1Id);
        membership.setUserId(userBId);

        assertThatThrownBy(() -> membershipRepository.saveAndFlush(membership))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameUserCannotHaveTwoMembershipRowsInSameOrganization() {
        OrganizationMembership first = membership("alice@example.com", orgA1Id);
        first.setUserId(userAId);
        membershipRepository.saveAndFlush(first);

        OrganizationMembership duplicate = membership("alias@example.com", orgA1Id);
        duplicate.setUserId(userAId);
        assertThatThrownBy(() -> membershipRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameUserMayBelongToDifferentOrganizations() {
        OrganizationMembership first = membership("alice@example.com", orgA1Id);
        first.setUserId(userAId);
        membershipRepository.save(first);

        OrganizationMembership second = membership("alice@example.com", orgA2Id);
        second.setUserId(userAId);
        membershipRepository.saveAndFlush(second);

        assertThat(membershipRepository.findByTenantIdAndUserId(tenantAId, userAId))
                .hasSize(2);
    }

    @Test
    void duplicateLinkPrecheckExcludesCurrentMembership() {
        OrganizationMembership first = membership("alice@example.com", orgA1Id);
        first.setUserId(userAId);
        first = membershipRepository.saveAndFlush(first);

        assertThat(membershipRepository.existsOtherByTenantIdAndOrganizationIdAndUserId(
                tenantAId, orgA1Id, userAId, first.getId())).isFalse();

        OrganizationMembership second = membership("other@example.com", orgA1Id);
        second = membershipRepository.saveAndFlush(second);
        assertThat(membershipRepository.existsOtherByTenantIdAndOrganizationIdAndUserId(
                tenantAId, orgA1Id, userAId, second.getId())).isTrue();
    }

    private OrganizationMembership membership(String email, UUID organizationId) {
        return new OrganizationMembership(
                tenantAId, organizationId, email, "Member", MembershipStatus.INVITED);
    }
}
