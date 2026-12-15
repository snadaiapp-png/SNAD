-- C4-ACL-02 actual migrated ACLs, not a test-harness REVOKE.
\set ON_ERROR_STOP on
BEGIN;
DO $verify$
DECLARE
  tbl text;
  op text;
  stmt text;
  got_state text;
  checked int := 0;
  rel oid;
  r record;
  runtime_oid oid;
  roles_seen text[];
  metrics_seen text[];
BEGIN
  IF current_database()<>'separation_cert'
     OR current_user<>'sanad' OR session_user<>'sanad'
     OR inet_server_addr() IS DISTINCT FROM '127.0.0.1'::inet
     OR current_setting('server_version_num')::int / 10000 <> 17
     OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
     OR pg_has_role('sanad','sanad_migrator','MEMBER') THEN
    RAISE EXCEPTION 'C4_CATALOG02_ISOLATION_GUARD_FAILED';
  END IF;
  SELECT oid INTO runtime_oid FROM pg_roles WHERE rolname=current_user
    AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb;
  IF runtime_oid IS NULL THEN RAISE EXCEPTION 'C4_CATALOG02_RUNTIME_UNSAFE'; END IF;
  SELECT array_agg(code||':'||immutability_level||':'||min_authority::text ORDER BY code COLLATE "C")
    INTO roles_seen FROM public.protected_system_roles;
  IF roles_seen IS DISTINCT FROM ARRAY['AGENT_SUPER_ADMIN:MANAGED:800','PLATFORM_ADMIN:LOCKED:900',
      'PLATFORM_OWNER:LOCKED:1000','TENANT_ADMIN:MANAGED:700'] THEN
    RAISE EXCEPTION 'C4_CATALOG02_PROTECTED_ROLE_REGISTRY_MISMATCH';
  END IF;
  -- Exact canonical metric-policy read, corresponding to UsageMeteringService.
  SELECT array_agg(code::text||':'||limit_kind::text ORDER BY code COLLATE "C")
    INTO metrics_seen FROM public.usage_metrics;
  IF metrics_seen IS DISTINCT FROM ARRAY['ai_tokens:HARD_LIMIT','api_requests:OVERAGE',
      'branches:HARD_LIMIT','employees:HARD_LIMIT','invoices:PAY_AS_YOU_GO',
      'pos_locations:HARD_LIMIT','storage_gb:SOFT_LIMIT','users:HARD_LIMIT'] THEN
    RAISE EXCEPTION 'C4_CATALOG02_METRIC_POLICY_MISMATCH';
  END IF;
  RAISE NOTICE 'C4_CATALOG02_READS=PASS_2_OF_2';
  FOREACH tbl IN ARRAY ARRAY['protected_system_roles','usage_metrics'] LOOP
    rel := to_regclass('public.' || tbl);
    IF rel IS NULL OR NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.oid=rel
                     AND c.relkind='r' AND pg_get_userbyid(c.relowner)='sanad_migrator' AND NOT c.relrowsecurity)
       OR NOT has_table_privilege(runtime_oid,rel,'SELECT')
       OR has_any_column_privilege(runtime_oid,rel,'INSERT')
       OR has_any_column_privilege(runtime_oid,rel,'UPDATE')
       OR has_table_privilege(runtime_oid,rel,'DELETE')
       OR has_table_privilege(runtime_oid,rel,'TRUNCATE') THEN
      RAISE EXCEPTION 'C4_CATALOG02_EFFECTIVE_ACL_FAILED table=%',tbl;
    END IF;
    FOR r IN SELECT oid,rolname FROM pg_roles WHERE oid<>runtime_oid
             AND pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF r.oid=(SELECT relowner FROM pg_class WHERE oid=rel)
         OR has_any_column_privilege(r.oid,rel,'INSERT')
         OR has_any_column_privilege(r.oid,rel,'UPDATE')
         OR has_table_privilege(r.oid,rel,'DELETE')
         OR has_table_privilege(r.oid,rel,'TRUNCATE') THEN
        RAISE EXCEPTION 'C4_CATALOG02_REACHABLE_WRITER table=% role=%',tbl,r.rolname;
      END IF;
    END LOOP;
    FOREACH op IN ARRAY ARRAY['INSERT','UPDATE','DELETE','TRUNCATE'] LOOP
      stmt := CASE op
        WHEN 'INSERT' THEN format('INSERT INTO public.%I SELECT * FROM public.%I WHERE false',tbl,tbl)
        WHEN 'UPDATE' THEN format('UPDATE public.%I SET description=description WHERE false',tbl)
        WHEN 'DELETE' THEN format('DELETE FROM public.%I WHERE false',tbl)
        WHEN 'TRUNCATE' THEN format('TRUNCATE TABLE public.%I',tbl)
      END;
      got_state := NULL;
      BEGIN
        EXECUTE stmt;
      EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS got_state = RETURNED_SQLSTATE;
      END;
      IF got_state IS DISTINCT FROM '42501' THEN
        RAISE EXCEPTION 'C4_CATALOG02_DENIAL_FAILED table=% op=% state=%',tbl,op,coalesce(got_state,'NO_ERROR');
      END IF;
      checked := checked+1;
      RAISE NOTICE 'C4_CATALOG02_DENIAL_PASS table=% op=% sqlstate=42501',tbl,op;
    END LOOP;
  END LOOP;
  IF checked<>8 THEN RAISE EXCEPTION 'C4_CATALOG02_DENIAL_COUNT=%',checked; END IF;
END $verify$;
ROLLBACK;
\echo C4_CATALOG02_PERMANENT_ACL=PASS
