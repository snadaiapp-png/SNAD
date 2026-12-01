package com.sanad.platform.workflow;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test-only signed tenant fixture binding; never grants a database RLS bypass.
 * Call inside an existing Spring-managed test transaction before any tenant
 * fixture SQL. Database verification and transaction cleanup are delegated
 * to the production TenantRlsTransactionContext.
 */
final class WorkflowSignedFixtureSupport {
    private WorkflowSignedFixtureSupport() {}

    static void bind(JdbcTemplate jdbc, UUID fixtureTenantId) {
        new com.sanad.platform.security.rls.TenantRlsTransactionContext(jdbc)
                .applyForCurrentTransaction(fixtureTenantId);
    }
}
