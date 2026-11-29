package com.sanad.platform.security.rls;

import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test-only policy bootstrap for Spring-less PostgreSQL Direct fixtures.
 *
 * Refuses separated/production topology and leaves strict context checking
 * enabled. The signing key is the same explicit environment key (if supplied)
 * or the documented key used ONLY by the disposable migration-fixture topology.
 * Callers must restore the prior policy after their class has finished.
 */
public final class PostgresDirectSignedRlsFixture {

    private PostgresDirectSignedRlsFixture() {}

    public static TenantRlsRuntimePolicy.Policy install(JdbcTemplate jdbc) {
        String topology = jdbc.queryForObject(
                "SELECT current_setting('sanad.deployment_topology', true)",
                String.class);
        if (topology != null && !topology.isBlank()
                && !"migration-fixture".equals(topology)) {
            throw new IllegalStateException(
                    "PostgreSQL Direct test fixture requires disposable migration-fixture topology");
        }
        String envKey = System.getenv("SANAD_TENANT_CTX_HMAC_KEY");
        boolean fixtureFallback = envKey == null || envKey.isBlank();
        String hexKey = fixtureFallback
                ? TenantRlsSecurityConfig.DOCUMENTED_FIXTURE_KEY_HEX
                : envKey.trim();
        byte[] key = HexFormat.of().parseHex(hexKey);
        TenantRlsRuntimePolicy.Policy previous = TenantRlsRuntimePolicy.current();
        TenantRlsRuntimePolicy.install(new TenantRlsRuntimePolicy.Policy(
                new TenantContextSigner(key, fixtureFallback), true));
        return previous;
    }

    public static void restore(TenantRlsRuntimePolicy.Policy previous) {
        if (previous != null) {
            TenantRlsRuntimePolicy.install(previous);
        }
    }
}
