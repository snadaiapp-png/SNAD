-- #1591 B01: synthetic rows only, baseline reproduction, never production.
\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned
BEGIN;
DO $guard$
BEGIN
 IF current_database() <> 'separation_cert' OR current_user <> 'postgres'
 OR session_user <> 'postgres' OR inet_server_addr() IS NOT NULL
 OR current_setting('server_version_num')::int <> 170006
 OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
 OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
 OR (SELECT string_agg(datname,',' ORDER BY datname) FROM pg_database WHERE NOT datistemplate) IS DISTINCT FROM 'postgres,separation_cert'
 THEN RAISE EXCEPTION 'B01_BASELINE_ISOLATION_FAILED'; END IF;
 IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad' AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb)
 OR EXISTS (SELECT 1 FROM pg_class WHERE oid IN ('public.auth_token_tenant_index'::regclass,'public.login_tenant_index'::regclass) AND (relowner <> 'sanad_migrator'::regrole OR relrowsecurity))
 THEN RAISE EXCEPTION 'B01_BASELINE_ROLE_OR_OWNER_FAILED'; END IF;
 IF EXISTS (SELECT 1 FROM public.auth_token_tenant_index WHERE token_hash='b01-ci-synthetic-not-a-token')
 OR EXISTS (SELECT 1 FROM public.login_tenant_index WHERE identifier='b01-ci-synthetic@example.invalid')
 THEN RAISE EXCEPTION 'B01_BASELINE_FIXTURE_COLLISION'; END IF;
END $guard$;
SET LOCAL ROLE sanad;
DO $probe$
DECLARE n integer;
BEGIN
 IF current_user <> 'sanad' THEN RAISE EXCEPTION 'B01_RUNTIME_ROLE_FAILED'; END IF;
 INSERT INTO public.auth_token_tenant_index(kind,token_hash,tenant_id,user_id)
 VALUES ('refresh','b01-ci-synthetic-not-a-token','b0100000-0000-4000-8000-000000000001','b0100000-0000-4000-8000-000000000002');
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>1 THEN RAISE EXCEPTION 'B01_AUTH_INSERT_ROWCOUNT=%',n; END IF;
 RAISE NOTICE 'B01_AUTH_DIRECT_INSERT=REPRODUCED';
 UPDATE public.auth_token_tenant_index SET tenant_id='b0100000-0000-4000-8000-000000000003'
 WHERE kind='refresh' AND token_hash='b01-ci-synthetic-not-a-token';
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>1 THEN RAISE EXCEPTION 'B01_AUTH_UPDATE_ROWCOUNT=%',n; END IF;
 RAISE NOTICE 'B01_AUTH_DIRECT_UPDATE=REPRODUCED';
 IF NOT EXISTS (SELECT 1 FROM public.auth_token_tenant_index WHERE kind='refresh' AND token_hash='b01-ci-synthetic-not-a-token' AND tenant_id='b0100000-0000-4000-8000-000000000003') THEN RAISE EXCEPTION 'B01_AUTH_READBACK_FAILED'; END IF;
 DELETE FROM public.auth_token_tenant_index WHERE kind='refresh' AND token_hash='b01-ci-synthetic-not-a-token';
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>1 THEN RAISE EXCEPTION 'B01_AUTH_DELETE_ROWCOUNT=%',n; END IF;
 RAISE NOTICE 'B01_AUTH_DIRECT_DELETE=REPRODUCED';
 INSERT INTO public.login_tenant_index(kind,identifier,tenant_id)
 VALUES ('email','b01-ci-synthetic@example.invalid','b0100000-0000-4000-8000-000000000001');
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>1 THEN RAISE EXCEPTION 'B01_LOGIN_INSERT_ROWCOUNT=%',n; END IF;
 RAISE NOTICE 'B01_LOGIN_DIRECT_INSERT=REPRODUCED';
 IF NOT EXISTS (SELECT 1 FROM public.login_tenant_index WHERE identifier='b01-ci-synthetic@example.invalid' AND tenant_id='b0100000-0000-4000-8000-000000000001') THEN RAISE EXCEPTION 'B01_LOGIN_READBACK_FAILED'; END IF;
 DELETE FROM public.login_tenant_index WHERE kind='email' AND identifier='b01-ci-synthetic@example.invalid' AND tenant_id='b0100000-0000-4000-8000-000000000001';
 GET DIAGNOSTICS n=ROW_COUNT;
 IF n<>1 THEN RAISE EXCEPTION 'B01_LOGIN_DELETE_ROWCOUNT=%',n; END IF;
 RAISE NOTICE 'B01_LOGIN_DIRECT_DELETE=REPRODUCED';
END $probe$;
ROLLBACK;
SELECT 'B01_BASELINE_EXPOSURE_REPRODUCED_5_OF_5_ROLLED_BACK';
