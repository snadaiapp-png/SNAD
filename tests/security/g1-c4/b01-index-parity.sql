-- C4 B01 (#1591): physical source/index parity, isolated synthetic data only.
-- The admin comparison is independent of runtime visibility; no ACL/RLS changes.
\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned
BEGIN READ ONLY;
\if :{?b01_legacy_baseline}
SELECT set_config('b01.legacy_baseline','on',true) AS b01_mode \gset
\endif
DO $proof$
DECLARE
  delta_auth bigint;
  delta_login bigint;
  detail record;
  known_missing bigint := 0;
BEGIN
  IF current_user <> 'postgres' OR session_user <> 'postgres'
     OR inet_server_addr() IS NOT NULL
     OR current_database() NOT IN ('separation_cert','c4_owner_restore')
     OR current_setting('server_version_num') <> '170006'
     OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
     OR EXISTS (SELECT 1 FROM pg_database WHERE NOT datistemplate
       AND datname NOT IN ('postgres','separation_cert','c4_owner_restore'))
  THEN RAISE EXCEPTION 'B01_PARITY_ISOLATION_FAILED'; END IF;
  IF (SELECT count(*) FROM pg_class WHERE oid IN ('public.users'::regclass,
      'public.refresh_tokens'::regclass,'public.password_reset_tokens'::regclass)
      AND relrowsecurity AND relforcerowsecurity AND relowner='sanad_migrator'::regrole) <> 3
  THEN RAISE EXCEPTION 'B01_SOURCE_RLS_FAILED'; END IF;
  IF (SELECT count(*) FROM public.refresh_tokens) = 0
     OR (SELECT count(*) FROM public.password_reset_tokens) = 0
     OR (SELECT count(*) FROM public.users WHERE username IS NOT NULL AND username <> email) = 0
  THEN RAISE EXCEPTION 'B01_POPULATED_FIXTURE_REQUIRED'; END IF;
  WITH expected AS (
    SELECT 'refresh'::text AS kind,token_hash::text,tenant_id,user_id FROM public.refresh_tokens
    UNION ALL
    SELECT 'password_reset'::text,token_hash::text,tenant_id,user_id FROM public.password_reset_tokens
  ), actual AS (
    SELECT kind::text,token_hash::text,tenant_id,user_id FROM public.auth_token_tenant_index
  ), missing AS (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual),
     extra AS (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected)
  SELECT (SELECT count(*) FROM missing)+(SELECT count(*) FROM extra) INTO delta_auth;
  WITH expected AS (
    SELECT 'email'::text AS kind,email::text AS identifier,tenant_id FROM public.users
    UNION
    SELECT 'username'::text,username::text,tenant_id FROM public.users
      WHERE username IS NOT NULL AND username <> email
  ), actual AS (
    SELECT kind::text,identifier::text,tenant_id FROM public.login_tenant_index
  ), missing AS (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual),
     extra AS (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected)
  SELECT (SELECT count(*) FROM missing)+(SELECT count(*) FROM extra) INTO delta_login;
  -- Diagnose the exact direction and provenance without emitting identifiers.
  FOR detail IN
    WITH expected AS (
      SELECT 'email'::text AS kind,email::text AS identifier,tenant_id FROM public.users
      UNION
      SELECT 'username'::text,username::text,tenant_id FROM public.users
        WHERE username IS NOT NULL AND username <> email
    ), actual AS (
      SELECT kind::text,identifier::text,tenant_id FROM public.login_tenant_index
    ), missing AS (SELECT * FROM expected EXCEPT ALL SELECT * FROM actual),
       extra AS (SELECT * FROM actual EXCEPT ALL SELECT * FROM expected),
       differences AS (
         SELECT 'missing'::text AS direction,* FROM missing
         UNION ALL SELECT 'extra'::text,* FROM extra
       )
    SELECT d.direction,d.kind,
      CASE WHEN EXISTS (
        SELECT 1 FROM public.users u
        WHERE u.id='00000000-0000-0000-0000-000000000010'::uuid
          AND u.tenant_id=d.tenant_id
          AND ((d.kind='email' AND d.identifier=u.email)
            OR (d.kind='username' AND d.identifier=u.username))
      ) THEN 'historical-control-plane-seed'
      WHEN d.tenant_id='abababab-0000-4000-8000-000000000001'::uuid
        THEN 'populated-upgrade-fixture'
      ELSE 'other' END AS provenance,
      count(*) AS n
    FROM differences d GROUP BY 1,2,3 ORDER BY 1,2,3
  LOOP
    IF detail.direction='missing' AND detail.kind='email' AND detail.provenance='historical-control-plane-seed' THEN
      known_missing := known_missing + detail.n;
    END IF;
    RAISE NOTICE 'B01_LOGIN_DELTA direction=% kind=% provenance=% count=%',
      detail.direction,detail.kind,detail.provenance,detail.n;
  END LOOP;
  IF current_setting('b01.legacy_baseline',true)='on' THEN
    IF (SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1) <> '20261215.2'
       OR delta_auth <> 0 OR delta_login <> 1 OR known_missing <> 1 THEN
      RAISE EXCEPTION 'B01_BASELINE_UNEXPECTED auth_delta=% login_delta=% known_missing=%',delta_auth,delta_login,known_missing;
    END IF;
    RAISE NOTICE 'B01_HISTORICAL_SEED_MISSING_REPRODUCED=1';
  ELSIF delta_auth <> 0 OR delta_login <> 0 THEN
    RAISE EXCEPTION 'B01_INDEX_PARITY_FAILED auth_delta=% login_delta=%',delta_auth,delta_login;
  END IF;
  RAISE NOTICE 'B01_PHYSICAL_COUNTS users=% refresh=% reset=% auth_index=% login_index=%',
    (SELECT count(*) FROM public.users),(SELECT count(*) FROM public.refresh_tokens),
    (SELECT count(*) FROM public.password_reset_tokens),(SELECT count(*) FROM public.auth_token_tenant_index),
    (SELECT count(*) FROM public.login_tenant_index);
END $proof$;
COMMIT;
\if :{?b01_legacy_baseline}
SELECT 'B01_HISTORICAL_BASELINE=RED_REPRODUCED';
\else
SELECT 'B01_POPULATED_BIDIRECTIONAL_PARITY=PASS';
\endif
