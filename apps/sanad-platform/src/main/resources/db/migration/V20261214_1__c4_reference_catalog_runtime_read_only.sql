-- C4-ACL-01 / Issue #1462; PR #1586 proved the two-table ACL rehearsal.
-- Forward only. No data, RLS policy, ownership, or default ACL change.
-- CountryCurrencyRepository and JdbcPlatformCountryRepository read these
-- reference catalogs. Restrict the separated runtime, preserving owner writes.
-- Like V20261115_1 and V20261118_1, owner-as-runner fixtures are mechanics
-- tests only; a fixture success never certifies production separation.
DO $reference_acl$
DECLARE
  topology text := current_setting('sanad.deployment_topology', true);
  tbl text;
  rel oid;
  runtime_oid oid;
  r record;
BEGIN
  SELECT oid INTO runtime_oid FROM pg_roles WHERE rolname='sanad'
    AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb;
  IF runtime_oid IS NULL OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_migrator')
     OR to_regclass('public.country_currencies') IS NULL
     OR to_regclass('public.platform_countries') IS NULL THEN
    RAISE EXCEPTION 'C4_REFERENCE_ACL_PRECONDITION_FAILED' USING ERRCODE='42501';
  END IF;
  IF topology IS NULL OR topology='migration-fixture' THEN
    RAISE WARNING 'SANAD_TOPOLOGY_FIXTURE: C4 reference ACL validate-only; no separation certification';
    RETURN;
  ELSIF topology <> 'separated' THEN
    RAISE EXCEPTION 'C4_REFERENCE_ACL_UNKNOWN_TOPOLOGY' USING ERRCODE='22023';
  END IF;
  IF current_user <> 'sanad_migrator'
     OR pg_has_role('sanad','sanad_migrator','MEMBER') THEN
    RAISE EXCEPTION 'C4_REFERENCE_ACL_MIGRATOR_SEPARATION_REQUIRED' USING ERRCODE='42501';
  END IF;
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
    rel := to_regclass('public.' || tbl);
    IF NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.oid=rel
                   AND c.relkind='r' AND pg_get_userbyid(c.relowner)='sanad_migrator'
                   AND NOT c.relrowsecurity) THEN
      RAISE EXCEPTION 'C4_REFERENCE_ACL_UNEXPECTED_OBJECT table=%',tbl USING ERRCODE='42501';
    END IF;
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON TABLE public.%I FROM sanad',tbl);
    IF NOT has_table_privilege(runtime_oid,rel,'SELECT')
       OR has_any_column_privilege(runtime_oid,rel,'INSERT')
       OR has_any_column_privilege(runtime_oid,rel,'UPDATE')
       OR has_table_privilege(runtime_oid,rel,'DELETE')
       OR has_table_privilege(runtime_oid,rel,'TRUNCATE')
       OR NOT has_table_privilege('sanad_migrator',rel,'INSERT')
       OR NOT has_table_privilege('sanad_migrator',rel,'UPDATE')
       OR NOT has_table_privilege('sanad_migrator',rel,'DELETE') THEN
      RAISE EXCEPTION 'C4_REFERENCE_ACL_EFFECTIVE_POSTCONDITION table=%',tbl USING ERRCODE='42501';
    END IF;
    -- Fail closed on any reachable writer, including a role reachable by SET ROLE.
    FOR r IN SELECT oid,rolname FROM pg_roles WHERE oid<>runtime_oid
             AND pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF r.oid=(SELECT relowner FROM pg_class WHERE oid=rel)
         OR has_any_column_privilege(r.oid,rel,'INSERT')
         OR has_any_column_privilege(r.oid,rel,'UPDATE')
         OR has_table_privilege(r.oid,rel,'DELETE')
         OR has_table_privilege(r.oid,rel,'TRUNCATE') THEN
        RAISE EXCEPTION 'C4_REFERENCE_ACL_REACHABLE_WRITER table=% role=%',tbl,r.rolname USING ERRCODE='42501';
      END IF;
    END LOOP;
  END LOOP;
END $reference_acl$;
