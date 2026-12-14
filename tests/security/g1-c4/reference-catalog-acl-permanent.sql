-- Permanent ACL verification. No REVOKE/GRANT in this test.
-- Run only against the CI-provisioned disposable separation_cert PG17
-- as a real restricted sanad login, not a superuser SET ROLE simulation.
\set ON_ERROR_STOP on
BEGIN;
DO $verify$
DECLARE
  tbl text;
  op text;
  stmt text;
  got_state text;
  n int;
  v text;
  checked int := 0;
  rel oid;
  r record;
  runtime_oid oid;
BEGIN
  IF current_database()<>'separation_cert'
     OR current_user<>'sanad' OR session_user<>'sanad'
     OR inet_server_addr() IS DISTINCT FROM '127.0.0.1'::inet
     OR current_setting('server_version_num')::int / 10000 <> 17
     OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
     OR pg_has_role('sanad','sanad_migrator','MEMBER') THEN
    RAISE EXCEPTION 'C4_REFERENCE_PERMANENT_ISOLATION_GUARD_FAILED';
  END IF;
  SELECT oid INTO runtime_oid FROM pg_roles WHERE rolname=current_user
    AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb;
  IF runtime_oid IS NULL THEN RAISE EXCEPTION 'C4_REFERENCE_RUNTIME_UNSAFE'; END IF;
  -- Four positive query shapes corresponding to the two current repositories.
  SELECT count(*) INTO n FROM (
    SELECT country_code,currency_code,is_default FROM public.country_currencies ORDER BY country_code
  ) c WHERE country_code='SA' AND currency_code='SAR';
  IF n<>1 THEN RAISE EXCEPTION 'C4_REFERENCE_CURRENCY_LIST_FAILED'; END IF;
  SELECT currency_code INTO v FROM public.country_currencies
    WHERE country_code='GLOBAL' ORDER BY is_default DESC LIMIT 1;
  IF v IS DISTINCT FROM 'USD' THEN RAISE EXCEPTION 'C4_REFERENCE_CURRENCY_LOOKUP_FAILED'; END IF;
  SELECT count(*) INTO n FROM (
    SELECT country_code,name_en,name_ar,default_locale,default_currency,status
    FROM public.platform_countries WHERE country_code='SA'
  ) c WHERE default_currency='SAR' AND status='ACTIVE';
  IF n<>1 THEN RAISE EXCEPTION 'C4_REFERENCE_COUNTRY_LOOKUP_FAILED'; END IF;
  SELECT count(*) INTO n FROM public.platform_countries WHERE country_code='SA';
  IF n<>1 THEN RAISE EXCEPTION 'C4_REFERENCE_COUNTRY_EXISTS_FAILED'; END IF;
  RAISE NOTICE 'C4_REFERENCE_READS=PASS 4/4';
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
    rel := to_regclass('public.' || tbl);
    IF rel IS NULL OR NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.oid=rel
                      AND pg_get_userbyid(c.relowner)='sanad_migrator' AND NOT c.relrowsecurity)
       OR NOT has_table_privilege(runtime_oid,rel,'SELECT')
       OR has_any_column_privilege(runtime_oid,rel,'INSERT')
       OR has_any_column_privilege(runtime_oid,rel,'UPDATE')
       OR has_table_privilege(runtime_oid,rel,'DELETE')
       OR has_table_privilege(runtime_oid,rel,'TRUNCATE') THEN
      RAISE EXCEPTION 'C4_REFERENCE_PERMANENT_EFFECTIVE_ACL_FAILED table=%',tbl;
    END IF;
    FOR r IN SELECT oid,rolname FROM pg_roles WHERE oid<>runtime_oid
             AND pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF r.oid=(SELECT relowner FROM pg_class WHERE oid=rel)
         OR has_any_column_privilege(r.oid,rel,'INSERT')
         OR has_any_column_privilege(r.oid,rel,'UPDATE')
         OR has_table_privilege(r.oid,rel,'DELETE')
         OR has_table_privilege(r.oid,rel,'TRUNCATE') THEN
        RAISE EXCEPTION 'C4_REFERENCE_REACHABLE_WRITER table=% role=%',tbl,r.rolname;
      END IF;
    END LOOP;
    FOREACH op IN ARRAY ARRAY['INSERT','UPDATE','DELETE'] LOOP
      stmt := CASE op
        WHEN 'INSERT' THEN format('INSERT INTO public.%I SELECT * FROM public.%I WHERE false',tbl,tbl)
        WHEN 'UPDATE' THEN format('UPDATE public.%I SET country_code=country_code WHERE false',tbl)
        WHEN 'DELETE' THEN format('DELETE FROM public.%I WHERE false',tbl)
      END;
      got_state := NULL;
      BEGIN
        EXECUTE stmt;
      EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS got_state = RETURNED_SQLSTATE;
      END;
      IF got_state IS DISTINCT FROM '42501' THEN
        RAISE EXCEPTION 'C4_REFERENCE_DENIAL_FAILED table=% op=% state=%',tbl,op,coalesce(got_state,'NO_ERROR');
      END IF;
      checked := checked+1;
      RAISE NOTICE 'C4_REFERENCE_DENIAL_PASS table=% op=% sqlstate=42501',tbl,op;
    END LOOP;
  END LOOP;
  IF checked<>6 THEN RAISE EXCEPTION 'C4_REFERENCE_DENIAL_COUNT=%',checked; END IF;
  RAISE NOTICE 'C4_REFERENCE_DENIALS=PASS 6/6';
END $verify$;
ROLLBACK;
\echo C4_REFERENCE_PERMANENT_ACL=PASS
