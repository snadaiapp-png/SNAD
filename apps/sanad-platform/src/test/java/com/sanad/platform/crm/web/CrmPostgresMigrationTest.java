package com.sanad.platform.crm.web;

import com.sanad.platform.test.MigrationTestSchemaSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.sanad.platform.crm.integration.Crm009TestEnvironment;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CrmPostgresMigrationTest {
    private static final String MAIN_SCHEMA_VERSION = "20260629.2";
    private static final String CRM_CORE_VERSION = "20260702.1";
    private static final String RECONCILER_VERSION = "20260702.2";
    private static final String CRM_COMPLETION_VERSION = "20260702.3";
    private static final String TENANT_QUOTA_VERSION = "20260706.1";
    private static final String SUBSCRIPTION_CHANGE_EVENTS_VERSION = "20260711.1";
    private static final String CRM_IDEMPOTENCY_VERSION = "20260713.1";
    private static final String CRM_PIPELINE_VERSION_COLUMN = "20260713.2";
    private static final String CRM_TASKS_VERSION = "20260716.1";
    private static final String CRM_NOTES_VERSION = "20260716.2";
    private static final String CRM_TAGS_VERSION = "20260716.3";
    private static final String CRM_CUSTOMER_MASTER_VERSION = "20260716.4";
    private static final String CRM_CONTACT_RELATIONSHIP_VERSION = "20260717.1";
    private static final String CRM_CONTACT_RELATIONSHIP_RBAC_VERSION = "20260717.2";
    private static final String CRM_TIMELINE_TENANT_LIFECYCLE_VERSION = "20260717.3";
    private static final String BUSINESS_PROCESS_BACKBONE_VERSION = "20260717.4";
    private static final String BUSINESS_PROCESS_RBAC_VERSION = "20260717.5";
    private static final String CRM_G1_EXTENSION_VERSION = "20260717.6";
    private static final String CRM_ADDRESS_COMMUNICATION_VERSION = "20260717.100";
    private static final String CRM_ADDRESS_COMMUNICATION_RBAC_VERSION = "20260717.101";
    private static final String VENDOR_RECONCILE_G1_VERSION = "20260718.1";
    private static final String VENDOR_RECONCILE_TAGS_VERSION = "20260718.2";
    private static final String VENDOR_RECONCILE_CONTACT_REL_VERSION = "20260721.1";
    private static final String VENDOR_RECONCILE_IDEMPOTENCY_VERSION = "20260721.2";
    private static final String CRM_008B_SALES_TEAMS_VERSION = "20260722.1";
    private static final String CRM_008B_QUEUES_VERSION = "20260722.2";
    private static final String CRM_008B_TERRITORIES_VERSION = "20260722.3";
    private static final String CRM_008B_ASSIGNMENT_RULES_VERSION = "20260722.4";
    private static final String CRM_008B_ASSIGNMENTS_VERSION = "20260722.5";
    private static final String CRM_008B_TRANSFER_REQUESTS_VERSION = "20260722.6";
    private static final String CRM_008B_OWNER_COLUMNS_VERSION = "20260722.7";
    private static final String CRM_008B_CAPABILITIES_VERSION = "20260722.8";
    private static final String CRM_008B_COUNTERS_VERSION = "20260722.9";
    private static final String CRM_009_INTEGRATION_VERSION = "20260723.1";
    private static final String CRM_009_COMMAND_EXECUTIONS_VERSION = "20260724.1";
    private static final String CRM_009_COMMAND_ARTIFACTS_VERSION = "20260724.2";
    private static final String CRM_010_INTELLIGENCE_VERSION = "20260729.1";
    private static final String CRM_010_SCORING_MODELS_VERSION = "20260729.2";
    private static final String CRM_008B_TEAM_MGMT_CAPABILITIES_VERSION = "20260728.1";
    private static final String CRM_RLS_ENABLE_VERSION = "20260730.1";
    private static final String CRM_RLS_RE_ENABLE_VERSION = "20260802.1";
    private static final String CRM_RECONCILE_CUSTOM_FIELD_VERSION = "20260804.1";
    private static final String CRM_SHIFT_TEMPLATES_VERSION = "20260804.2";
    private static final String CRM_SHIFT_ASSIGNMENTS_VERSION = "20260804.3";
    private static final String CRM_STAFF_AVAILABILITY_VERSION = "20260804.4";
    private static final String CRM_STAFF_SKILLS_VERSION = "20260804.5";
    private static final String CRM_CAPACITY_PLANS_VERSION = "20260804.6";
    private static final String CRM_WORKLOAD_ASSIGNMENTS_VERSION = "20260804.7";
    private static final String CRM_SERVICE_ASSIGNMENTS_VERSION = "20260804.8";
    private static final String CRM_CASES_VERSION = "20260804.9";
    private static final String CRM_EMAIL_LOGS_VERSION = "20260805.1";
    private static final String CRM_REPORTING_CAPABILITIES_VERSION = "20260805.2";
    private static final String CRM_PORTAL_CAPABILITIES_VERSION = "20260805.3";
    private static final String CRM_EXECUTIVE_HEALTH_VERSION = "20260806.1";
    private static final String CRM_GRANT_CAPABILITIES_VERSION = "20260807.1";
    private static final String CRM_SEED_DEFAULT_PIPELINE_VERSION = "20260807.2";
    private static final String CRM_CASE_INSENSITIVE_TAG_INDEX_VERSION = "20260807.3";
    private static final String CRM_ACTIVITY_RESULT_VERSION = "20260807.4";
    private static final String G7_MOBILE_SYNC_TABLES_VERSION = "20260812.1";
    private static final String G7_MOBILE_SYNC_COLUMNS_VERSION = "20260812.2";
    private static final String G7_MOBILE_SYNC_RLS_VERSION = "20260812.3";
    private static final String MISSION_01_ADMIN_SEED_VERSION = "20260813.1";
    private static final String MISSION_01_MODULE_REGISTRY_VERSION = "20260814.1";
    private static final String MISSION_01_MODULE_CAPABILITIES_VERSION = "20260814.2";
    private static final String MGMT_KPI_ENGINE_VERSION = "20260815.1";
    private static final String MGMT_CAPABILITIES_VERSION = "20260815.2";
    private static final String MGMT_DECISION_RISK_ISSUE_VERSION = "20260815.3";
    private static final String MGMT_PHASE_BC_CAPABILITIES_VERSION = "20260815.4";
    private static final String MGMT_COMMAND_CENTER_VERSION = "20260815.5";
    private static final String MGMT_COMMAND_CENTER_CAPS_VERSION = "20260815.6";
    private static final String MGMT_SLA_FIELDS_VERSION = "20260815.7";
    private static final String MGMT_ALERT_NULLABLE_VERSION = "20260815.8";
    private static final String MGMT_AUDIT_NULLABLE_VERSION = "20260815.9";
    private static final String WORKFLOW_ENGINE_VERSION = "20260815.10";
    private static final String WORKFLOW_CAPABILITIES_VERSION = "20260815.11";
    private static final String WORKFLOW_SOD_VERSION = "20260815.12";
    private static final String WORKFLOW_STEP_NULLABLE_VERSION = "20260815.13";
    private static final String AI_MODULE_VERSION = "20260815.14";
    private static final String AI_CAPABILITIES_VERSION = "20260815.15";
    private static final String FINANCE_MODULE_VERSION = "20260815.16";
    private static final String FINANCE_CAPABILITIES_VERSION = "20260815.17";
    private static final String ANALYTICS_MODULE_VERSION = "20260815.18";
    private static final String ANALYTICS_CAPABILITIES_VERSION = "20260815.19";
    private static final String TENANT_DOMAINS_VERSION = "20260815.20";
    private static final String DROP_ENTITLEMENT_CACHE_VERSION = "20260815.21";
    private static final String DOMAIN_MGMT_CAPABILITIES_VERSION = "20260815.23";
    private static final String GOVERNANCE_CONFIGURATIONS_VERSION = "20260815.24";
    private static final String GOV_CONFIG_CAPABILITIES_VERSION = "20260815.25";
    private static final String GOV_CONFIG_RLS_VERSION = "20260815.26";
    private static final String CONTRACT_MGMT_REGISTRY_VERSION = "20260816.1";
    private static final String REGISTER_WEBSITES_MODULE_VERSION = "20260816.2";
    private static final String CREATE_WEBSITES_TABLES_VERSION = "20260816.3";
    private static final String ENABLE_WEBSITES_RLS_VERSION = "20260816.4";
    private static final String CREATE_COMMERCE_TABLES_VERSION = "20260816.5";
    private static final String ENABLE_COMMERCE_RLS_VERSION = "20260816.6";
    private static final String CREATE_ERP_TABLES_VERSION = "20260816.7";
    private static final String ENABLE_ERP_RLS_VERSION = "20260816.8";
    private static final String HR_EMPLOYEES_VERSION = "20260819.1";
    private static final String COMMERCE_ORDER_SEQUENCES_VERSION = "20260820.1";
    private static final String SEED_RBAC_ROLE_TEMPLATES_VERSION = "20260820.2";
    private static final String CORRECT_RBAC_TEMPLATE_CAPS_VERSION = "20260820.3";
    private static final String RECONCILE_IDEMPOTENCY_CART_INVARIANT_VERSION = "20260820.4";
    private static final String RBAC_EXACT_MATRIX_PROVENANCE_VERSION = "20260820.5";
    private static final String COMMERCE_FINANCE_LINKAGE_VERSION = "20260820.6";
    private static final String RBAC_EXACT_MATRIX_9_OF_9_VERSION = "20260820.7";
    private static final String ADMIN_CAPABILITY_INVARIANT_VERSION = "20260820.9";
    private static final String CALLER_IDENTIFICATION_CAPABILITIES_VERSION = "20260820.10";
    private static final String CALL_EVENT_TABLE_VERSION = "20260820.11";
    private static final String CALL_EVENT_RLS_FORCE_VERSION = "20260820.12";
    private static final String CALL_EVENT_CAPABILITIES_VERSION = "20260820.13";
    private static final String COLLABORATION_FOUNDATION_VERSION = "20260822.1";
    private static final String COLLABORATION_RLS_VERSION = "20260822.2";
    private static final String COLLABORATION_INTEGRITY_VERSION = "20260822.3";
    private static final String COLLABORATION_OUTBOX_ALIGNMENT_VERSION = "20260822.4";
    private static final String CONTACTS_FORCE_RLS_VERSION = "20260823.1";
    private static final String PARTICIPANT_ROLE_EXCLUSIVITY_VERSION = "20260823.2";
    private static final String OWNER_EMAIL_CANONICALIZATION_VERSION = "20260828.1";
    private static final String HRM_PLATFORM_PREREQUISITES_VERSION = "20260904.2";
    private static final String SCP_APPLICATIONS_CATALOG_VERSION = "20260829.1";
    private static final String SCP_PRODUCTS_PLAN_VERSIONS_VERSION = "20260829.2";
    private static final String SCP_SUBSCRIPTION_ITEMS_VERSION = "20260829.3";
    private static final String SCP_PRICES_COUNTRY_CURRENCIES_VERSION = "20260829.4";
    private static final String SCP_LIFECYCLE_PROVISIONING_VERSION = "20260830.1";
    private static final String SCP_USAGE_METERING_RBAC_VERSION = "20260830.2";
    private static final String CAPABILITY_CODE_CANONICALIZATION_VERSION = "20260901.1";
    private static final String WORKFLOW_Y2_IDENTITY_VERSION = "20260902.1";
    private static final String WORKFLOW_Y2_DEFINITION_GRAPH_VERSION = "20260902.2";
    private static final String WORKFLOW_Y2_WORK_ITEMS_VERSION = "20260902.3";
    private static final String WORKFLOW_Y2_RUNTIME_CONTEXT_VERSION = "20260902.4";
    private static final String WORKFLOW_Y2_SLA_INCIDENTS_VERSION = "20260902.5";
    private static final String WORKFLOW_Y2_EVENTS_VERSION = "20260902.6";
    private static final String WORKFLOW_Y2_BREAK_GLASS_VERSION = "20260902.7";
    private static final String WORKFLOW_Y2_PRODUCTION_RECONCILIATION_VERSION = "20260904.1";
    private static final String HR_PERSON_IDENTITY_SCHEMA_VERSION = "20260905.1";
    private static final String EMPLOYMENT_EXPANSION_VERSION = "20260905.2";
    private static final String STRUCTURE_VERSIONING_VERSION = "20260905.3";
    private static final String ASSIGNMENT_TEMPORAL_GUARDS_VERSION = "20260905.4";
    private static final String HR_RLS_HARDENING_VERSION = "20260905.5";
    private static final String HR_MIGRATION_REVIEW_ITEMS_VERSION = "20260905.6";
    private static final String HR_BACKFILL_ORCHESTRATION_VERSION = "20260905.7";
    private static final String HR_BACKFILL_PLAN_CONFORMANCE_VERSION = "20260905.8";
    private static final String HR_BACKFILL_FIX_VERSION = "20260905.9";
    private static final String HR_BACKFILL_IDEMPOTENCY_FIX_VERSION = "20260905.10";
    private static final String HR_BACKFILL_MGR_FIX_VERSION = "20260905.11";
    private static final String WS3_WS4_FOUNDATION_VERSION = "20260905.12";
    private static final String EMPLOYMENT_JURISDICTION_PERIODS_VERSION = "20260905.13";
    private static final String HR_AUDIT_OUTBOX_IDEMPOTENCY_VERSION = "20260905.14";
    private static final String HR_AUDIT_DELIVERY_CLAIM_VERSION = "20260905.15";
    private static final String HR_CONTRACT_COMPENSATION_VERSION = "20260905.16";
    private static final String HRM_V2_CAPABILITIES_VERSION = "20260905.17";
    private static final String Y2_G0_IDENTITY_RECONCILIATION_VERSION = "20260905.18";
    // Workflow Task 15 remediation (T15-D1): notification intent dedup unique
    // index (main-authoritative identity at 20260906.1).
    private static final String WF_NOTIFICATION_DEDUP_VERSION = "20260906.1";
    // R0C-10: subscription multiplicity MODEL_B (renumbered from V20260906_1
    // to V20260906_2 at Amendment #5 integration).
    private static final String SCP_MULTIPLICITY_MODEL_B_VERSION = "20260906.2";
    // Forward drift reconciliation of 05b64dfc: workflow incident optimistic
    // lock remains the last 20260908 migration.
    private static final String WORKFLOW_INCIDENT_OPTIMISTIC_LOCK_VERSION = "20260908.1";
    private static final String WORKFLOW_Y2_SLA_CANCELLATION_VERSION = "20260910.1";
    private static final String R1_MODULE_ENTITLEMENT_POLICY_VERSION = "20260911.1";
    private static final String R1_ATTACHMENTS_EXTERNAL_FOUNDATION_VERSION = "20260911.2";
    private static final String R1_JOURNEY_TIME_GOVERNANCE_VERSION = "20260911.3";
    private static final String R2_NOTIFICATION_FOUNDATION_VERSION = "20260912.1";
    private static final String R2_EXTERNAL_PORTAL_FEEDBACK_VERSION = "20260912.2";
    private static final String R2_ANALYTICS_PROJECTIONS_VERSION = "20260912.3";
    private static final String R0C13_BILLING_FOUNDATION_VERSION = "20260912.4";
    private static final String R0C13_VERIFIED_WEBHOOK_VERSION = "20260912.5";
    private static final String R0C13_G07_PROVIDER_UNAVAILABLE_VERSION = "20260912.6";
    // Immutable production ledger floor already live before HRM-G1 reached main.
    private static final String PATH_B_G1B_CATALOG_LIFECYCLE_VERSION = "20260914.1";
    private static final String T7_IDEMPOTENCY_NULLS_NOT_DISTINCT_VERSION = "20260914.2";
    // HRM-G1 dependency chain is deliberately forward-renumbered above the
    // production floor. No out-of-order execution or history rewrite.
    private static final String HR_G1_RECRUITMENT_ONBOARDING_SCHEMA_VERSION = "20260918.2";
    private static final String HR_G1_RLS_POLICIES_VERSION = "20260918.3";
    private static final String HR_G1_ONBOARDING_TEMPLATE_SEED_VERSION = "20260918.4";
    private static final String T7_OFFER_APPROVAL_CORRELATION_VERSION = "20260918.5";
    private static final String T8_HIRE_CONVERSION_VERSION = "20260918.6";
    private static final String T9_GOVERNED_ONBOARDING_VERSION = "20260918.7";
    private static final String T10_CANDIDATE_SELF_SERVICE_VERSION = "20260918.8";
    private static final String PROJECT_OWNER_GLOBAL_PERMISSIONS_VERSION = "20260921.1";
    private static final String HR_G1_OPERATOR_CAPABILITIES_VERSION = "20260922.1";
    private static final String HR_G2_TIME_ATTENDANCE_LEAVE_SCHEMA_VERSION = "20260923.1";
    private static final String HR_G2_RLS_POLICIES_VERSION = "20260923.2";
    private static final String HR_G2_SEED_LEAVE_TYPES_CAPABILITIES_VERSION = "20260923.3";
    private static final String HR_G2_SCHEDULING_SCHEMA_VERSION = "20260924.1";
    private static final String HR_G2_ATTENDANCE_EVENTS_LEDGER_VERSION = "20260924.2";
    private static final String HR_G2_WORKFLOW_LINKAGE_VERSION = "20260924.3";
    private static final String HR_G2_IDEMPOTENCY_CONSTRAINT_VERSION = "20260924.4";
    private static final String HR_G2_LEAVE_STATE_CANONICAL_ALIGNMENT_VERSION = "20260924.5";
    private static final String HR_G2_FAIL_CLOSED_RLS_REPAIR_VERSION = "20260924.6";
    private static final String SUBSCRIPTION_RESOURCE_ENTITLEMENTS_VERSION = "20260925.1";
    private static final String SUBSCRIPTION_OPERATING_UNITS_VERSION = "20260925.2";
    private static final String UAC_OVERRIDES_RELATIONSHIPS_EVENTS_VERSION = "20261001.1";
    private static final String PLATFORM_IAM_MEMBERSHIPS_VERSION = "20261001.2";
    private static final String PLATFORM_IAM_ROLE_METADATA_VERSION = "20261001.3";
    private static final String PLATFORM_IAM_CAPABILITIES_VERSION = "20261001.4";
    private static final String PLATFORM_IAM_ROLES_VERSION = "20261001.5";
    private static final String PLATFORM_OWNER_BOOTSTRAP_VERSION = "20261001.6";
    private static final String PLATFORM_OWNER_EXECUTIVE_ADMIN_VERSION = "20261001.7";
    // UAC Wave 1 forward-only overlay (20261001.8..20261001.12). PLATFORM_OWNER_EXECUTIVE_ADMIN_VERSION
    // remains a target-migration reference for the 20261001.7 reconciliation; the repository ledger
    // head is the last forward-only G3 Task 2 performance-reviews migration.
    private static final String UAC_EFFECTIVE_PERMISSION_PROJECTION_VERSION = "20261001.8";
    private static final String UAC_PROTECTED_ROLES_REGISTRY_VERSION = "20261001.9";
    private static final String UAC_CAPABILITY_METADATA_AUTHZ_VERSION = "20261001.10";
    private static final String UAC_PROJECTION_INDEXES_VERSION = "20261001.11";
    private static final String UAC_ADMIN_AUDIT_BACKFILL_GUARD_VERSION = "20261001.12";
    private static final String HR_G3_PERFORMANCE_GOALS_VERSION = "20261002.2";
    private static final String HR_G3_PERFORMANCE_REVIEWS_VERSION = "20261002.3";
    private static final String HR_G3_PERFORMANCE_CAPABILITIES_VERSION = "20261003.1";
    private static final String PARTNER_PRINCIPAL_FOUNDATION_VERSION = "20261003.2";
    private static final String PARTNER_REFERENCE_INTEGRITY_VERSION = "20261003.3";
    private static final String PARTNER_MEMBERSHIP_ADMIN_BOUNDARY_VERSION = "20261003.4";
    private static final String PARTNER_TENANT_BINDING_BOUNDARY_VERSION = "20261003.5";
    private static final String PARTNER_DELEGATION_GRANT_BOUNDARY_VERSION = "20261003.6";
    private static final String TENANT_USERNAME_VERSION = "20261003.7";
    private static final String PARTNER_RECOVERY_SAFETY_VERSION = "20261004.1";
    private static final String DYNAMIC_APPLICATION_IAM_REGISTRY_VERSION = "20261005.1";
    // TEST_ALIGNMENT_REASON: R0C13 G07 adds a forward-only capability seed after Users Phase 5.
    private static final String R0C13_G07_OPERATOR_CAPABILITIES_VERSION = "20261005.2";
    // TEST_ALIGNMENT_REASON: Users Phase 7 extends the effective access explanation model
    // (effect = ALLOW | DENY + canonical reason). Forward-only, no rewrite of prior stamps.
    private static final String USERS_PHASE7_EFFECTIVE_ACCESS_EXPLANATION_VERSION = "20261006.1";
    private static final String HR_G4_PAYROLL_SNAPSHOT_VERSION = "20261006.2";
    private static final String USERS_MODULE_IAM_PROVISIONING_VERSION = "20261008.1";
    private static final String CRM_ACCOUNTS_RLS_HARDENING_VERSION = "20261010.1";
    private static final String HRM_G4_CANONICAL_OWNER_PAYROLL_VIEW_VERSION = "20261010.99";
    private static final String PUBLIC_USERS_FAIL_CLOSED_TENANT_RLS_VERSION = "20261011.3";
    private static final String PRE_AUTH_TENANT_RESOLVER_VERSION = "20261011.4";
    // TEST_ALIGNMENT_REASON: G1 closure (PR #1417) adds the fail-closed tenant policy for the
    // production runtime/Flyway identity so FORCE RLS on public.users does not default-deny it.
    private static final String USERS_RUNTIME_ROLE_TENANT_POLICY_VERSION = "20261019.1";
    // TEST_ALIGNMENT_REASON: Supabase Data API default-deny + post-baseline CRM RLS (transfer of
    // #1050/#1044 via PR #1420) sit at the sequence tail so the deny-by-default pass runs after
    // every function-creating migration above.
    private static final String SUPABASE_DATA_API_DEFAULT_DENY_VERSION = "20261020.1";
    private static final String POST_BASELINE_CRM_RLS_VERSION = "20261020.2";
    // TEST_ALIGNMENT_REASON: PR #1422 adds the forward-only fail-closed RLS hardening for the
    // nine post-baseline CRM tables (missing/empty tenant context must deny) at the sequence tail.
    private static final String POST_BASELINE_CRM_FAIL_CLOSED_RLS_VERSION = "20261021.1";
    private static final String RLS_FORENSIC_FUNCTION_HARDENING_VERSION = "20261026.4";
    // TEST_ALIGNMENT_REASON: SANAD-G1-FULL-CLOSURE-EXEC-2026-10-28 (D1) adds a forward-only,
    // validation-only per-tenant revalidation of the role capability matrix under RLS context
    // at the sequence tail (V20260820_7's global aggregation is blind under FORCE RLS).
    private static final String ROLE_TEMPLATE_MATRIX_REVALIDATION_VERSION = "20261028.1";
    // TEST_ALIGNMENT_REASON: SANAD-SEC-G1-D6-CLOSURE (D6 Batch 1) adds a forward-only
    // pre-auth tenant discovery index for auth token flows + fail-closed FORCE RLS
    // on refresh_tokens/password_reset_tokens at the sequence tail.
    private static final String D6_AUTH_TOKEN_RLS_VERSION = "20261028.2";
    // TEST_ALIGNMENT_REASON: SNAD-SEC-RLS-FULL-CLOSURE-2026-10-28 (PR #1460) adds the forward-only
    // fail-closed RLS for the 92 tenant-owned business tables + FORCE-bind of the 60 ENABLE-only
    // owner-bypass tables at the sequence tail.
    private static final String TENANT_OWNED_BUSINESS_DATA_FAIL_CLOSED_RLS_VERSION = "20261029.1";
    // SNAD-SEC-RLS-FORENSIC-CLOSURE-2026-10-29: empty-GUC policy alignment + pre-auth token index.
    private static final String TENANT_POLICY_FORENSIC_ALIGNMENT_VERSION = "20261029.2";
    private static final String EXTERNAL_ACTION_PREAUTH_TOKEN_INDEX_VERSION = "20261029.3";
    // TEST_ALIGNMENT_REASON: SANAD P0 RLS closure (Issue #1462, T2 batch 2) adds a
    // forward-only migration at the sequence tail (V20261031_1).
    private static final String D6_T2_BATCH2_RLS_VERSION = "20261031.1";
    // TEST_ALIGNMENT_REASON: P0 G1 Phase 4 (PR #1465) adds V20261101_1 (auth-token index ACL
    // and immutable identity) as an intermediate version and V20261102_1 (restricted runtime
    // ACL for the FORCE-RLS'd token tables) at the sequence tail.
    private static final String D6_AUTH_TOKEN_ACL_VERSION = "20261101.1";
    // TEST_ALIGNMENT_REASON: SANAD P0 G1 unified remediation (Issue #1462) adds V20261102_2
    // (restricted runtime ACL for the FORCE-RLS'd T2 batch 2 tables) at the sequence tail.
    // V20261102_1 and V20261102_2 are distinct pending versions and must both appear;
    // V20261102_2 IS the LATEST version and must not be listed twice.
    private static final String D6_AUTH_TOKEN_RUNTIME_GRANTS_VERSION = "20261102.1";
    private static final String D6_T2_RUNTIME_GRANTS_VERSION = "20261102.2";
    // TEST_ALIGNMENT_REASON: SANAD P0 FINAL REMEDIATION (Issue #1462, Article 3) adds
    // V20261103_1 (sanad_migrator role contract) + V20261103_2 (topology-gated ownership
    // transfer + runtime ACL matrix, closes F-01) at the sequence tail.
    private static final String MIGRATOR_SEPARATION_ROLE_VERSION = "20261103.1";
    private static final String MIGRATOR_OWNERSHIP_RUNTIME_ACL_VERSION = "20261103.2";
    // TEST_ALIGNMENT_REASON: SANAD G1 / P0 (executive order 2026-11-11) adds
    // V20261111_1 (service_callback_replay fail-closed tenant RLS + FORCE + the
    // dedicated least-privilege cleanup role) at the sequence tail; C4-TOKEN-01
    // advances the head to V20261113_1 (external action token pointer rotation
    // fix); S9/S10 append-only hardening advances it to V20261115_1
    // (platform_audit_logs append-only runtime ACL); SANAD scope-audit
    // remediation — reviewer conditional approval for remediation only
    // (2026-11-16) heads the chain at V20261116_1 (WS6 global hostname
    // uniqueness index) + V20261116_2 (platform subscription-owner resolver:
    // S1 per-tenant FORCE-RLS backfill with fail-loud counter, S3
    // delete-cycle trigger, S6 default-deny ACL + pinned search_path).
    // Watermark advanced under documented decisions; no silent value bump.
    // SESSION 13 (2026-11-20) advances the recorded head to 20261117.2: V20261117_1
    // (WS7 website tenant-scoped integrity) + V20261117_2 (platform_subscription_owners
    // runtime grants) were byte-exact restored and checksum-certified against the 10c
    // registry (session13 P1.6, 265/265). Recorded per watermark policy; no silent bump.
    // G1/C4 PR-2 residual-risk remediation (doc 20, 2026-11-21), revised by
    // ORDER 11 (doc 21, 2026-11-21) to the dedicated-connection model, advances
    // the head to 20261118.2: V20261118_1 (tenants control-plane ACL) +
    // V20261118_2 (access_capabilities control-plane ACL) close the RT-07/08/09
    // and RT-12/13/14 red-team exposures via the sanad_control_plane dedicated
    // LOGIN connection identity (NO membership with the runtime in any
    // direction). Recorded per watermark policy; no silent value bump.
    private static final String LATEST_MIGRATION_VERSION = "20261218.1"; // C4 Phase B default-deny and audit guard

    private static final List<String> CRM_CORE_TABLES = List.of(
            "crm_accounts", "crm_contacts", "crm_leads", "crm_pipelines",
            "crm_pipeline_stages", "crm_opportunities", "crm_opportunity_stage_history",
            "crm_activities", "crm_timeline_events", "crm_import_jobs",
            "crm_custom_field_definitions");
    private static final List<String> CRM_COMPLETION_TABLES = List.of(
            "crm_import_files", "crm_import_errors", "crm_custom_field_values");
    private static final List<String> CRM_G2_TABLES = List.of("crm_idempotency_records");
    private static final List<String> CRM_TASKS_TABLES = List.of("crm_tasks");
    private static final List<String> CRM_NOTES_TABLES = List.of("crm_notes");
    private static final List<String> CRM_G1_REMAINING_TABLES = List.of(
            "crm_assignments", "crm_transfers", "crm_audit_logs", "crm_reports",
            "crm_phone_numbers", "crm_contact_lookup_index");
    private static final List<String> CRM_G1_EXTENSION_TABLES = List.of(
            "crm_tasks", "crm_assignments", "crm_transfers", "crm_notes",
            "crm_audit_logs", "crm_reports", "crm_phone_numbers", "crm_contact_lookup_index");
    private static final List<String> CRM_TAGS_TABLES = List.of("crm_tags", "crm_tag_assignments");
    private static final List<String> CRM_CUSTOMER_MASTER_TABLES = List.of(
            "crm_account_addresses", "crm_account_identifiers", "crm_account_relationships",
            "crm_account_status_history", "crm_account_merge_history");
    private static final List<String> CRM_CONTACT_RELATIONSHIP_TABLES = List.of(
            "crm_contact_relationship_roles", "crm_contact_account_relationships",
            "crm_contact_relationship_history", "crm_contact_ownership_history");
    private static final List<String> CRM_ADDRESS_COMMUNICATION_TABLES = List.of(
            "crm_party_addresses", "crm_party_address_history",
            "crm_communication_policies", "crm_communication_methods",
            "crm_communication_method_history");
    private static final List<String> CRM_008B_NEW_TABLES = List.of(
            "crm_sales_teams", "crm_team_memberships",
            "crm_queues", "crm_queue_memberships",
            "crm_territories", "crm_territory_closure", "crm_territory_assignments",
            "crm_assignment_rules", "crm_assignment_rule_versions",
            "crm_ownership_history", "crm_transfer_requests", "crm_transfer_steps",
            "crm_assignment_rule_counters");
    private static final List<String> CRM_009_NEW_TABLES = List.of(
            "crm_integration_requests", "crm_integration_outbox", "crm_integration_decisions",
            "crm_integration_command_executions", "crm_integration_command_artifacts");
    private static final List<String> CRM_010_NEW_TABLES = List.of(
            "crm_customer_scores", "crm_customer_score_history", "crm_scoring_models",
            "crm_customer_segments", "crm_segment_memberships", "crm_next_best_actions");
    private static final List<String> CRM_CASES_TABLES = List.of("crm_cases");
    private static final List<String> CRM_EMAIL_LOGS_TABLES = List.of("crm_email_logs");
    private static final List<String> CRM_CALL_EVENT_TABLES = List.of("crm_call_events");
    private static final List<String> CRM_COLLABORATION_TABLES = List.of(
            "crm_entity_participants", "crm_event_outbox");
    private static final List<String> CRM_OWNERSHIP_MGMT_TABLES = List.of(
            "crm_shift_templates", "crm_shift_assignments",
            "crm_staff_availability", "crm_staff_skills",
            "crm_capacity_plans", "crm_workload_assignments", "crm_service_assignments");

    @BeforeAll
    static void requirePostgreSql() {
        boolean postgresAvailable;
        postgresAvailable = Crm009TestEnvironment.requirePostgreSqlDirectOrSkip("testClassName");
        Assumptions.assumeTrue(postgresAvailable,
                "PostgreSQL Direct is not available — skipping CrmPostgresMigrationTest. " +
                        "Run with PostgreSQL Direct to exercise PostgreSQL migrations.");
        MigrationTestSchemaSupport.ensureDatabase(
                System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"),
                System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
    }

    @Test
    void upgradesExistingPlatformThroughCrmRbacAndCompletion() {
        Flyway baseline = flyway(MigrationVersion.fromVersion(MAIN_SCHEMA_VERSION));
        baseline.clean();
        baseline.migrate();
        JdbcTemplate jdbc = jdbc();
        assertThat(latestVersion(jdbc)).isEqualTo(MAIN_SCHEMA_VERSION);
        assertThat(existingTables(jdbc)).doesNotContainAnyElementsOf(allCrmTables());

        Flyway upgrade = flyway(null);
        assertThat(Arrays.stream(upgrade.info().pending()).map(MigrationInfo::getVersion))
                .containsExactly(
                        MigrationVersion.fromVersion(CRM_CORE_VERSION),
                        MigrationVersion.fromVersion(RECONCILER_VERSION),
                        MigrationVersion.fromVersion(CRM_COMPLETION_VERSION),
                        MigrationVersion.fromVersion(TENANT_QUOTA_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_CHANGE_EVENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(CRM_PIPELINE_VERSION_COLUMN),
                        MigrationVersion.fromVersion(CRM_TASKS_VERSION),
                        MigrationVersion.fromVersion(CRM_NOTES_VERSION),
                        MigrationVersion.fromVersion(CRM_TAGS_VERSION),
                        MigrationVersion.fromVersion(CRM_CUSTOMER_MASTER_VERSION),
                        MigrationVersion.fromVersion(CRM_CONTACT_RELATIONSHIP_VERSION),
                        MigrationVersion.fromVersion(CRM_CONTACT_RELATIONSHIP_RBAC_VERSION),
                        MigrationVersion.fromVersion(CRM_TIMELINE_TENANT_LIFECYCLE_VERSION),
                        MigrationVersion.fromVersion(BUSINESS_PROCESS_BACKBONE_VERSION),
                        MigrationVersion.fromVersion(BUSINESS_PROCESS_RBAC_VERSION),
                        MigrationVersion.fromVersion(CRM_G1_EXTENSION_VERSION),
                        MigrationVersion.fromVersion(CRM_ADDRESS_COMMUNICATION_VERSION),
                        MigrationVersion.fromVersion(CRM_ADDRESS_COMMUNICATION_RBAC_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_G1_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_TAGS_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_CONTACT_REL_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_SALES_TEAMS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_QUEUES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TERRITORIES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TRANSFER_REQUESTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_OWNER_COLUMNS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_COUNTERS_VERSION),
                        MigrationVersion.fromVersion(CRM_009_INTEGRATION_VERSION),
                        MigrationVersion.fromVersion(CRM_009_COMMAND_EXECUTIONS_VERSION),
                        MigrationVersion.fromVersion(CRM_009_COMMAND_ARTIFACTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TEAM_MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_010_INTELLIGENCE_VERSION),
                        MigrationVersion.fromVersion(CRM_010_SCORING_MODELS_VERSION),
                        MigrationVersion.fromVersion(CRM_RLS_ENABLE_VERSION),
                        MigrationVersion.fromVersion(CRM_RLS_RE_ENABLE_VERSION),
                        MigrationVersion.fromVersion(CRM_RECONCILE_CUSTOM_FIELD_VERSION),
                        MigrationVersion.fromVersion(CRM_SHIFT_TEMPLATES_VERSION),
                        MigrationVersion.fromVersion(CRM_SHIFT_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_STAFF_AVAILABILITY_VERSION),
                        MigrationVersion.fromVersion(CRM_STAFF_SKILLS_VERSION),
                        MigrationVersion.fromVersion(CRM_CAPACITY_PLANS_VERSION),
                        MigrationVersion.fromVersion(CRM_WORKLOAD_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_SERVICE_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_CASES_VERSION),
                        MigrationVersion.fromVersion(CRM_EMAIL_LOGS_VERSION),
                        MigrationVersion.fromVersion(CRM_REPORTING_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_PORTAL_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_EXECUTIVE_HEALTH_VERSION),
                        MigrationVersion.fromVersion(CRM_GRANT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_SEED_DEFAULT_PIPELINE_VERSION),
                        MigrationVersion.fromVersion(CRM_CASE_INSENSITIVE_TAG_INDEX_VERSION),
                        MigrationVersion.fromVersion(CRM_ACTIVITY_RESULT_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_TABLES_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_COLUMNS_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_RLS_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_ADMIN_SEED_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_MODULE_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_MODULE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_KPI_ENGINE_VERSION),
                        MigrationVersion.fromVersion(MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_DECISION_RISK_ISSUE_VERSION),
                        MigrationVersion.fromVersion(MGMT_PHASE_BC_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_COMMAND_CENTER_VERSION),
                        MigrationVersion.fromVersion(MGMT_COMMAND_CENTER_CAPS_VERSION),
                        MigrationVersion.fromVersion(MGMT_SLA_FIELDS_VERSION),
                        MigrationVersion.fromVersion(MGMT_ALERT_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(MGMT_AUDIT_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_ENGINE_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_SOD_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_STEP_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(AI_MODULE_VERSION),
                        MigrationVersion.fromVersion(AI_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(FINANCE_MODULE_VERSION),
                        MigrationVersion.fromVersion(FINANCE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(ANALYTICS_MODULE_VERSION),
                        MigrationVersion.fromVersion(ANALYTICS_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(TENANT_DOMAINS_VERSION),
                        MigrationVersion.fromVersion(DROP_ENTITLEMENT_CACHE_VERSION),
                        MigrationVersion.fromVersion(DOMAIN_MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(GOVERNANCE_CONFIGURATIONS_VERSION),
                        MigrationVersion.fromVersion(GOV_CONFIG_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(GOV_CONFIG_RLS_VERSION),
                        MigrationVersion.fromVersion(CONTRACT_MGMT_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(REGISTER_WEBSITES_MODULE_VERSION),
                        MigrationVersion.fromVersion(CREATE_WEBSITES_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_WEBSITES_RLS_VERSION),
                        MigrationVersion.fromVersion(CREATE_COMMERCE_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_COMMERCE_RLS_VERSION),
                        MigrationVersion.fromVersion(CREATE_ERP_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_ERP_RLS_VERSION),
                        MigrationVersion.fromVersion(HR_EMPLOYEES_VERSION),
                        MigrationVersion.fromVersion(COMMERCE_ORDER_SEQUENCES_VERSION),
                        MigrationVersion.fromVersion(SEED_RBAC_ROLE_TEMPLATES_VERSION),
                        MigrationVersion.fromVersion(CORRECT_RBAC_TEMPLATE_CAPS_VERSION),
                        MigrationVersion.fromVersion(RECONCILE_IDEMPOTENCY_CART_INVARIANT_VERSION),
                        MigrationVersion.fromVersion(RBAC_EXACT_MATRIX_PROVENANCE_VERSION),
                        MigrationVersion.fromVersion(COMMERCE_FINANCE_LINKAGE_VERSION),
                        MigrationVersion.fromVersion(RBAC_EXACT_MATRIX_9_OF_9_VERSION),
                        MigrationVersion.fromVersion(ADMIN_CAPABILITY_INVARIANT_VERSION),
                        MigrationVersion.fromVersion(CALLER_IDENTIFICATION_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_TABLE_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_RLS_FORCE_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_RLS_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_INTEGRITY_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_OUTBOX_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(CONTACTS_FORCE_RLS_VERSION),
                        MigrationVersion.fromVersion(PARTICIPANT_ROLE_EXCLUSIVITY_VERSION),
                        MigrationVersion.fromVersion(OWNER_EMAIL_CANONICALIZATION_VERSION),
                        MigrationVersion.fromVersion(SCP_APPLICATIONS_CATALOG_VERSION),
                        MigrationVersion.fromVersion(SCP_PRODUCTS_PLAN_VERSIONS_VERSION),
                        MigrationVersion.fromVersion(SCP_SUBSCRIPTION_ITEMS_VERSION),
                        MigrationVersion.fromVersion(SCP_PRICES_COUNTRY_CURRENCIES_VERSION),
                        MigrationVersion.fromVersion(SCP_LIFECYCLE_PROVISIONING_VERSION),
                        MigrationVersion.fromVersion(SCP_USAGE_METERING_RBAC_VERSION),
                        MigrationVersion.fromVersion(CAPABILITY_CODE_CANONICALIZATION_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_IDENTITY_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_DEFINITION_GRAPH_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_WORK_ITEMS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_RUNTIME_CONTEXT_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_SLA_INCIDENTS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_EVENTS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_BREAK_GLASS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_PRODUCTION_RECONCILIATION_VERSION),
                        MigrationVersion.fromVersion(HRM_PLATFORM_PREREQUISITES_VERSION),
                        MigrationVersion.fromVersion(HR_PERSON_IDENTITY_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(EMPLOYMENT_EXPANSION_VERSION),
                        MigrationVersion.fromVersion(STRUCTURE_VERSIONING_VERSION),
                        MigrationVersion.fromVersion(ASSIGNMENT_TEMPORAL_GUARDS_VERSION),
                        MigrationVersion.fromVersion(HR_RLS_HARDENING_VERSION),
                        MigrationVersion.fromVersion(HR_MIGRATION_REVIEW_ITEMS_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_ORCHESTRATION_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_PLAN_CONFORMANCE_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_FIX_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_IDEMPOTENCY_FIX_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_MGR_FIX_VERSION),
                        MigrationVersion.fromVersion(WS3_WS4_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(EMPLOYMENT_JURISDICTION_PERIODS_VERSION),
                        MigrationVersion.fromVersion(HR_AUDIT_OUTBOX_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(HR_AUDIT_DELIVERY_CLAIM_VERSION),
                        MigrationVersion.fromVersion(HR_CONTRACT_COMPENSATION_VERSION),
                        MigrationVersion.fromVersion(HRM_V2_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(Y2_G0_IDENTITY_RECONCILIATION_VERSION),
                        MigrationVersion.fromVersion(WF_NOTIFICATION_DEDUP_VERSION),
                        MigrationVersion.fromVersion(SCP_MULTIPLICITY_MODEL_B_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_INCIDENT_OPTIMISTIC_LOCK_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_SLA_CANCELLATION_VERSION),
                        MigrationVersion.fromVersion(R1_MODULE_ENTITLEMENT_POLICY_VERSION),
                        MigrationVersion.fromVersion(R1_ATTACHMENTS_EXTERNAL_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R1_JOURNEY_TIME_GOVERNANCE_VERSION),
                        MigrationVersion.fromVersion(R2_NOTIFICATION_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R2_EXTERNAL_PORTAL_FEEDBACK_VERSION),
                        MigrationVersion.fromVersion(R2_ANALYTICS_PROJECTIONS_VERSION),
                        MigrationVersion.fromVersion(R0C13_BILLING_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R0C13_VERIFIED_WEBHOOK_VERSION),
                        MigrationVersion.fromVersion(R0C13_G07_PROVIDER_UNAVAILABLE_VERSION),
                        MigrationVersion.fromVersion(PATH_B_G1B_CATALOG_LIFECYCLE_VERSION),
                        MigrationVersion.fromVersion(T7_IDEMPOTENCY_NULLS_NOT_DISTINCT_VERSION),
                        MigrationVersion.fromVersion(HR_G1_RECRUITMENT_ONBOARDING_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G1_RLS_POLICIES_VERSION),
                        MigrationVersion.fromVersion(HR_G1_ONBOARDING_TEMPLATE_SEED_VERSION),
                        MigrationVersion.fromVersion(T7_OFFER_APPROVAL_CORRELATION_VERSION),
                        MigrationVersion.fromVersion(T8_HIRE_CONVERSION_VERSION),
                        MigrationVersion.fromVersion(T9_GOVERNED_ONBOARDING_VERSION),
                        MigrationVersion.fromVersion(T10_CANDIDATE_SELF_SERVICE_VERSION),
                        MigrationVersion.fromVersion(PROJECT_OWNER_GLOBAL_PERMISSIONS_VERSION),
                        MigrationVersion.fromVersion(HR_G1_OPERATOR_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_TIME_ATTENDANCE_LEAVE_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G2_RLS_POLICIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_SEED_LEAVE_TYPES_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_SCHEDULING_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G2_ATTENDANCE_EVENTS_LEDGER_VERSION),
                        MigrationVersion.fromVersion(HR_G2_WORKFLOW_LINKAGE_VERSION),
                        MigrationVersion.fromVersion(HR_G2_IDEMPOTENCY_CONSTRAINT_VERSION),
                        MigrationVersion.fromVersion(HR_G2_LEAVE_STATE_CANONICAL_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(HR_G2_FAIL_CLOSED_RLS_REPAIR_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_RESOURCE_ENTITLEMENTS_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_OPERATING_UNITS_VERSION),
                        MigrationVersion.fromVersion(UAC_OVERRIDES_RELATIONSHIPS_EVENTS_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_MEMBERSHIPS_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_ROLE_METADATA_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_ROLES_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_OWNER_BOOTSTRAP_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_OWNER_EXECUTIVE_ADMIN_VERSION),
                        MigrationVersion.fromVersion(UAC_EFFECTIVE_PERMISSION_PROJECTION_VERSION),
                        MigrationVersion.fromVersion(UAC_PROTECTED_ROLES_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(UAC_CAPABILITY_METADATA_AUTHZ_VERSION),
                        MigrationVersion.fromVersion(UAC_PROJECTION_INDEXES_VERSION),
                        MigrationVersion.fromVersion(UAC_ADMIN_AUDIT_BACKFILL_GUARD_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_GOALS_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_REVIEWS_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(PARTNER_PRINCIPAL_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(PARTNER_REFERENCE_INTEGRITY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_MEMBERSHIP_ADMIN_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_TENANT_BINDING_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_DELEGATION_GRANT_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(TENANT_USERNAME_VERSION),
                        MigrationVersion.fromVersion(PARTNER_RECOVERY_SAFETY_VERSION),
                        MigrationVersion.fromVersion(DYNAMIC_APPLICATION_IAM_REGISTRY_VERSION),
                        // TEST_ALIGNMENT_REASON: R0C13 G07 follows Users Phase 5 with the forward-only 20261005.2 capability seed.
                        // TEST_ALIGNMENT_REASON: Users Phase 7 extends the effective access
                        // explanation model with the forward-only 20261006.1 migration.
                        MigrationVersion.fromVersion(R0C13_G07_OPERATOR_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(USERS_PHASE7_EFFECTIVE_ACCESS_EXPLANATION_VERSION),
                        MigrationVersion.fromVersion(HR_G4_PAYROLL_SNAPSHOT_VERSION),
                        MigrationVersion.fromVersion(USERS_MODULE_IAM_PROVISIONING_VERSION),
                        MigrationVersion.fromVersion(CRM_ACCOUNTS_RLS_HARDENING_VERSION),
                        MigrationVersion.fromVersion(HRM_G4_CANONICAL_OWNER_PAYROLL_VIEW_VERSION),
                        MigrationVersion.fromVersion(PUBLIC_USERS_FAIL_CLOSED_TENANT_RLS_VERSION),
                        MigrationVersion.fromVersion(PRE_AUTH_TENANT_RESOLVER_VERSION),
                        MigrationVersion.fromVersion(USERS_RUNTIME_ROLE_TENANT_POLICY_VERSION),
                        MigrationVersion.fromVersion(SUPABASE_DATA_API_DEFAULT_DENY_VERSION),
                        MigrationVersion.fromVersion(POST_BASELINE_CRM_RLS_VERSION),
                        MigrationVersion.fromVersion(POST_BASELINE_CRM_FAIL_CLOSED_RLS_VERSION),
                        MigrationVersion.fromVersion(RLS_FORENSIC_FUNCTION_HARDENING_VERSION),
                        MigrationVersion.fromVersion(ROLE_TEMPLATE_MATRIX_REVALIDATION_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_RLS_VERSION),
                        MigrationVersion.fromVersion(TENANT_OWNED_BUSINESS_DATA_FAIL_CLOSED_RLS_VERSION),
                        MigrationVersion.fromVersion(TENANT_POLICY_FORENSIC_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(EXTERNAL_ACTION_PREAUTH_TOKEN_INDEX_VERSION),
                        MigrationVersion.fromVersion(D6_T2_BATCH2_RLS_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_ACL_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_RUNTIME_GRANTS_VERSION),
                        MigrationVersion.fromVersion(D6_T2_RUNTIME_GRANTS_VERSION),
                        MigrationVersion.fromVersion(MIGRATOR_SEPARATION_ROLE_VERSION),
                        MigrationVersion.fromVersion(MIGRATOR_OWNERSHIP_RUNTIME_ACL_VERSION),
                        MigrationVersion.fromVersion("20261103.3"), // append-only ledger runtime ACL
                        MigrationVersion.fromVersion("20261104.1"), // login tenant index transfer consistency
                        MigrationVersion.fromVersion("20261104.2"), // CRM FORCE RLS
                        MigrationVersion.fromVersion("20261105.1"), // callback replay runtime ACL
                        MigrationVersion.fromVersion("20261105.2"), // pre-auth pointer runtime ACL
                        MigrationVersion.fromVersion("20261105.3"), // existing composite subscription FK migration
                        MigrationVersion.fromVersion("20261107.1"), // forward-only NO ACTION child FK policy
                        MigrationVersion.fromVersion("20261111.1"), // P0 service_callback_replay RLS closure
                        MigrationVersion.fromVersion("20261113.1"), // C4-TOKEN-01 external action token pointer rotation fix
                        MigrationVersion.fromVersion("20261115.1"), // platform_audit_logs append-only runtime ACL (S9/S10)
                        MigrationVersion.fromVersion("20261116.1"), // WS6 global hostname uniqueness index
                        MigrationVersion.fromVersion("20261116.2"), // platform subscription-owner resolver (S1/S3/S6)
                        MigrationVersion.fromVersion("20261117.1"), // WS7 website tenant-scoped integrity (restored, checksum-certified)
                        MigrationVersion.fromVersion("20261117.2"), // platform_subscription_owners runtime grants
                        MigrationVersion.fromVersion("20261118.1"), // tenants control-plane ACL (G1/C4 PR-2 P0-1, ORDER 11)
                        MigrationVersion.fromVersion("20261118.2"), // access_capabilities control-plane ACL
                        MigrationVersion.fromVersion("20261124.1"), // forward-only G1 migration
                        MigrationVersion.fromVersion("20261124.2"), // forward-only G1 migration
                        MigrationVersion.fromVersion("20261124.3"), // WS7 referential integrity completion
                        MigrationVersion.fromVersion("20261214.1"), // C4-ACL-01 reference catalog ACL
                        MigrationVersion.fromVersion("20261215.1"), // C4-ACL-02 protected roles and usage metrics
                        MigrationVersion.fromVersion("20261215.2"), // C4-ACL-03 subscription owner integrity
                        MigrationVersion.fromVersion("20261216.1"), // C4 B01 authentication index integrity
                        MigrationVersion.fromVersion("20261217.1"), // C4 B01 historical login index backfill
                        MigrationVersion.fromVersion("20261217.2"), // C4 B02A reference catalog and cascade ACL
                         MigrationVersion.fromVersion("20261217.3"), // C4 B02B signed administrative write guard
                        MigrationVersion.fromVersion(LATEST_MIGRATION_VERSION)); // C4 B02B signed administrative write guard // C4 B02A reference catalog and cascade ACL (20261217.2)
        upgrade.migrate();
        upgrade.validate();
        assertCompletedSchema(jdbc);
    }

    @Test
    void upgradesUnifiedCrmCoreThroughReconciliationAndCompletion() {
        Flyway core = flyway(MigrationVersion.fromVersion(CRM_CORE_VERSION));
        core.clean();
        core.migrate();
        JdbcTemplate jdbc = jdbc();
        assertThat(latestVersion(jdbc)).isEqualTo(CRM_CORE_VERSION);
        assertThat(existingTables(jdbc)).containsExactlyInAnyOrderElementsOf(CRM_CORE_TABLES);
        assertThat(existingTables(jdbc)).doesNotContainAnyElementsOf(CRM_COMPLETION_TABLES);
        assertThat(existingTables(jdbc)).doesNotContainAnyElementsOf(CRM_G2_TABLES);

        Flyway completion = flyway(null);
        assertThat(Arrays.stream(completion.info().pending()).map(MigrationInfo::getVersion))
                .containsExactly(
                        MigrationVersion.fromVersion(RECONCILER_VERSION),
                        MigrationVersion.fromVersion(CRM_COMPLETION_VERSION),
                        MigrationVersion.fromVersion(TENANT_QUOTA_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_CHANGE_EVENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(CRM_PIPELINE_VERSION_COLUMN),
                        MigrationVersion.fromVersion(CRM_TASKS_VERSION),
                        MigrationVersion.fromVersion(CRM_NOTES_VERSION),
                        MigrationVersion.fromVersion(CRM_TAGS_VERSION),
                        MigrationVersion.fromVersion(CRM_CUSTOMER_MASTER_VERSION),
                        MigrationVersion.fromVersion(CRM_CONTACT_RELATIONSHIP_VERSION),
                        MigrationVersion.fromVersion(CRM_CONTACT_RELATIONSHIP_RBAC_VERSION),
                        MigrationVersion.fromVersion(CRM_TIMELINE_TENANT_LIFECYCLE_VERSION),
                        MigrationVersion.fromVersion(BUSINESS_PROCESS_BACKBONE_VERSION),
                        MigrationVersion.fromVersion(BUSINESS_PROCESS_RBAC_VERSION),
                        MigrationVersion.fromVersion(CRM_G1_EXTENSION_VERSION),
                        MigrationVersion.fromVersion(CRM_ADDRESS_COMMUNICATION_VERSION),
                        MigrationVersion.fromVersion(CRM_ADDRESS_COMMUNICATION_RBAC_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_G1_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_TAGS_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_CONTACT_REL_VERSION),
                        MigrationVersion.fromVersion(VENDOR_RECONCILE_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_SALES_TEAMS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_QUEUES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TERRITORIES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_ASSIGNMENT_RULES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TRANSFER_REQUESTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_OWNER_COLUMNS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_COUNTERS_VERSION),
                        MigrationVersion.fromVersion(CRM_009_INTEGRATION_VERSION),
                        MigrationVersion.fromVersion(CRM_009_COMMAND_EXECUTIONS_VERSION),
                        MigrationVersion.fromVersion(CRM_009_COMMAND_ARTIFACTS_VERSION),
                        MigrationVersion.fromVersion(CRM_008B_TEAM_MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_010_INTELLIGENCE_VERSION),
                        MigrationVersion.fromVersion(CRM_010_SCORING_MODELS_VERSION),
                        MigrationVersion.fromVersion(CRM_RLS_ENABLE_VERSION),
                        MigrationVersion.fromVersion(CRM_RLS_RE_ENABLE_VERSION),
                        MigrationVersion.fromVersion(CRM_RECONCILE_CUSTOM_FIELD_VERSION),
                        MigrationVersion.fromVersion(CRM_SHIFT_TEMPLATES_VERSION),
                        MigrationVersion.fromVersion(CRM_SHIFT_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_STAFF_AVAILABILITY_VERSION),
                        MigrationVersion.fromVersion(CRM_STAFF_SKILLS_VERSION),
                        MigrationVersion.fromVersion(CRM_CAPACITY_PLANS_VERSION),
                        MigrationVersion.fromVersion(CRM_WORKLOAD_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_SERVICE_ASSIGNMENTS_VERSION),
                        MigrationVersion.fromVersion(CRM_CASES_VERSION),
                        MigrationVersion.fromVersion(CRM_EMAIL_LOGS_VERSION),
                        MigrationVersion.fromVersion(CRM_REPORTING_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_PORTAL_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_EXECUTIVE_HEALTH_VERSION),
                        MigrationVersion.fromVersion(CRM_GRANT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CRM_SEED_DEFAULT_PIPELINE_VERSION),
                        MigrationVersion.fromVersion(CRM_CASE_INSENSITIVE_TAG_INDEX_VERSION),
                        MigrationVersion.fromVersion(CRM_ACTIVITY_RESULT_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_TABLES_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_COLUMNS_VERSION),
                        MigrationVersion.fromVersion(G7_MOBILE_SYNC_RLS_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_ADMIN_SEED_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_MODULE_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(MISSION_01_MODULE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_KPI_ENGINE_VERSION),
                        MigrationVersion.fromVersion(MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_DECISION_RISK_ISSUE_VERSION),
                        MigrationVersion.fromVersion(MGMT_PHASE_BC_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(MGMT_COMMAND_CENTER_VERSION),
                        MigrationVersion.fromVersion(MGMT_COMMAND_CENTER_CAPS_VERSION),
                        MigrationVersion.fromVersion(MGMT_SLA_FIELDS_VERSION),
                        MigrationVersion.fromVersion(MGMT_ALERT_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(MGMT_AUDIT_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_ENGINE_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_SOD_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_STEP_NULLABLE_VERSION),
                        MigrationVersion.fromVersion(AI_MODULE_VERSION),
                        MigrationVersion.fromVersion(AI_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(FINANCE_MODULE_VERSION),
                        MigrationVersion.fromVersion(FINANCE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(ANALYTICS_MODULE_VERSION),
                        MigrationVersion.fromVersion(ANALYTICS_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(TENANT_DOMAINS_VERSION),
                        MigrationVersion.fromVersion(DROP_ENTITLEMENT_CACHE_VERSION),
                        MigrationVersion.fromVersion(DOMAIN_MGMT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(GOVERNANCE_CONFIGURATIONS_VERSION),
                        MigrationVersion.fromVersion(GOV_CONFIG_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(GOV_CONFIG_RLS_VERSION),
                        MigrationVersion.fromVersion(CONTRACT_MGMT_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(REGISTER_WEBSITES_MODULE_VERSION),
                        MigrationVersion.fromVersion(CREATE_WEBSITES_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_WEBSITES_RLS_VERSION),
                        MigrationVersion.fromVersion(CREATE_COMMERCE_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_COMMERCE_RLS_VERSION),
                        MigrationVersion.fromVersion(CREATE_ERP_TABLES_VERSION),
                        MigrationVersion.fromVersion(ENABLE_ERP_RLS_VERSION),
                        MigrationVersion.fromVersion(HR_EMPLOYEES_VERSION),
                        MigrationVersion.fromVersion(COMMERCE_ORDER_SEQUENCES_VERSION),
                        MigrationVersion.fromVersion(SEED_RBAC_ROLE_TEMPLATES_VERSION),
                        MigrationVersion.fromVersion(CORRECT_RBAC_TEMPLATE_CAPS_VERSION),
                        MigrationVersion.fromVersion(RECONCILE_IDEMPOTENCY_CART_INVARIANT_VERSION),
                        MigrationVersion.fromVersion(RBAC_EXACT_MATRIX_PROVENANCE_VERSION),
                        MigrationVersion.fromVersion(COMMERCE_FINANCE_LINKAGE_VERSION),
                        MigrationVersion.fromVersion(RBAC_EXACT_MATRIX_9_OF_9_VERSION),
                        MigrationVersion.fromVersion(ADMIN_CAPABILITY_INVARIANT_VERSION),
                        MigrationVersion.fromVersion(CALLER_IDENTIFICATION_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_TABLE_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_RLS_FORCE_VERSION),
                        MigrationVersion.fromVersion(CALL_EVENT_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_RLS_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_INTEGRITY_VERSION),
                        MigrationVersion.fromVersion(COLLABORATION_OUTBOX_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(CONTACTS_FORCE_RLS_VERSION),
                        MigrationVersion.fromVersion(PARTICIPANT_ROLE_EXCLUSIVITY_VERSION),
                        MigrationVersion.fromVersion(OWNER_EMAIL_CANONICALIZATION_VERSION),
                        MigrationVersion.fromVersion(SCP_APPLICATIONS_CATALOG_VERSION),
                        MigrationVersion.fromVersion(SCP_PRODUCTS_PLAN_VERSIONS_VERSION),
                        MigrationVersion.fromVersion(SCP_SUBSCRIPTION_ITEMS_VERSION),
                        MigrationVersion.fromVersion(SCP_PRICES_COUNTRY_CURRENCIES_VERSION),
                        MigrationVersion.fromVersion(SCP_LIFECYCLE_PROVISIONING_VERSION),
                        MigrationVersion.fromVersion(SCP_USAGE_METERING_RBAC_VERSION),
                        MigrationVersion.fromVersion(CAPABILITY_CODE_CANONICALIZATION_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_IDENTITY_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_DEFINITION_GRAPH_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_WORK_ITEMS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_RUNTIME_CONTEXT_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_SLA_INCIDENTS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_EVENTS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_BREAK_GLASS_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_PRODUCTION_RECONCILIATION_VERSION),
                        MigrationVersion.fromVersion(HRM_PLATFORM_PREREQUISITES_VERSION),
                        MigrationVersion.fromVersion(HR_PERSON_IDENTITY_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(EMPLOYMENT_EXPANSION_VERSION),
                        MigrationVersion.fromVersion(STRUCTURE_VERSIONING_VERSION),
                        MigrationVersion.fromVersion(ASSIGNMENT_TEMPORAL_GUARDS_VERSION),
                        MigrationVersion.fromVersion(HR_RLS_HARDENING_VERSION),
                        MigrationVersion.fromVersion(HR_MIGRATION_REVIEW_ITEMS_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_ORCHESTRATION_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_PLAN_CONFORMANCE_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_FIX_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_IDEMPOTENCY_FIX_VERSION),
                        MigrationVersion.fromVersion(HR_BACKFILL_MGR_FIX_VERSION),
                        MigrationVersion.fromVersion(WS3_WS4_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(EMPLOYMENT_JURISDICTION_PERIODS_VERSION),
                        MigrationVersion.fromVersion(HR_AUDIT_OUTBOX_IDEMPOTENCY_VERSION),
                        MigrationVersion.fromVersion(HR_AUDIT_DELIVERY_CLAIM_VERSION),
                        MigrationVersion.fromVersion(HR_CONTRACT_COMPENSATION_VERSION),
                        MigrationVersion.fromVersion(HRM_V2_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(Y2_G0_IDENTITY_RECONCILIATION_VERSION),
                        MigrationVersion.fromVersion(WF_NOTIFICATION_DEDUP_VERSION),
                        MigrationVersion.fromVersion(SCP_MULTIPLICITY_MODEL_B_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_INCIDENT_OPTIMISTIC_LOCK_VERSION),
                        MigrationVersion.fromVersion(WORKFLOW_Y2_SLA_CANCELLATION_VERSION),
                        MigrationVersion.fromVersion(R1_MODULE_ENTITLEMENT_POLICY_VERSION),
                        MigrationVersion.fromVersion(R1_ATTACHMENTS_EXTERNAL_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R1_JOURNEY_TIME_GOVERNANCE_VERSION),
                        MigrationVersion.fromVersion(R2_NOTIFICATION_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R2_EXTERNAL_PORTAL_FEEDBACK_VERSION),
                        MigrationVersion.fromVersion(R2_ANALYTICS_PROJECTIONS_VERSION),
                        MigrationVersion.fromVersion(R0C13_BILLING_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(R0C13_VERIFIED_WEBHOOK_VERSION),
                        MigrationVersion.fromVersion(R0C13_G07_PROVIDER_UNAVAILABLE_VERSION),
                        MigrationVersion.fromVersion(PATH_B_G1B_CATALOG_LIFECYCLE_VERSION),
                        MigrationVersion.fromVersion(T7_IDEMPOTENCY_NULLS_NOT_DISTINCT_VERSION),
                        MigrationVersion.fromVersion(HR_G1_RECRUITMENT_ONBOARDING_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G1_RLS_POLICIES_VERSION),
                        MigrationVersion.fromVersion(HR_G1_ONBOARDING_TEMPLATE_SEED_VERSION),
                        MigrationVersion.fromVersion(T7_OFFER_APPROVAL_CORRELATION_VERSION),
                        MigrationVersion.fromVersion(T8_HIRE_CONVERSION_VERSION),
                        MigrationVersion.fromVersion(T9_GOVERNED_ONBOARDING_VERSION),
                        MigrationVersion.fromVersion(T10_CANDIDATE_SELF_SERVICE_VERSION),
                        MigrationVersion.fromVersion(PROJECT_OWNER_GLOBAL_PERMISSIONS_VERSION),
                        MigrationVersion.fromVersion(HR_G1_OPERATOR_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_TIME_ATTENDANCE_LEAVE_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G2_RLS_POLICIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_SEED_LEAVE_TYPES_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(HR_G2_SCHEDULING_SCHEMA_VERSION),
                        MigrationVersion.fromVersion(HR_G2_ATTENDANCE_EVENTS_LEDGER_VERSION),
                        MigrationVersion.fromVersion(HR_G2_WORKFLOW_LINKAGE_VERSION),
                        MigrationVersion.fromVersion(HR_G2_IDEMPOTENCY_CONSTRAINT_VERSION),
                        MigrationVersion.fromVersion(HR_G2_LEAVE_STATE_CANONICAL_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(HR_G2_FAIL_CLOSED_RLS_REPAIR_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_RESOURCE_ENTITLEMENTS_VERSION),
                        MigrationVersion.fromVersion(SUBSCRIPTION_OPERATING_UNITS_VERSION),
                        MigrationVersion.fromVersion(UAC_OVERRIDES_RELATIONSHIPS_EVENTS_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_MEMBERSHIPS_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_ROLE_METADATA_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_IAM_ROLES_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_OWNER_BOOTSTRAP_VERSION),
                        MigrationVersion.fromVersion(PLATFORM_OWNER_EXECUTIVE_ADMIN_VERSION),
                        MigrationVersion.fromVersion(UAC_EFFECTIVE_PERMISSION_PROJECTION_VERSION),
                        MigrationVersion.fromVersion(UAC_PROTECTED_ROLES_REGISTRY_VERSION),
                        MigrationVersion.fromVersion(UAC_CAPABILITY_METADATA_AUTHZ_VERSION),
                        MigrationVersion.fromVersion(UAC_PROJECTION_INDEXES_VERSION),
                        MigrationVersion.fromVersion(UAC_ADMIN_AUDIT_BACKFILL_GUARD_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_GOALS_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_REVIEWS_VERSION),
                        MigrationVersion.fromVersion(HR_G3_PERFORMANCE_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(PARTNER_PRINCIPAL_FOUNDATION_VERSION),
                        MigrationVersion.fromVersion(PARTNER_REFERENCE_INTEGRITY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_MEMBERSHIP_ADMIN_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_TENANT_BINDING_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(PARTNER_DELEGATION_GRANT_BOUNDARY_VERSION),
                        MigrationVersion.fromVersion(TENANT_USERNAME_VERSION),
                        MigrationVersion.fromVersion(PARTNER_RECOVERY_SAFETY_VERSION),
                        MigrationVersion.fromVersion(DYNAMIC_APPLICATION_IAM_REGISTRY_VERSION),
                        // TEST_ALIGNMENT_REASON: keep both exact upgrade ledgers aligned with the repository tail.
                        // TEST_ALIGNMENT_REASON: Users Phase 7 extends the effective access
                        // explanation model with the forward-only 20261006.1 migration.
                        MigrationVersion.fromVersion(R0C13_G07_OPERATOR_CAPABILITIES_VERSION),
                        MigrationVersion.fromVersion(USERS_PHASE7_EFFECTIVE_ACCESS_EXPLANATION_VERSION),
                        MigrationVersion.fromVersion(HR_G4_PAYROLL_SNAPSHOT_VERSION),
                        MigrationVersion.fromVersion(USERS_MODULE_IAM_PROVISIONING_VERSION),
                        MigrationVersion.fromVersion(CRM_ACCOUNTS_RLS_HARDENING_VERSION),
                        MigrationVersion.fromVersion(HRM_G4_CANONICAL_OWNER_PAYROLL_VIEW_VERSION),
                        MigrationVersion.fromVersion(PUBLIC_USERS_FAIL_CLOSED_TENANT_RLS_VERSION),
                        MigrationVersion.fromVersion(PRE_AUTH_TENANT_RESOLVER_VERSION),
                        MigrationVersion.fromVersion(USERS_RUNTIME_ROLE_TENANT_POLICY_VERSION),
                        MigrationVersion.fromVersion(SUPABASE_DATA_API_DEFAULT_DENY_VERSION),
                        MigrationVersion.fromVersion(POST_BASELINE_CRM_RLS_VERSION),
                        MigrationVersion.fromVersion(POST_BASELINE_CRM_FAIL_CLOSED_RLS_VERSION),
                        MigrationVersion.fromVersion(RLS_FORENSIC_FUNCTION_HARDENING_VERSION),
                        MigrationVersion.fromVersion(ROLE_TEMPLATE_MATRIX_REVALIDATION_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_RLS_VERSION),
                        MigrationVersion.fromVersion(TENANT_OWNED_BUSINESS_DATA_FAIL_CLOSED_RLS_VERSION),
                        MigrationVersion.fromVersion(TENANT_POLICY_FORENSIC_ALIGNMENT_VERSION),
                        MigrationVersion.fromVersion(EXTERNAL_ACTION_PREAUTH_TOKEN_INDEX_VERSION),
                        MigrationVersion.fromVersion(D6_T2_BATCH2_RLS_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_ACL_VERSION),
                        MigrationVersion.fromVersion(D6_AUTH_TOKEN_RUNTIME_GRANTS_VERSION),
                        MigrationVersion.fromVersion(D6_T2_RUNTIME_GRANTS_VERSION),
                        MigrationVersion.fromVersion(MIGRATOR_SEPARATION_ROLE_VERSION),
                        MigrationVersion.fromVersion(MIGRATOR_OWNERSHIP_RUNTIME_ACL_VERSION),
                        MigrationVersion.fromVersion("20261103.3"), // append-only ledger runtime ACL
                        MigrationVersion.fromVersion("20261104.1"), // login tenant index transfer consistency
                        MigrationVersion.fromVersion("20261104.2"), // CRM FORCE RLS
                        MigrationVersion.fromVersion("20261105.1"), // callback replay runtime ACL
                        MigrationVersion.fromVersion("20261105.2"), // pre-auth pointer runtime ACL
                        MigrationVersion.fromVersion("20261105.3"), // existing composite subscription FK migration
                        MigrationVersion.fromVersion("20261107.1"), // forward-only NO ACTION child FK policy
                        MigrationVersion.fromVersion("20261111.1"), // P0 service_callback_replay RLS closure
                        MigrationVersion.fromVersion("20261113.1"), // C4-TOKEN-01 external action token pointer rotation fix
                        MigrationVersion.fromVersion("20261115.1"), // platform_audit_logs append-only runtime ACL (S9/S10)
                        MigrationVersion.fromVersion("20261116.1"), // WS6 global hostname uniqueness index
                        MigrationVersion.fromVersion("20261116.2"), // platform subscription-owner resolver (S1/S3/S6)
                        MigrationVersion.fromVersion("20261117.1"), // WS7 website tenant-scoped integrity (restored, checksum-certified)
                        MigrationVersion.fromVersion("20261117.2"), // platform_subscription_owners runtime grants
                        MigrationVersion.fromVersion("20261118.1"), // tenants control-plane ACL (G1/C4 PR-2 P0-1, ORDER 11)
                        MigrationVersion.fromVersion("20261118.2"), // access_capabilities control-plane ACL
                        MigrationVersion.fromVersion("20261124.1"), // forward-only G1 migration
                        MigrationVersion.fromVersion("20261124.2"), // forward-only G1 migration
                        MigrationVersion.fromVersion("20261124.3"), // WS7 referential integrity completion
                        MigrationVersion.fromVersion("20261214.1"), // C4-ACL-01 reference catalog ACL
                        MigrationVersion.fromVersion("20261215.1"), // C4-ACL-02 protected roles and usage metrics
                        MigrationVersion.fromVersion("20261215.2"), // C4-ACL-03 subscription owner integrity
                        MigrationVersion.fromVersion("20261216.1"), // C4 B01 authentication index integrity
                        MigrationVersion.fromVersion("20261217.1"), // C4 B01 historical login index backfill
                        MigrationVersion.fromVersion("20261217.2"), // C4 B02A reference catalog and cascade ACL
                         MigrationVersion.fromVersion("20261217.3"), // C4 B02B signed administrative write guard
                        MigrationVersion.fromVersion(LATEST_MIGRATION_VERSION)); // C4 B02B signed administrative write guard
        completion.migrate();
        completion.validate();
        assertCompletedSchema(jdbc);
    }

    @Test
    void installsCompletedCrmOnCleanPostgresDatabase() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();
        flyway.validate();
        assertCompletedSchema(jdbc());
    }

    @Test
    void jsonbColumnsHaveExactPostgresCatalogValues() {
        Flyway flyway = flyway(null);
        flyway.clean();
        flyway.migrate();
        flyway.validate();
        JdbcTemplate jdbc = jdbc();
        String[][] jsonbColumns = {
                {"crm_team_memberships", "metadata", "NO"},
                {"crm_territories", "rule_definition", "NO"},
                {"crm_assignment_rule_versions", "match_conditions", "NO"},
                {"crm_assignments", "workflow_result", "YES"},
                {"crm_transfer_requests", "record_ids", "NO"},
        };
        for (String[] entry : jsonbColumns) {
            String table = entry[0];
            String column = entry[1];
            String expectedNullable = entry[2];
            Long dataTypeCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                            "AND table_name=? AND column_name=? AND data_type='jsonb'",
                    Long.class, table, column);
            assertThat(dataTypeCount).as("%s.%s data_type must be 'jsonb'", table, column).isEqualTo(1L);
            Long udtNameCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                            "AND table_name=? AND column_name=? AND udt_name='jsonb'",
                    Long.class, table, column);
            assertThat(udtNameCount).as("%s.%s udt_name must be 'jsonb'", table, column).isEqualTo(1L);
            Long nullableCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                            "AND table_name=? AND column_name=? AND is_nullable=?",
                    Long.class, table, column, expectedNullable);
            assertThat(nullableCount).as("%s.%s is_nullable must be %s", table, column, expectedNullable).isEqualTo(1L);
        }
    }

    private void assertCompletedSchema(JdbcTemplate jdbc) {
        assertMigration(jdbc, CRM_CORE_VERSION, "SQL", "create unified crm core");
        assertMigration(jdbc, RECONCILER_VERSION, "SQL", "reconcile admin role and capabilities");
        assertMigration(jdbc, CRM_COMPLETION_VERSION, "SQL", "complete crm imports custom fields");
        assertMigration(jdbc, TENANT_QUOTA_VERSION, "SQL", "create tenant quota");
        assertMigration(jdbc, SUBSCRIPTION_CHANGE_EVENTS_VERSION, "SQL", "create subscription change events");
        assertMigration(jdbc, CRM_IDEMPOTENCY_VERSION, "SQL", "create crm idempotency records");
        assertMigration(jdbc, CRM_PIPELINE_VERSION_COLUMN, "SQL", "add pipeline version column");
        assertMigration(jdbc, CRM_TASKS_VERSION, "SQL", "create crm tasks");
        assertMigration(jdbc, CRM_NOTES_VERSION, "SQL", "create crm notes");
        assertMigration(jdbc, CRM_TAGS_VERSION, "SQL", "create crm tags");
        assertMigration(jdbc, CRM_CUSTOMER_MASTER_VERSION, "SQL", "crm enterprise account customer master");
        assertMigration(jdbc, CRM_CONTACT_RELATIONSHIP_VERSION, "SQL", "crm contact relationship model");
        assertMigration(jdbc, CRM_CONTACT_RELATIONSHIP_RBAC_VERSION, "SQL", "crm contact relationship capabilities");
        assertMigration(jdbc, CRM_TIMELINE_TENANT_LIFECYCLE_VERSION, "SQL", "crm timeline tenant lifecycle");
        assertMigration(jdbc, BUSINESS_PROCESS_BACKBONE_VERSION, "SQL", "create business process e2e backbone");
        assertMigration(jdbc, BUSINESS_PROCESS_RBAC_VERSION, "SQL", "grant business process capabilities");
        assertMigration(jdbc, CRM_G1_EXTENSION_VERSION, "SQL", "create crm g1 extension tables");
        assertMigration(jdbc, CRM_ADDRESS_COMMUNICATION_VERSION, "SQL", "crm addresses communication methods");
        assertMigration(jdbc, CRM_ADDRESS_COMMUNICATION_RBAC_VERSION, "SQL", "crm addresses communication capabilities");
        assertMigration(jdbc, VENDOR_RECONCILE_G1_VERSION, "SQL", "reconcile crm g1 after baseline gap");
        assertMigration(jdbc, VENDOR_RECONCILE_TAGS_VERSION, "SQL", "reconcile crm tags after baseline gap");
        assertMigration(jdbc, VENDOR_RECONCILE_CONTACT_REL_VERSION, "SQL", "reconcile crm contact relationship model after baseline gap");
        assertMigration(jdbc, VENDOR_RECONCILE_IDEMPOTENCY_VERSION, "SQL", "reconcile crm idempotency records after baseline gap");
        assertMigration(jdbc, CRM_008B_SALES_TEAMS_VERSION, "SQL", "create crm sales teams");
        assertMigration(jdbc, CRM_008B_QUEUES_VERSION, "SQL", "create crm queues");
        assertMigration(jdbc, CRM_008B_TERRITORIES_VERSION, "SQL", "create crm territories");
        assertMigration(jdbc, CRM_008B_ASSIGNMENT_RULES_VERSION, "SQL", "create crm assignment rules");
        assertMigration(jdbc, CRM_008B_ASSIGNMENTS_VERSION, "SQL", "upgrade crm assignments and create ownership history");
        assertMigration(jdbc, CRM_008B_TRANSFER_REQUESTS_VERSION, "SQL", "create crm transfer requests");
        assertMigration(jdbc, CRM_008B_OWNER_COLUMNS_VERSION, "SQL", "add owner team queue columns");
        assertMigration(jdbc, CRM_008B_CAPABILITIES_VERSION, "SQL", "seed crm ownership capabilities");
        assertMigration(jdbc, CRM_008B_COUNTERS_VERSION, "SQL", "create crm assignment rule counters");
        assertMigration(jdbc, CRM_009_INTEGRATION_VERSION, "SQL", "create crm integration requests");
        assertMigration(jdbc, CRM_009_COMMAND_EXECUTIONS_VERSION, "SQL", "create crm command executions ledger");
        assertMigration(jdbc, CRM_009_COMMAND_ARTIFACTS_VERSION, "SQL", "create crm command artifacts");
        assertMigration(jdbc, CRM_010_INTELLIGENCE_VERSION, "SQL", "create crm customer intelligence");
        assertMigration(jdbc, CRM_010_SCORING_MODELS_VERSION, "SQL", "seed default scoring models");
        assertMigration(jdbc, CRM_RLS_ENABLE_VERSION, "SQL", "enable crm row level security");
        assertMigration(jdbc, CRM_RECONCILE_CUSTOM_FIELD_VERSION, "SQL", "reconcile crm custom field and pipeline audit columns");
        assertMigration(jdbc, CRM_SHIFT_TEMPLATES_VERSION, "SQL", "create crm shift templates");
        assertMigration(jdbc, CRM_SHIFT_ASSIGNMENTS_VERSION, "SQL", "create crm shift assignments");
        assertMigration(jdbc, CRM_STAFF_AVAILABILITY_VERSION, "SQL", "create crm staff availability");
        assertMigration(jdbc, CRM_STAFF_SKILLS_VERSION, "SQL", "create crm staff skills");
        assertMigration(jdbc, CRM_CAPACITY_PLANS_VERSION, "SQL", "create crm capacity plans");
        assertMigration(jdbc, CRM_WORKLOAD_ASSIGNMENTS_VERSION, "SQL", "create crm workload assignments");
        assertMigration(jdbc, CRM_SERVICE_ASSIGNMENTS_VERSION, "SQL", "create crm service assignments");
        assertMigration(jdbc, CRM_CASES_VERSION, "SQL", "create crm cases");
        assertMigration(jdbc, CRM_EMAIL_LOGS_VERSION, "SQL", "create crm email logs");
        assertMigration(jdbc, CRM_REPORTING_CAPABILITIES_VERSION, "SQL", "create crm reporting capabilities");
        assertMigration(jdbc, CRM_PORTAL_CAPABILITIES_VERSION, "SQL", "create crm portal capabilities");
        assertMigration(jdbc, CRM_EXECUTIVE_HEALTH_VERSION, "SQL", "seed executive health capabilities");
        assertMigration(jdbc, CRM_GRANT_CAPABILITIES_VERSION, "SQL", "grant crm capabilities to non admin roles");
        assertMigration(jdbc, CRM_SEED_DEFAULT_PIPELINE_VERSION, "SQL", "seed default pipeline and accounts");
        assertMigration(jdbc, CRM_CASE_INSENSITIVE_TAG_INDEX_VERSION, "SQL", "add case insensitive tag unique index");
        assertMigration(jdbc, CRM_ACTIVITY_RESULT_VERSION, "SQL", "add activity result column and related type check");
        assertMigration(jdbc, G7_MOBILE_SYNC_TABLES_VERSION, "SQL", "create mobile sync tables");
        assertMigration(jdbc, G7_MOBILE_SYNC_COLUMNS_VERSION, "SQL", "add sync columns to crm entities");
        assertMigration(jdbc, G7_MOBILE_SYNC_RLS_VERSION, "SQL", "force rls mobile sync tables");
        assertMigration(jdbc, MISSION_01_ADMIN_SEED_VERSION, "SQL", "seed control plane admin and capabilities");
        assertMigration(jdbc, MISSION_01_MODULE_REGISTRY_VERSION, "SQL", "create module registry");
        assertMigration(jdbc, MISSION_01_MODULE_CAPABILITIES_VERSION, "SQL", "create module capabilities and plan entitlements");
        assertMigration(jdbc, MGMT_KPI_ENGINE_VERSION, "SQL", "create senior management kpi engine");
        assertMigration(jdbc, MGMT_CAPABILITIES_VERSION, "SQL", "add executive management capabilities");
        assertMigration(jdbc, MGMT_DECISION_RISK_ISSUE_VERSION, "SQL", "create decision risk issue escalation audit");
        assertMigration(jdbc, MGMT_PHASE_BC_CAPABILITIES_VERSION, "SQL", "add decision risk issue escalation capabilities");
        assertMigration(jdbc, MGMT_COMMAND_CENTER_VERSION, "SQL", "create command center alerts ai");
        assertMigration(jdbc, MGMT_COMMAND_CENTER_CAPS_VERSION, "SQL", "add command center alerts intelligence capabilities");
        assertMigration(jdbc, MGMT_SLA_FIELDS_VERSION, "SQL", "add sla fields");
        assertMigration(jdbc, MGMT_ALERT_NULLABLE_VERSION, "SQL", "make alert created by nullable");
        assertMigration(jdbc, MGMT_AUDIT_NULLABLE_VERSION, "SQL", "make audit actor nullable");
        assertMigration(jdbc, WORKFLOW_ENGINE_VERSION, "SQL", "create workflow engine");
        assertMigration(jdbc, WORKFLOW_CAPABILITIES_VERSION, "SQL", "add workflow capabilities");
        assertMigration(jdbc, WORKFLOW_SOD_VERSION, "SQL", "add requested by to approvals");
        assertMigration(jdbc, WORKFLOW_STEP_NULLABLE_VERSION, "SQL", "make approval step instance id nullable");
        assertMigration(jdbc, AI_MODULE_VERSION, "SQL", "create ai module");
        assertMigration(jdbc, AI_CAPABILITIES_VERSION, "SQL", "add ai capabilities");
        assertMigration(jdbc, FINANCE_MODULE_VERSION, "SQL", "create finance module");
        assertMigration(jdbc, FINANCE_CAPABILITIES_VERSION, "SQL", "add finance capabilities");
        assertMigration(jdbc, ANALYTICS_MODULE_VERSION, "SQL", "create analytics module");
        assertMigration(jdbc, ANALYTICS_CAPABILITIES_VERSION, "SQL", "add analytics capabilities");
        assertMigration(jdbc, TENANT_DOMAINS_VERSION, "SQL", "tenant domains and billing state");
        assertMigration(jdbc, DROP_ENTITLEMENT_CACHE_VERSION, "SQL", "drop tenant entitlement cache");
        assertMigration(jdbc, DOMAIN_MGMT_CAPABILITIES_VERSION, "SQL", "seed domain management and billing capabilities");
        assertMigration(jdbc, GOVERNANCE_CONFIGURATIONS_VERSION, "SQL", "governance configurations");
        assertMigration(jdbc, GOV_CONFIG_CAPABILITIES_VERSION, "SQL", "seed governance config and executive report capabilities");
        assertMigration(jdbc, GOV_CONFIG_RLS_VERSION, "SQL", "enable governance cfg rls");
        assertMigration(jdbc, CONTRACT_MGMT_REGISTRY_VERSION, "SQL", "register contract management module");
        assertMigration(jdbc, REGISTER_WEBSITES_MODULE_VERSION, "SQL", "register websites module");
        assertMigration(jdbc, CREATE_WEBSITES_TABLES_VERSION, "SQL", "create websites platform tables");
        assertMigration(jdbc, ENABLE_WEBSITES_RLS_VERSION, "SQL", "enable websites rls");
        assertMigration(jdbc, CREATE_COMMERCE_TABLES_VERSION, "SQL", "create commerce tables");
        assertMigration(jdbc, ENABLE_COMMERCE_RLS_VERSION, "SQL", "enable commerce rls");
        assertMigration(jdbc, CREATE_ERP_TABLES_VERSION, "SQL", "create erp tables");
        assertMigration(jdbc, ENABLE_ERP_RLS_VERSION, "SQL", "enable erp rls");
        assertMigration(jdbc, HR_EMPLOYEES_VERSION, "SQL", "create hr employees");
        assertMigration(jdbc, COMMERCE_ORDER_SEQUENCES_VERSION, "SQL", "create commerce order number sequences");
        assertMigration(jdbc, SEED_RBAC_ROLE_TEMPLATES_VERSION, "SQL", "seed rbac role templates");
        assertMigration(jdbc, CORRECT_RBAC_TEMPLATE_CAPS_VERSION, "SQL", "correct rbac role template capabilities");
        assertMigration(jdbc, RECONCILE_IDEMPOTENCY_CART_INVARIANT_VERSION, "SQL", "reconcile idempotency and add cart invariant");
        assertMigration(jdbc, RBAC_EXACT_MATRIX_PROVENANCE_VERSION, "SQL", "rbac exact matrix and provenance");
        assertMigration(jdbc, COMMERCE_FINANCE_LINKAGE_VERSION, "SQL", "commerce finance linkage and role bindings");
        assertMigration(jdbc, RBAC_EXACT_MATRIX_9_OF_9_VERSION, "SQL", "rbac exact matrix 9 of 9");
        assertMigration(jdbc, ADMIN_CAPABILITY_INVARIANT_VERSION, "SQL", "restore admin capability invariant");
        assertMigration(jdbc, CALLER_IDENTIFICATION_CAPABILITIES_VERSION, "SQL", "seed crm caller identification capabilities");
        assertMigration(jdbc, CALL_EVENT_TABLE_VERSION, "SQL", "create crm call events");
        assertMigration(jdbc, CALL_EVENT_RLS_FORCE_VERSION, "SQL", "force rls crm call events");
        assertMigration(jdbc, CALL_EVENT_CAPABILITIES_VERSION, "SQL", "seed crm call event capabilities");
        assertMigration(jdbc, COLLABORATION_FOUNDATION_VERSION, "SQL", "crm collaboration event foundation");
        assertMigration(jdbc, COLLABORATION_RLS_VERSION, "SQL", "crm collaboration event rls");
        assertMigration(jdbc, COLLABORATION_INTEGRITY_VERSION, "SQL", "crm entity participant integrity");
        assertMigration(jdbc, COLLABORATION_OUTBOX_ALIGNMENT_VERSION, "SQL", "crm event outbox contract alignment");
        assertMigration(jdbc, CONTACTS_FORCE_RLS_VERSION, "SQL", "crm contacts force rls");
        assertMigration(jdbc, PARTICIPANT_ROLE_EXCLUSIVITY_VERSION, "SQL", "crm participant role exclusivity");

        assertThat(latestVersion(jdbc)).isEqualTo(LATEST_MIGRATION_VERSION);
        assertThat(existingTables(jdbc)).containsExactlyInAnyOrderElementsOf(allCrmTables());
        assertNoDuplicateVersions(jdbc);

        for (String table : CRM_008B_NEW_TABLES) {
            assertThat(existingTables(jdbc)).contains(table);
            assertThat(columnExists(jdbc, table, "tenant_id")).as(table + " tenant_id").isTrue();
        }
        assertThat(existingTables(jdbc)).contains("crm_assignments");
        assertThat(columnExists(jdbc, "crm_assignments", "owner_type")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "owner_user_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "owner_team_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "owner_queue_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "record_type")).isTrue();
        assertThat(columnExists(jdbc, "crm_assignments", "record_id")).isTrue();
        for (String table : List.of("crm_accounts", "crm_contacts", "crm_leads", "crm_opportunities", "crm_activities", "crm_tasks")) {
            assertThat(columnExists(jdbc, table, "owner_team_id")).as(table + " owner_team_id").isTrue();
            assertThat(columnExists(jdbc, table, "owner_queue_id")).as(table + " owner_queue_id").isTrue();
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM access_capabilities WHERE code LIKE 'CRM.ASSIGNMENT.%' " +
                "OR code LIKE 'CRM.TRANSFER.%' OR code LIKE 'CRM.TEAM.%' OR code LIKE 'CRM.QUEUE.%' " +
                "OR code LIKE 'CRM.TERRITORY.%' OR code LIKE 'CRM.ASSIGNMENT_RULE.%' " +
                "OR code = 'CRM.OWNERSHIP_HISTORY.READ'", Long.class)).isEqualTo(20L);

        assertThat(jsonbColumnExists(jdbc, "crm_team_memberships", "metadata")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_territories", "rule_definition")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_assignment_rule_versions", "match_conditions")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_transfer_requests", "record_ids")).isTrue();
        assertThat(jsonbColumnExists(jdbc, "crm_assignments", "workflow_result")).isTrue();

        assertThat(partialIndexPredicateMatches(jdbc, "crm_team_memberships", "uk_team_memberships_active", "status = 'ACTIVE'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_team_memberships", "uk_team_memberships_primary", "status = 'ACTIVE'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_team_memberships", "uk_team_memberships_primary", "is_primary = true")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_queue_memberships", "uk_queue_memberships_active", "status = 'ACTIVE'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_territory_assignments", "uk_territory_assignments_active", "status = 'ACTIVE'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_territory_assignments", "uk_territory_assignments_active", "role = 'PRIMARY'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_assignment_rule_versions", "uk_rule_versions_active", "status = 'ACTIVE'")).isTrue();
        assertThat(partialIndexPredicateMatches(jdbc, "crm_assignments", "uk_assignments_active_per_record", "status = 'ACTIVE'")).isTrue();

        List<UUID> activeTenantIds = jdbc.queryForList(
                "SELECT id FROM tenants WHERE status = 'ACTIVE' ORDER BY id", UUID.class);
        for (UUID tenantId : activeTenantIds) {
            withTenantScope(jdbc, tenantId, () -> {
                assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM roles WHERE tenant_id = ? AND code = 'SALES_MANAGER' AND status = 'ACTIVE'",
                        Long.class, tenantId)).isEqualTo(1L);
                assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM roles WHERE tenant_id = ? AND code = 'SALES_REPRESENTATIVE' AND status = 'ACTIVE'",
                        Long.class, tenantId)).isEqualTo(1L);
                assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM role_capabilities rc " +
                                "JOIN roles r ON r.id = rc.role_id AND r.tenant_id = rc.tenant_id " +
                                "JOIN access_capabilities c ON c.id = rc.capability_id " +
                                "WHERE r.tenant_id = ? AND r.code = 'SALES_MANAGER' AND r.status = 'ACTIVE' " +
                                "AND c.code IN ('CRM.ASSIGNMENT.READ','CRM.ASSIGNMENT.WRITE','CRM.TRANSFER.READ','CRM.TRANSFER.REQUEST','CRM.TRANSFER.APPROVE','CRM.TEAM.READ','CRM.QUEUE.READ','CRM.QUEUE.CLAIM','CRM.TERRITORY.READ','CRM.ASSIGNMENT_RULE.READ','CRM.OWNERSHIP_HISTORY.READ')",
                        Long.class, tenantId)).isEqualTo(11L);
                assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM role_capabilities rc " +
                                "JOIN roles r ON r.id = rc.role_id AND r.tenant_id = rc.tenant_id " +
                                "JOIN access_capabilities c ON c.id = rc.capability_id " +
                                "WHERE r.tenant_id = ? AND r.code = 'SALES_REPRESENTATIVE' AND r.status = 'ACTIVE' " +
                                "AND c.code IN ('CRM.ASSIGNMENT.READ','CRM.TRANSFER.READ','CRM.TRANSFER.REQUEST','CRM.TEAM.READ','CRM.QUEUE.READ','CRM.QUEUE.CLAIM','CRM.TERRITORY.READ','CRM.OWNERSHIP_HISTORY.READ')",
                        Long.class, tenantId)).isEqualTo(8L);
                return null;
            });
        }

        assertThat(constraintExists(jdbc, "fk_crm_contacts_account_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_import_files_job_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_import_errors_job_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_custom_field_values_definition_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "ck_crm_custom_field_value_exactly_one")).isTrue();
        assertThat(constraintExists(jdbc, "crm_idempotency_records_unique")).isTrue();
        assertThat(constraintExists(jdbc, "chk_crm_account_relationship_self")).isTrue();
        assertThat(constraintExists(jdbc, "chk_crm_account_merge_distinct")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_contact_relationship_contact_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_contact_relationship_account_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "uk_crm_contact_account_relationship_primary")).isTrue();
        assertThat(constraintExists(jdbc, "ck_crm_contact_relationship_dates")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_phone_numbers_contact_same_tenant")).isTrue();
        assertThat(constraintExists(jdbc, "fk_crm_contact_lookup_contact_same_tenant")).isTrue();

        CRM_G1_EXTENSION_TABLES.forEach(table ->
                assertThat(columnExists(jdbc, table, "tenant_id")).as(table + " tenant_id").isTrue());
        assertThat(g1TenantForeignKeyCount(jdbc)).isEqualTo(8L);
        assertThat(g1ExplicitIndexCount(jdbc)).isEqualTo(26L);
        assertThat(g1IndexesWithoutTenantPrefix(jdbc)).isZero();

        assertThat(columnExists(jdbc, "crm_idempotency_records", "response_headers_json")).isTrue();
        assertThat(columnExists(jdbc, "crm_idempotency_records", "content_type")).isTrue();
        assertThat(columnExists(jdbc, "crm_pipelines", "version")).isTrue();
        assertThat(columnExists(jdbc, "crm_accounts", "legal_name")).isTrue();
        assertThat(columnExists(jdbc, "crm_accounts", "registration_number")).isTrue();
        assertThat(columnExists(jdbc, "crm_accounts", "tax_number")).isTrue();
        assertThat(columnExists(jdbc, "crm_accounts", "data_quality_score")).isTrue();
        assertThat(columnExists(jdbc, "crm_accounts", "merged_into_account_id")).isTrue();
        assertThat(columnExists(jdbc, "crm_account_merge_history", "addresses_moved")).isTrue();
        assertThat(columnExists(jdbc, "crm_account_merge_history", "identifiers_moved")).isTrue();
        assertThat(columnExists(jdbc, "crm_account_merge_history", "relationships_moved")).isTrue();
        assertThat(columnExists(jdbc, "crm_contacts", "legal_name")).isTrue();
        assertThat(columnExists(jdbc, "crm_contacts", "preferred_name")).isTrue();
        assertThat(columnExists(jdbc, "crm_contacts", "middle_name")).isTrue();
        assertThat(columnExists(jdbc, "crm_contacts", "pronouns")).isTrue();
        assertThat(columnExists(jdbc, "crm_contacts", "source")).isTrue();

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM access_capabilities WHERE code LIKE 'CRM.%' AND status='ACTIVE'", Long.class)).isEqualTo(87L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM access_capabilities WHERE code LIKE 'BUSINESS_PROCESS.%' AND status='ACTIVE'", Long.class)).isEqualTo(2L);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM access_capabilities WHERE code LIKE 'HRM.RECRUITMENT.%' AND status='ACTIVE'", Long.class))
                .isEqualTo(19L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM access_capabilities WHERE code LIKE 'HRM.ONBOARDING.%' AND status='ACTIVE'", Long.class))
                .isEqualTo(3L);

        Long activeAdminRoleCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM roles WHERE code='ADMIN' AND status='ACTIVE'", Long.class);
        if (activeAdminRoleCount != null && activeAdminRoleCount > 0) {
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM role_capabilities rc " +
                            "JOIN roles r ON r.id=rc.role_id AND r.tenant_id=rc.tenant_id " +
                            "JOIN access_capabilities c ON c.id=rc.capability_id " +
                            "WHERE r.code='ADMIN' AND r.status='ACTIVE' " +
                            "AND (c.code LIKE 'HRM.RECRUITMENT.%' OR c.code LIKE 'HRM.ONBOARDING.%')",
                    Long.class)).isEqualTo(activeAdminRoleCount * 22L);
        }
    }

    private List<String> allCrmTables() {
        return Stream.of(
                        CRM_CORE_TABLES, CRM_COMPLETION_TABLES, CRM_G2_TABLES, CRM_TASKS_TABLES,
                        CRM_NOTES_TABLES, CRM_G1_REMAINING_TABLES, CRM_TAGS_TABLES,
                        CRM_CUSTOMER_MASTER_TABLES, CRM_CONTACT_RELATIONSHIP_TABLES,
                        CRM_ADDRESS_COMMUNICATION_TABLES, CRM_008B_NEW_TABLES, CRM_009_NEW_TABLES,
                        CRM_010_NEW_TABLES, CRM_OWNERSHIP_MGMT_TABLES, CRM_CASES_TABLES,
                        CRM_EMAIL_LOGS_TABLES, CRM_CALL_EVENT_TABLES, CRM_COLLABORATION_TABLES)
                .flatMap(List::stream).sorted().toList();
    }

    private Flyway flyway(MigrationVersion target) {
        var configuration = Flyway.configure()
                .dataSource(MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""))
                .locations("classpath:db/migration", "classpath:db/vendor/postgresql")
                .cleanDisabled(false)
                .validateOnMigrate(true);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    private <T> T withTenantScope(JdbcTemplate jdbc, UUID tenantId, java.util.function.Supplier<T> action) {
        var transactionManager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                java.util.Objects.requireNonNull(jdbc.getDataSource()));
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .execute(status -> {
                    // Fixture-only signer: the isolated migration database provisions
                    // the documented test key. A raw tenant GUC must not authorize RLS.
                    Boolean accepted = jdbc.queryForObject("""
                            SELECT public.app_bind_tenant_ctx(?::uuid, encode(hmac(
                                convert_to(? || ':' || txid_current()::text || ':' || pg_backend_pid()::text, 'UTF8'),
                                decode(repeat('0123456789abcdef', 4), 'hex'), 'sha256'), 'hex'))
                            """, Boolean.class, tenantId.toString(), tenantId.toString());
                    assertThat(accepted).isTrue();
                    assertThat(jdbc.queryForObject("SELECT public.app_tenant_ctx_text()", String.class))
                            .isEqualTo(tenantId.toString());
                    return action.get();
                });
    }

    private JdbcTemplate jdbc() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MigrationTestSchemaSupport.getIsolatedJdbcUrl(System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/sanad")), System.getenv().getOrDefault("SPRING_DATASOURCE_USERNAME", "sanad"), System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", ""));
        dataSource.setDriverClassName("org.postgresql.Driver");
        return new JdbcTemplate(dataSource);
    }

    private void assertMigration(JdbcTemplate jdbc, String version, String type, String description) {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version=? AND type=? AND description=? AND success=TRUE",
                Long.class, version, type, description)).isOne();
    }

    private void assertNoDuplicateVersions(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT version FROM flyway_schema_history WHERE version IS NOT NULL " +
                        "GROUP BY version HAVING COUNT(*) > 1) duplicates", Long.class)).isZero();
    }

    private String latestVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=TRUE " +
                        "AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1", String.class);
    }

    private List<String> existingTables(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema='public' " +
                        "AND table_name LIKE 'crm_%' ORDER BY table_name", String.class);
    }

    private long g1TenantForeignKeyCount(JdbcTemplate jdbc) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_constraint constraint_row " +
                        "JOIN pg_class table_row ON table_row.oid = constraint_row.conrelid " +
                        "WHERE constraint_row.contype='f' AND constraint_row.confrelid='tenants'::regclass " +
                        "AND table_row.relname IN ('crm_tasks','crm_assignments','crm_transfers','crm_notes','crm_audit_logs','crm_reports','crm_phone_numbers','crm_contact_lookup_index')",
                Long.class);
        return count == null ? 0L : count;
    }

    private long g1ExplicitIndexCount(JdbcTemplate jdbc) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE schemaname='public' " +
                        "AND tablename IN ('crm_tasks','crm_assignments','crm_transfers','crm_notes','crm_audit_logs','crm_reports','crm_phone_numbers','crm_contact_lookup_index') " +
                        "AND indexname LIKE 'idx_crm_%'", Long.class);
        return count == null ? 0L : count;
    }

    private long g1IndexesWithoutTenantPrefix(JdbcTemplate jdbc) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE schemaname='public' " +
                        "AND tablename IN ('crm_tasks','crm_assignments','crm_transfers','crm_notes','crm_audit_logs','crm_reports','crm_phone_numbers','crm_contact_lookup_index') " +
                        "AND indexname LIKE 'idx_crm_%' AND indexdef NOT LIKE '%(tenant_id,%'", Long.class);
        return count == null ? 0L : count;
    }

    private boolean constraintExists(JdbcTemplate jdbc, String constraint) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.table_constraints " +
                        "WHERE constraint_schema='public' AND constraint_name=?", Long.class, constraint);
        return count != null && count == 1L;
    }

    private boolean columnExists(JdbcTemplate jdbc, String table, String column) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                        "AND table_name=? AND column_name=?", Long.class, table, column);
        return count != null && count == 1L;
    }

    private boolean jsonbColumnExists(JdbcTemplate jdbc, String table, String column) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='public' " +
                        "AND table_name=? AND column_name=? AND data_type='jsonb' AND udt_name='jsonb'",
                Long.class, table, column);
        return count != null && count == 1L;
    }

    private boolean partialIndexPredicateMatches(JdbcTemplate jdbc, String table, String indexName, String predicateFragment) {
        try {
            String predicate = jdbc.queryForObject(
                    "SELECT pg_get_expr(i.indpred, i.indrelid) " +
                            "FROM pg_index i JOIN pg_class c ON c.oid = i.indrelid " +
                            "JOIN pg_class ci ON ci.oid = i.indexrelid " +
                            "JOIN pg_namespace n ON n.oid = c.relnamespace " +
                            "WHERE n.nspname='public' AND c.relname=? AND ci.relname=?",
                    String.class, table, indexName);
            if (predicate == null) return false;
            String[] tokens = predicateFragment.replaceAll("[=()'\"\\s]+", " ").trim().split("\\s+");
            for (String token : tokens) {
                if (!token.isEmpty() && !predicate.contains(token)) return false;
            }
            return true;
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            return false;
        }
    }
}
