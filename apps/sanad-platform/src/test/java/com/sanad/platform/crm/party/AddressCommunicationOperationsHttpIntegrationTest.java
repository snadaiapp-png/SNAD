package com.sanad.platform.crm.party;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Transactional
class AddressCommunicationOperationsHttpIntegrationTest {
    private static final List<String> CAPABILITIES = List.of(
            "CRM.ADDRESS.READ", "CRM.ADDRESS.WRITE", "CRM.ADDRESS.EXPORT",
            "CRM.COMMUNICATION.READ", "CRM.COMMUNICATION.WRITE", "CRM.COMMUNICATION.EXPORT",
            "CRM.IMPORT.WRITE");

    @Autowired MockMvc mockMvc;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    @Test
    void searchesAndExportsArabicAddressesWithinTenant() throws Exception {
        Fixture fixture = fixture("crm007-search");
        UUID accountId = account(fixture, "شركة البحث");
        createAddress(fixture, accountId, "مقر طريق الملك فهد", "الرياض");

        mockMvc.perform(get("/api/v2/crm/addresses/search")
                        .with(authentication(auth(fixture)))
                        .queryParam("q", "الرياض")
                        .queryParam("countryCode", "SA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].line1").value("مقر طريق الملك فهد"));

        MvcResult export = mockMvc.perform(get("/api/v2/crm/addresses/export")
                        .with(authentication(auth(fixture)))
                        .queryParam("q", "الرياض"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"crm-addresses.csv\""))
                .andReturn();
        String csv = new String(export.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF").contains("مقر طريق الملك فهد").contains("الرياض");
    }

    @Test
    void masksConfidentialCommunicationDuringExportUnlessSensitiveReadIsPresent() throws Exception {
        Fixture fixture = fixture("crm007-export-mask");
        UUID contactId = contact(fixture, "سارة", "الخصوصية");
        mockMvc.perform(post("/api/v2/crm/contacts/{id}/communication-methods", contactId)
                        .with(authentication(auth(fixture)))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json")
                        .content("""
                                {"methodType":"EMAIL","rawValue":"private@example.test","preferred":true,
                                 "privacyClassification":"CONFIDENTIAL","usagePurpose":"SUPPORT"}
                                """))
                .andExpect(status().isCreated());

        String masked = new String(mockMvc.perform(get("/api/v2/crm/communication-methods/export")
                        .with(authentication(auth(fixture))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(masked).contains("p***@example.test").doesNotContain("private@example.test");

        String visible = new String(mockMvc.perform(get("/api/v2/crm/communication-methods/export")
                        .with(authentication(auth(fixture, "CRM.COMMUNICATION.SENSITIVE.READ"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(visible).contains("private@example.test");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    void importIsRowIsolatedAndPersistsFrameworkJobAndErrors() throws Exception {
        // Keep tenant, user, roles, role grants, account and their FK parents
        // inside one committed REQUIRES_NEW transaction. fixture()'s nested
        // TransactionTemplate uses REQUIRED and therefore joins this transaction.
        Fixture[] fixtureHolder = new Fixture[1];
        UUID[] accountHolder = new UUID[1];
        var savedAuth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        try {
            new org.springframework.transaction.support.TransactionTemplate(txManager) {{
                setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            }}.executeWithoutResult(txStatus -> {
                Fixture fixture = fixture("crm007-import");
                com.sanad.platform.crm.test.RlsTestSupport.setSecurityContext(
                        fixture.tenantId(), fixture.userId());
                UUID accountId = account(fixture, "Import Customer");
                fixtureHolder[0] = fixture;
                accountHolder[0] = accountId;
            });
        } finally {
            org.springframework.security.core.context.SecurityContextHolder
                    .getContext().setAuthentication(savedAuth);
        }
        Fixture fixture = fixtureHolder[0];
        UUID accountId = accountHolder[0];
        if (fixture == null || accountId == null) {
            throw new IllegalStateException("REQUIRES_NEW fixture transaction did not produce fixture/account");
        }
        // The fixture transaction has committed; restore tenant context for
        // subsequent JDBC assertions while MockMvc authenticates the request itself.
        com.sanad.platform.crm.test.RlsTestSupport.setSecurityContext(fixture.tenantId(), fixture.userId());

        String payload = """
                {"rows":[
                  {"ownerType":"ACCOUNT","ownerId":"%s","address":{
                    "addressType":"SHIPPING","line1":"طريق مكة","city":"جدة","countryCode":"SA",
                    "primaryAddress":false,"verified":false}},
                  {"ownerType":"ACCOUNT","ownerId":"%s","address":{
                    "addressType":"BILLING","line1":"Invalid Extension","city":"Riyadh","countryCode":"SA",
                    "countryExtension":{"unsupportedNested":{"value":true}},
                    "primaryAddress":false,"verified":false}}
                ]}
                """.formatted(accountId, accountId);

        MvcResult response = mockMvc.perform(post("/api/v2/crm/addresses/import")
                        .with(authentication(auth(fixture)))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json")
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalRows").value(2))
                .andExpect(jsonPath("$.data.succeededRows").value(1))
                .andExpect(jsonPath("$.data.failedRows").value(1))
                .andExpect(jsonPath("$.data.errors.length()").value(1))
                .andReturn();

        JsonNode data = mapper.readTree(response.getResponse().getContentAsString()).path("data");
        UUID jobId = UUID.fromString(data.path("jobId").asText());
        // This test method runs with Propagation.NEVER (no test-managed
        // transaction), so bare autocommit reads carry no app.tenant_id GUC
        // and are fail-closed filtered to zero rows on the FORCE RLS tables
        // (V20261029_1). Bind the tenant GUC inside one read transaction —
        // same established pattern as the seed fixtures. The service-side
        // writes committed independently (tenantScopeTx), so the committed
        // rows are visible here.
        org.springframework.transaction.support.TransactionTemplate verifyTx =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        Map<String, Object> job = verifyTx.execute(tx -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), fixture.tenantId());
            return jdbc.queryForMap(
                    "SELECT status,total_rows,processed_rows,succeeded_rows,failed_rows FROM crm_import_jobs " +
                            "WHERE tenant_id=:tenantId AND id=:jobId",
                    p().addValue("tenantId", fixture.tenantId()).addValue("jobId", jobId));
        });
        assertThat(job.get("status")).isEqualTo("COMPLETED");
        assertThat(((Number) job.get("processed_rows")).intValue()).isEqualTo(2);
        assertThat(((Number) job.get("succeeded_rows")).intValue()).isEqualTo(1);
        assertThat(((Number) job.get("failed_rows")).intValue()).isEqualTo(1);
        // crm_import_errors and crm_party_addresses reads each open a NEW
        // transaction: SET LOCAL from the job-read verifyTx does not carry
        // over. Re-bind app.tenant_id inside EACH verification transaction —
        // otherwise the fail-closed TO PUBLIC policy (V20261029_1) filters
        // crm_party_addresses to zero rows and the assertion counts a false
        // negative (the imported row IS committed — see job bookkeeping).
        Long errors = verifyTx.execute(tx -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), fixture.tenantId());
            return jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_import_errors WHERE tenant_id=:tenantId AND import_job_id=:jobId",
                    p().addValue("tenantId", fixture.tenantId()).addValue("jobId", jobId), Long.class);
        });
        Long rows = verifyTx.execute(tx -> {
            com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), fixture.tenantId());
            return jdbc.queryForObject(
                    "SELECT COUNT(*) FROM crm_party_addresses WHERE tenant_id=:tenantId AND account_id=:accountId",
                    p().addValue("tenantId", fixture.tenantId()).addValue("accountId", accountId), Long.class);
        });
        assertThat(errors).isOne();
        assertThat(rows).isOne();
    }

    private void createAddress(Fixture fixture, UUID accountId, String line1, String city) throws Exception {
        mockMvc.perform(post("/api/v2/crm/accounts/{id}/addresses", accountId)
                        .with(authentication(auth(fixture)))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json")
                        .content("""
                                {"addressType":"OFFICE","line1":"%s","city":"%s","countryCode":"SA",
                                 "primaryAddress":true,"verified":false}
                                """.formatted(line1, city)))
                .andExpect(status().isCreated());
    }

    private Fixture fixture(String key) {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        Instant now = Instant.now();
        return new org.springframework.transaction.support.TransactionTemplate(txManager).execute(status -> {
        com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), tenantId);
        jdbc.update("INSERT INTO tenants (id,name,subdomain,status,created_at,updated_at) " +
                        "VALUES (:id,:name,:subdomain,'ACTIVE',:now,:now)",
                p().addValue("id", tenantId).addValue("name", key)
                        .addValue("subdomain", key + "-" + tenantId.toString().substring(0, 8)).addValue("now", java.sql.Timestamp.from(now)));
        // Under FORCE RLS, INSERT INTO users requires app.tenant_id on the
        // same connection. This test has @Transactional(NOT_SUPPORTED), so
        // the set_config(..., true) won't work without an active transaction.
        // Use a TransactionTemplate to ensure set_config and INSERT share
        // the same connection within a transaction.
        new org.springframework.transaction.support.TransactionTemplate(txManager)
                .executeWithoutResult(txStatus -> {
                    com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), tenantId);
                    jdbc.update("INSERT INTO users (id,tenant_id,email,display_name,status,password_hash,created_at,updated_at) " +
                            "VALUES (:id,:tenantId,:email,'CRM-007 Ops User','ACTIVE','dummy',:now,:now)",
                    p().addValue("id", userId).addValue("tenantId", tenantId)
                            .addValue("email", key + "-" + userId.toString().substring(0, 8) + "@example.test").addValue("now", java.sql.Timestamp.from(now)));
                });
        jdbc.update("INSERT INTO roles (id,tenant_id,code,name,description,status,created_at,updated_at) " +
                        "VALUES (:id,:tenantId,:code,'CRM-007 Ops','CRM-007 ops tests','ACTIVE',:now,:now)",
                p().addValue("id", roleId).addValue("tenantId", tenantId)
                        .addValue("code", "CRM007_OPS_" + key.toUpperCase().replace('-', '_')).addValue("now", java.sql.Timestamp.from(now)));
        List<UUID> capabilityIds = jdbc.query("SELECT id FROM access_capabilities WHERE code IN (:codes)",
                p().addValue("codes", CAPABILITIES), (rs, row) -> rs.getObject("id", UUID.class));
        assertThat(capabilityIds).hasSize(CAPABILITIES.size());
        for (UUID capabilityId : capabilityIds) {
            jdbc.update("INSERT INTO role_capabilities (id,tenant_id,role_id,capability_id,created_at) " +
                            "VALUES (:id,:tenantId,:roleId,:capabilityId,:now)",
                    p().addValue("id", UUID.randomUUID()).addValue("tenantId", tenantId)
                            .addValue("roleId", roleId).addValue("capabilityId", capabilityId).addValue("now", java.sql.Timestamp.from(now)));
        }
        jdbc.update("INSERT INTO user_role_assignments (id,tenant_id,user_id,role_id,organization_id,status,created_at,updated_at) " +
                        "VALUES (:id,:tenantId,:userId,:roleId,NULL,'ACTIVE',:now,:now)",
                p().addValue("id", UUID.randomUUID()).addValue("tenantId", tenantId)
                        .addValue("userId", userId).addValue("roleId", roleId).addValue("now", java.sql.Timestamp.from(now)));
        return new Fixture(tenantId, userId);
        });
    }

    private UUID account(Fixture fixture, String name) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        return new org.springframework.transaction.support.TransactionTemplate(txManager).execute(tx -> {
        com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), fixture.tenantId());
        jdbc.update("INSERT INTO crm_accounts (id,tenant_id,version,display_name,normalized_name,account_type," +
                        "lifecycle_status,primary_currency_code,preferred_locale,time_zone,source,owner_user_id," +
                        "created_by,updated_by,created_at,updated_at) VALUES (:id,:tenantId,0,:name,:normalized," +
                        "'BUSINESS','ACTIVE','SAR','ar-SA','Asia/Riyadh','CRM007_OPS',:owner,:owner,:owner,:now,:now)",
                p().addValue("id", id).addValue("tenantId", fixture.tenantId()).addValue("name", name)
                        .addValue("normalized", name.toLowerCase()).addValue("owner", fixture.userId()).addValue("now", java.sql.Timestamp.from(now)));
        return id;
        });
    }

    private UUID contact(Fixture fixture, String givenName, String familyName) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        return new org.springframework.transaction.support.TransactionTemplate(txManager).execute(tx -> {
        String displayName = givenName + " " + familyName;
        com.sanad.platform.crm.test.RlsTestSupport.bindSignedTenant(jdbc.getJdbcTemplate(), fixture.tenantId());
        jdbc.update("INSERT INTO crm_contacts (id,tenant_id,version,account_id,given_name,family_name,display_name," +
                        "normalized_name,preferred_locale,time_zone,lifecycle_status,owner_user_id,consent_summary," +
                        "created_by,updated_by,created_at,updated_at) VALUES (:id,:tenantId,0,NULL,:givenName,:familyName," +
                        ":displayName,:normalized,'ar-SA','Asia/Riyadh','ACTIVE',:owner,'GRANTED',:owner,:owner,:now,:now)",
                p().addValue("id", id).addValue("tenantId", fixture.tenantId())
                        .addValue("givenName", givenName).addValue("familyName", familyName)
                        .addValue("displayName", displayName).addValue("normalized", displayName.toLowerCase())
                        .addValue("owner", fixture.userId()).addValue("now", java.sql.Timestamp.from(now)));
        return id;
        });
    }

    private Authentication auth(Fixture fixture, String... extraAuthorities) {
        Map<String, Object> details = new HashMap<>();
        details.put("tenant_id", fixture.tenantId().toString());
        details.put("user_id", fixture.userId().toString());
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
        for (String authority : extraAuthorities) authorities.add(new SimpleGrantedAuthority(authority));
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                fixture.userId().toString(), null, authorities);
        authentication.setDetails(details);
        return authentication;
    }

    private static MapSqlParameterSource p() { return new MapSqlParameterSource(); }
    private record Fixture(UUID tenantId, UUID userId) {}
}
