-- C4 candidate ACL rehearsal for the disposable separated PG17 fixture ONLY.
-- No migration or permanent ACL change. The transaction MUST roll back.
-- Positive reads mirror the current country/currency repository query shapes;
-- this is not proof of every Java/business path or external administrative job.
\set ON_ERROR_STOP on
BEGIN;
DO $guard$
BEGIN
  IF current_database() <> 'separation_cert'
     OR current_user <> 'postgres' OR session_user <> 'postgres'
     OR inet_server_addr() IS NOT NULL
     OR current_setting('server_version_num')::int / 10000 <> 17
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database
         WHERE datname=current_database()) <> 'sanad_migrator'
     OR EXISTS (SELECT 1 FROM pg_database WHERE NOT datistemplate
                 AND datname NOT IN ('postgres','separation_cert'))
     OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad'
                     AND NOT rolsuper AND NOT rolbypassrls)
     OR pg_has_role('sanad','sanad_migrator','MEMBER') THEN
    RAISE EXCEPTION 'C4_REFERENCE_REHEARSAL_ISOLATION_GUARD_FAILED';
  END IF;
END $guard$;

-- Confirm that the exact observed broad ACL is present before the rehearsal.
DO $baseline$
DECLARE
  tbl text;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
    IF NOT EXISTS (SELECT 1 FROM pg_class c
                    WHERE c.oid=to_regclass('public.' || tbl)
                      AND pg_get_userbyid(c.relowner)='sanad_migrator'
                      AND NOT c.relrowsecurity)
       OR NOT has_table_privilege('sanad','public.' || tbl,'SELECT')
       OR NOT has_table_privilege('sanad','public.' || tbl,'INSERT')
       OR NOT has_table_privilege('sanad','public.' || tbl,'UPDATE')
       OR NOT has_table_privilege('sanad','public.' || tbl,'DELETE') THEN
      RAISE EXCEPTION 'C4_REFERENCE_BASELINE_MISMATCH table=%',tbl;
    END IF;
  END LOOP;
END $baseline$;

-- Rehearse the least-privilege candidate as the actual object owner.
SET LOCAL ROLE sanad_migrator;
REVOKE INSERT, UPDATE, DELETE ON TABLE
  public.country_currencies, public.platform_countries FROM sanad;
-- Owner access must remain intact; no rows are changed.
UPDATE public.country_currencies SET country_code=country_code WHERE false;
UPDATE public.platform_countries SET country_code=country_code WHERE false;
RESET ROLE;

DO $effective$
DECLARE
  tbl text;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
    IF NOT has_table_privilege('sanad','public.' || tbl,'SELECT')
       OR has_any_column_privilege('sanad','public.' || tbl,'INSERT')
       OR has_any_column_privilege('sanad','public.' || tbl,'UPDATE')
       OR has_table_privilege('sanad','public.' || tbl,'DELETE')
       OR has_table_privilege('sanad','public.' || tbl,'TRUNCATE') THEN
      RAISE EXCEPTION 'C4_REFERENCE_CANDIDATE_EFFECTIVE_ACL_FAILED table=%',tbl;
    END IF;
  END LOOP;
END $effective$;

SET LOCAL ROLE sanad;
DO $runtime$
DECLARE
  tbl text;
  op text;
  stmt text;
  got_state text;
  count_checked int := 0;
  n int;
BEGIN
  IF current_user <> 'sanad' THEN
    RAISE EXCEPTION 'C4_REFERENCE_WRONG_ROLE';
  END IF;
  SELECT count(*) INTO n FROM public.country_currencies
    WHERE country_code='SA' AND currency_code='SAR';
  IF n <> 1 THEN
    RAISE EXCEPTION 'C4_REFERENCE_CURRENCY_READ_FAILED';
  END IF;
  SELECT count(*) INTO n FROM public.platform_countries
    WHERE country_code='SA' AND default_currency='SAR';
  IF n <> 1 THEN
    RAISE EXCEPTION 'C4_REFERENCE_COUNTRY_READ_FAILED';
  END IF;
  RAISE NOTICE 'C4_REFERENCE_READS=PASS 2/2';
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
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
        RAISE EXCEPTION 'C4_REFERENCE_DENIAL_FAILED table=% op=% state=%',
          tbl,op,coalesce(got_state,'NO_ERROR');
      END IF;
      count_checked := count_checked + 1;
      RAISE NOTICE 'C4_REFERENCE_DENIAL_PASS table=% op=% sqlstate=42501',tbl,op;
    END LOOP;
  END LOOP;
  IF count_checked <> 6 THEN
    RAISE EXCEPTION 'C4_REFERENCE_WRONG_DENIAL_COUNT=%',count_checked;
  END IF;
  RAISE NOTICE 'C4_REFERENCE_DENIALS=PASS 6/6';
END $runtime$;
RESET ROLE;
ROLLBACK;

-- Prove the candidate did not leave permanent ACL changes in the fixture.
DO $rollback_check$
DECLARE
  tbl text;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['country_currencies','platform_countries'] LOOP
    IF NOT has_table_privilege('sanad','public.' || tbl,'SELECT')
       OR NOT has_table_privilege('sanad','public.' || tbl,'INSERT')
       OR NOT has_table_privilege('sanad','public.' || tbl,'UPDATE')
       OR NOT has_table_privilege('sanad','public.' || tbl,'DELETE') THEN
      RAISE EXCEPTION 'C4_REFERENCE_ROLLBACK_FAILED table=%',tbl;
    END IF;
  END LOOP;
END $rollback_check$;
\echo C4_REFERENCE_ACL_REHEARSAL=PASS_ROLLED_BACK
