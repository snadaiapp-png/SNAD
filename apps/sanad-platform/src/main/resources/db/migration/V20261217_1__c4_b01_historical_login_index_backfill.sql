-- C4 B01: fill historical pre-auth login mappings omitted before trigger creation.
-- Forward-only. No historical checksum changes, role grants, source-row edits
-- or RLS relaxation. Unexpected stale/forged mappings abort atomically.
DO $repair$
DECLARE
  topology text := current_setting('sanad.deployment_topology',true);
  owner_oid oid := to_regrole('sanad_migrator');
  runtime_oid oid := to_regrole('sanad');
  tenant uuid;
  mac text;
  hmac_schema text;
  inserted bigint;
BEGIN
  IF topology IS NULL OR topology='migration-fixture' THEN
    RAISE WARNING 'SANAD_TOPOLOGY_FIXTURE: B01 historical backfill validate-only; no separation certification';
    RETURN;
  END IF;
  IF topology <> 'separated' OR current_user <> 'sanad_migrator'
     OR owner_oid IS NULL OR runtime_oid IS NULL
     OR pg_has_role(runtime_oid,owner_oid,'MEMBER')
     OR EXISTS (SELECT 1 FROM pg_roles WHERE oid IN (owner_oid,runtime_oid)
       AND (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb))
     OR has_schema_privilege(runtime_oid,'public','CREATE')
  THEN RAISE EXCEPTION 'B01_BACKFILL_SEPARATION_REQUIRED' USING ERRCODE='42501'; END IF;
  PERFORM set_config('search_path','pg_catalog, pg_temp',true);
  LOCK TABLE public.tenants,public.users,public.login_tenant_index IN SHARE ROW EXCLUSIVE MODE;
  IF NOT EXISTS (SELECT 1 FROM pg_class WHERE oid='public.users'::regclass
      AND relowner=owner_oid AND relrowsecurity AND relforcerowsecurity)
     OR NOT EXISTS (SELECT 1 FROM pg_class WHERE oid='public.login_tenant_index'::regclass
      AND relowner=owner_oid AND NOT relrowsecurity)
     OR NOT EXISTS (SELECT 1 FROM pg_class WHERE oid='public.tenants'::regclass
      AND NOT relrowsecurity)
     OR NOT EXISTS (SELECT 1 FROM pg_constraint c
      WHERE c.conrelid='public.users'::regclass AND c.confrelid='public.tenants'::regclass
        AND c.contype='f' AND c.convalidated
        AND c.conkey=ARRAY[(SELECT attnum FROM pg_attribute WHERE attrelid=c.conrelid AND attname='tenant_id')]
        AND c.confkey=ARRAY[(SELECT attnum FROM pg_attribute WHERE attrelid=c.confrelid AND attname='id')])
     OR NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.users'::regclass
      AND attname='tenant_id' AND attnotnull)
  THEN RAISE EXCEPTION 'B01_BACKFILL_SOURCE_CONTRACT_FAILED'; END IF;
  IF NOT has_table_privilege(runtime_oid,'public.login_tenant_index','SELECT')
     OR has_any_column_privilege(runtime_oid,'public.login_tenant_index','INSERT')
     OR has_any_column_privilege(runtime_oid,'public.login_tenant_index','UPDATE')
     OR has_table_privilege(runtime_oid,'public.login_tenant_index','DELETE,TRUNCATE,TRIGGER,REFERENCES,MAINTAIN')
  THEN RAISE EXCEPTION 'B01_BACKFILL_RUNTIME_ACL_FAILED'; END IF;
  SELECT n.nspname INTO hmac_schema
  FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
    JOIN pg_depend d ON d.classid='pg_proc'::regclass AND d.objid=p.oid AND d.deptype='e'
      AND d.refclassid='pg_extension'::regclass
    JOIN pg_extension e ON e.oid=d.refobjid AND e.extname='pgcrypto'
  WHERE p.proname='hmac' AND p.proargtypes='17 17 25'::oidvector;
  IF hmac_schema IS NULL
     OR NOT EXISTS (SELECT 1 FROM public.platform_tenant_ctx_keys WHERE status='ACTIVE')
     OR NOT EXISTS (SELECT 1 FROM public.platform_ctx_enforce WHERE flag='ON')
  THEN RAISE EXCEPTION 'B01_BACKFILL_SIGNED_SCOPE_REQUIRED'; END IF;
  CREATE TEMP TABLE b01_login_expected (kind text NOT NULL,identifier text NOT NULL,
    tenant_id uuid NOT NULL,PRIMARY KEY(kind,identifier,tenant_id)) ON COMMIT DROP;
  FOR tenant IN SELECT id FROM public.tenants ORDER BY id LOOP
    -- The existing operator-provisioned key remains inside the DB. No key or
    -- MAC is persisted or emitted; the migrator uses the same signed scope API.
    EXECUTE format('SELECT encode(%I.hmac(convert_to($1::text || '':'' || txid_current()::text || '':'' || pg_backend_pid()::text,''UTF8''),secret,''sha256''),''hex'') FROM public.platform_tenant_ctx_keys WHERE status=''ACTIVE'' ORDER BY created_at DESC,key_id LIMIT 1',hmac_schema)
      INTO mac USING tenant;
    IF mac IS NULL THEN RAISE EXCEPTION 'B01_BACKFILL_MAC_MISSING'; END IF;
    IF NOT public.app_bind_tenant_ctx(tenant,mac) THEN RAISE EXCEPTION 'B01_BACKFILL_SCOPE_BIND_FAILED'; END IF;
    IF public.app_tenant_ctx_text() IS DISTINCT FROM tenant::text
    THEN RAISE EXCEPTION 'B01_BACKFILL_SCOPE_VERIFY_FAILED'; END IF;
    INSERT INTO pg_temp.b01_login_expected(kind,identifier,tenant_id)
      SELECT 'email',email,tenant_id FROM public.users WHERE tenant_id=tenant
      UNION
      SELECT 'username',username,tenant_id FROM public.users
        WHERE tenant_id=tenant AND username IS NOT NULL AND username<>email;
  END LOOP;
  PERFORM set_config('app.tenant_id','',true);
  PERFORM set_config('app.ctx_mac','',true);
  IF EXISTS (SELECT kind,identifier,tenant_id FROM public.login_tenant_index
      EXCEPT SELECT kind,identifier,tenant_id FROM pg_temp.b01_login_expected)
  THEN RAISE EXCEPTION 'B01_BACKFILL_UNEXPECTED_EXISTING_MAPPING'; END IF;
  INSERT INTO public.login_tenant_index(kind,identifier,tenant_id)
    SELECT kind,identifier,tenant_id FROM pg_temp.b01_login_expected
    ON CONFLICT(kind,identifier,tenant_id) DO NOTHING;
  GET DIAGNOSTICS inserted=ROW_COUNT;
  IF EXISTS (SELECT kind,identifier,tenant_id FROM pg_temp.b01_login_expected
      EXCEPT SELECT kind,identifier,tenant_id FROM public.login_tenant_index)
     OR EXISTS (SELECT kind,identifier,tenant_id FROM public.login_tenant_index
      EXCEPT SELECT kind,identifier,tenant_id FROM pg_temp.b01_login_expected)
  THEN RAISE EXCEPTION 'B01_BACKFILL_FINAL_PARITY_FAILED'; END IF;
  RAISE NOTICE 'B01_HISTORICAL_LOGIN_BACKFILL inserted=%',inserted;
END $repair$;
