-- C4 Phase B: default-deny future ACLs and signed audit writer guard.
-- Forward-only. Separated topology only for effective ACL mutation.
DO $main$
DECLARE v_topology text := current_setting('sanad.deployment_topology', true);
BEGIN
  IF v_topology NOT IN ('separated','migration-fixture') AND v_topology IS NOT NULL THEN
    RAISE EXCEPTION 'C4_PHASE_B_TOPOLOGY_INVALID: %', v_topology USING ERRCODE='22023';
  END IF;

  -- Future migrator-created objects are default-deny for runtime. Each new
  -- migration must grant the exact privileges its call path requires.
  IF v_topology = 'separated' THEN
    ALTER DEFAULT PRIVILEGES FOR ROLE sanad_migrator IN SCHEMA public
      REVOKE INSERT, UPDATE, DELETE ON TABLES FROM sanad;
    ALTER DEFAULT PRIVILEGES FOR ROLE sanad_migrator IN SCHEMA public
      REVOKE EXECUTE ON FUNCTIONS FROM sanad;
  END IF;

  -- Direct runtime audit insertion is no longer authoritative. Legitimate
  -- application audit writes must bind the existing transaction-scoped B02B
  -- signed scope immediately before INSERT.
  DROP TRIGGER IF EXISTS trg_c4_audit_write_guard ON public.platform_audit_logs;
  IF v_topology = 'separated' THEN
    CREATE TRIGGER trg_c4_audit_write_guard
      BEFORE INSERT ON public.platform_audit_logs
      FOR EACH STATEMENT EXECUTE FUNCTION public.app_b02b_write_guard();
  END IF;

  -- app_tenant_ctx_text() intentionally retains PUBLIC EXECUTE: PostgreSQL RLS
  -- policy expressions execute in arbitrary application caller contexts. The
  -- function re-verifies the signed session context and has no key-table grant
  -- to PUBLIC. This exception is asserted explicitly rather than hidden.
  IF NOT has_function_privilege('public','public.app_tenant_ctx_text()','EXECUTE') THEN
    RAISE EXCEPTION 'C4_PHASE_B_POLICY_HELPER_PUBLIC_EXECUTE_REQUIRED' USING ERRCODE='42501';
  END IF;

  IF v_topology = 'separated' THEN
    IF EXISTS (
      SELECT 1 FROM pg_default_acl d, LATERAL aclexplode(d.defaclacl) a
      WHERE d.defaclrole='sanad_migrator'::regrole
        AND d.defaclnamespace='public'::regnamespace
        AND d.defaclobjtype='r'
        AND a.grantee='sanad'::regrole
        AND a.privilege_type IN ('INSERT','UPDATE','DELETE')
    ) THEN RAISE EXCEPTION 'C4_PHASE_B_DEFAULT_TABLE_DML_EXPOSED' USING ERRCODE='42501'; END IF;
    IF EXISTS (
      SELECT 1 FROM pg_default_acl d, LATERAL aclexplode(d.defaclacl) a
      WHERE d.defaclrole='sanad_migrator'::regrole
        AND d.defaclnamespace='public'::regnamespace
        AND d.defaclobjtype='f'
        AND a.grantee='sanad'::regrole
        AND a.privilege_type='EXECUTE'
    ) THEN RAISE EXCEPTION 'C4_PHASE_B_DEFAULT_FUNCTION_EXECUTE_EXPOSED' USING ERRCODE='42501'; END IF;
  END IF;
END $main$;
