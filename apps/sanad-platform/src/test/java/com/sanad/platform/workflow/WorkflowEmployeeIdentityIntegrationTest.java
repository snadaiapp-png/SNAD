package com.sanad.platform.workflow;

import com.sanad.platform.security.SecurityPermitAllTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("local")
@Import(SecurityPermitAllTestConfig.class)
@Transactional
class WorkflowEmployeeIdentityIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    private UUID tenantId;
    private UUID userId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        userId = UUID.randomUUID();
        var now = Timestamp.from(Instant.now());

        com.sanad.platform.crm.test.RlsTestSupport.setSecurityContext(tenantId, userId);
        com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc, tenantId);
        jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) "
                        + "VALUES (?, 'Workflow Identity Test', ?, 'ACTIVE', ?, ?)",
                tenantId, "wf-id-" + tenantId.toString().substring(0, 8), now, now);

        // G0 fail-closed RLS (V20260905_5): production applies the JWT tenant via
        // TenantRlsConnectionHandler (SET LOCAL per transaction); the fixture mirrors that contract.
        // set_config MUST be set BEFORE the INSERT INTO users so that RLS sees the
        // tenant context on the same connection within this @Transactional setUp().
        // Signed tenant binding is established before the identity-plane writes.

        jdbc.update("INSERT INTO users (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at) "
                        + "VALUES (?, ?, ?, 'Workflow Identity User', 'ACTIVE', 'dummy', ?, ?)",
                userId, tenantId, "wf-id-" + userId.toString().substring(0, 8) + "@test", now, now);
    }

    @AfterEach
    void clearTenantIdentity() {
        com.sanad.platform.crm.test.RlsTestSupport.clearSecurityContext();
    }

    @Test
    void oneUserCannotLinkToTwoEmployeesInSameTenant() {
        insertEmployee("E-100");

        assertThatThrownBy(() -> insertEmployee("E-101"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insertEmployee(String employeeNumber) {
        jdbc.update("""
                INSERT INTO hr_employees (
                    id, tenant_id, user_id, employee_number, first_name, last_name,
                    display_name, employment_type, status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'Workflow', 'Employee', 'Workflow Employee',
                          'FULL_TIME', 'ACTIVE', ?, ?)
                """,
                UUID.randomUUID(), tenantId, userId, employeeNumber,
                Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
    }
}
