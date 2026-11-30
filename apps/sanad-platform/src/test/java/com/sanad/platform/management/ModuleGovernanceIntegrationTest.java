package com.sanad.platform.management;

import com.sanad.platform.management.application.ModuleGovernanceService;
import com.sanad.platform.module.registry.ModuleRepository;
import com.sanad.platform.security.authorization.RequireCapability;
import com.sanad.platform.security.rls.TenantRlsPreAuthScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("local")
@Import(com.sanad.platform.security.SecurityPermitAllTestConfig.class)
class ModuleGovernanceIntegrationTest {

    @Autowired private ModuleGovernanceService moduleGovernanceService;
    @Autowired private ModuleRepository moduleRepository;

    /*
     * Context classification for this class: the module registry (`modules`,
     * V20260814_1) is a PLATFORM-catalog table — no tenant_id column, no RLS
     * and no tenant identity, like the applications/saas_plans catalogs. The
     * repository/service methods are @Transactional, so every statement would
     * otherwise be rejected by the strict in-transaction contract. The fixture
     * therefore explicitly classifies these platform-catalog reads as the
     * documented pre-authentication scope (TenantRlsPreAuthScope — the opt-in
     * used by genuinely context-less paths). The scope ONLY suppresses the
     * connection handler's context-missing rejection; it does not bypass RLS,
     * forge an actor identity, or change any assertion below.
     */

    @Test
    void status_returnsAllRegisteredModulesInRegistryOrder() {
        var modules = TenantRlsPreAuthScope.call(moduleGovernanceService::getModuleStatuses);
        var registryCodes = TenantRlsPreAuthScope.call(() ->
                moduleRepository.findAll().stream().map(m -> m.getCode()).toList());
        var projectionCodes = modules.stream().map(m -> (String) m.get("code")).toList();

        assertThat(modules).hasSameSizeAs(registryCodes);
        assertThat(modules).isNotEmpty();
        assertThat(projectionCodes).containsExactlyElementsOf(registryCodes);
    }

    @Test
    void status_containsExecutiveModuleFields() {
        var modules = TenantRlsPreAuthScope.call(moduleGovernanceService::getModuleStatuses);

        assertThat(modules).allSatisfy(module -> {
            assertThat(module).containsKeys("id", "code", "name", "status", "enabled", "displayOrder", "version", "capabilities");
        });
    }

    @Test
    void status_includesRegisteredCapabilities() {
        var modules = TenantRlsPreAuthScope.call(moduleGovernanceService::getModuleStatuses);

        assertThat(modules).allSatisfy(module -> {
            var capabilities = module.get("capabilities");
            assertThat(capabilities).isInstanceOf(List.class);
        });
    }

    @Test
    void status_doesNotMutateGlobalRegistry() {
        var before = TenantRlsPreAuthScope.call(() ->
                moduleRepository.findAll().stream().map(m -> m.getCode() + ":" + m.getStatus() + ":" + m.isEnabled()).toList());
        TenantRlsPreAuthScope.run(moduleGovernanceService::getModuleStatuses);
        var after = TenantRlsPreAuthScope.call(() ->
                moduleRepository.findAll().stream().map(m -> m.getCode() + ":" + m.getStatus() + ":" + m.isEnabled()).toList());

        assertThat(after).containsExactlyElementsOf(before);
    }

    @Test
    void managementEndpoint_requiresExecutiveCommandCenterView() throws Exception {
        var method = Class.forName("com.sanad.platform.management.api.CommandCenterController")
                .getDeclaredMethod("moduleStatuses", org.springframework.security.core.Authentication.class);
        var annotation = method.getAnnotation(RequireCapability.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.value()).isEqualTo("EXECUTIVE_COMMAND_CENTER.VIEW");
    }
}
