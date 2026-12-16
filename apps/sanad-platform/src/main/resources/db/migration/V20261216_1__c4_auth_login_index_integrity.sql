-- C4 B01 / #1591. Forward-only separated-topology index integrity.
-- Preserve pre-auth reads and signed FORCE RLS. No source-row reads by definer.
-- Existing rows are not rewritten; no production execution authorization.
DO $migration$
DECLARE
  topology text := current_setting('sanad.deployment_topology',true);
  owner_oid oid := to_regrole('sanad_migrator');
  runtime_oid oid := to_regrole('sanad');
  obj text;
  fn text;
  g record;
  reachable record;
BEGIN
  IF topology IS NULL OR topology='migration-fixture' THEN
    RAISE WARNING 'SANAD_TOPOLOGY_FIXTURE: B01 validate-only; no separation certification';
    RETURN;
  END IF;
  IF topology <> 'separated' OR current_user <> 'sanad_migrator'
     OR owner_oid IS NULL OR runtime_oid IS NULL
     OR pg_has_role(runtime_oid,owner_oid,'MEMBER')
     OR EXISTS (SELECT 1 FROM pg_roles WHERE oid IN (owner_oid,runtime_oid)
       AND (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb))
     OR has_schema_privilege(runtime_oid,'public','CREATE') THEN
    RAISE EXCEPTION 'B01_SEPARATION_REQUIRED' USING ERRCODE='42501';
  END IF;
  LOCK TABLE public.users,public.refresh_tokens,public.password_reset_tokens,
    public.auth_token_tenant_index,public.login_tenant_index IN SHARE ROW EXCLUSIVE MODE;
  FOREACH obj IN ARRAY ARRAY['users','refresh_tokens','password_reset_tokens'] LOOP
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE oid=to_regclass('public.'||obj)
      AND relowner=owner_oid AND relrowsecurity AND relforcerowsecurity) THEN
      RAISE EXCEPTION 'B01_SOURCE_RLS_OR_OWNER %',obj USING ERRCODE='42501';
    END IF;
  END LOOP;
  FOREACH obj IN ARRAY ARRAY['auth_token_tenant_index','login_tenant_index'] LOOP
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE oid=to_regclass('public.'||obj)
      AND relowner=owner_oid AND NOT relrowsecurity) THEN
      RAISE EXCEPTION 'B01_INDEX_OWNER_OR_RLS %',obj USING ERRCODE='42501';
    END IF;
  END LOOP;
  IF (SELECT count(*) FROM pg_proc WHERE oid IN
    ('public.sync_auth_token_tenant_index()'::regprocedure,'public.sync_login_tenant_index()'::regprocedure)
    AND proowner=owner_oid AND prorettype='trigger'::regtype)<>2
    OR (SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgfoid IN
    ('public.sync_auth_token_tenant_index()'::regprocedure,'public.sync_login_tenant_index()'::regprocedure))<>3
    OR (SELECT count(*) FROM pg_trigger t JOIN (VALUES
      ('public.users','users_sync_login_tenant_index','public.sync_login_tenant_index()',0),
      ('public.refresh_tokens','refresh_tokens_tenant_index_sync','public.sync_auth_token_tenant_index()',1),
      ('public.password_reset_tokens','password_reset_tokens_tenant_index_sync','public.sync_auth_token_tenant_index()',1)
    ) v(rel,name,func,nargs) ON t.tgrelid=to_regclass(v.rel) AND t.tgname=v.name
    AND t.tgfoid=to_regprocedure(v.func) AND t.tgnargs=v.nargs
    WHERE t.tgtype=29 AND t.tgenabled='O')<>3 THEN
    RAISE EXCEPTION 'B01_TRIGGER_BASELINE_MISMATCH' USING ERRCODE='42501';
  END IF;
  EXECUTE $ddl$
CREATE OR REPLACE FUNCTION public.sync_auth_token_tenant_index()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $fn$
BEGIN
  IF TG_LEVEL <> 'ROW' OR TG_WHEN <> 'AFTER' OR
     NOT ((TG_RELID = 'public.refresh_tokens'::regclass AND TG_NAME = 'refresh_tokens_tenant_index_sync') OR
          (TG_RELID = 'public.password_reset_tokens'::regclass AND TG_NAME = 'password_reset_tokens_tenant_index_sync')) THEN
    RAISE EXCEPTION 'B01_AUTH_TRIGGER_CONFINEMENT' USING ERRCODE='42501';
  END IF;
  IF TG_TABLE_SCHEMA <> 'public' OR TG_NARGS <> 1 OR
     NOT ((TG_TABLE_NAME='refresh_tokens' AND TG_ARGV[0]='refresh') OR
          (TG_TABLE_NAME='password_reset_tokens' AND TG_ARGV[0]='password_reset')) THEN
    RAISE EXCEPTION 'AUTH_TOKEN_INDEX_TRIGGER_CONTRACT' USING ERRCODE='23514';
  END IF;
  IF TG_OP='INSERT' THEN
    INSERT INTO public.auth_token_tenant_index(kind,token_hash,tenant_id,user_id)
    VALUES(TG_ARGV[0],NEW.token_hash,NEW.tenant_id,NEW.user_id)
    ON CONFLICT(kind,token_hash) DO UPDATE
      SET tenant_id=EXCLUDED.tenant_id,user_id=EXCLUDED.user_id;
    RETURN NEW;
  ELSIF TG_OP='DELETE' THEN
    DELETE FROM public.auth_token_tenant_index
      WHERE kind=TG_ARGV[0] AND token_hash=OLD.token_hash;
    RETURN OLD;
  ELSIF TG_OP='UPDATE' THEN
    -- Rotation creates a new token row. Status/expiry/revocation may change;
    -- its hash and trusted identity must not change or leave orphan pointers.
    IF ROW(NEW.token_hash,NEW.tenant_id,NEW.user_id) IS DISTINCT FROM
       ROW(OLD.token_hash,OLD.tenant_id,OLD.user_id) THEN
      RAISE EXCEPTION 'AUTH_TOKEN_IDENTITY_IMMUTABLE' USING ERRCODE='23514';
    END IF;
    UPDATE public.auth_token_tenant_index
      SET tenant_id=NEW.tenant_id,user_id=NEW.user_id
      WHERE kind=TG_ARGV[0] AND token_hash=NEW.token_hash;
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'AUTH_TOKEN_INDEX_TRIGGER_OPERATION' USING ERRCODE='23514';
END
$fn$;
  $ddl$;
  EXECUTE $ddl$
CREATE OR REPLACE FUNCTION public.sync_login_tenant_index()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO pg_catalog, pg_temp
AS $function$
BEGIN
    IF TG_RELID <> 'public.users'::regclass OR TG_NAME <> 'users_sync_login_tenant_index'
       OR TG_LEVEL <> 'ROW' OR TG_WHEN <> 'AFTER' OR TG_NARGS <> 0
       OR TG_OP NOT IN ('INSERT','UPDATE','DELETE') THEN
      RAISE EXCEPTION 'B01_LOGIN_TRIGGER_CONFINEMENT' USING ERRCODE='42501';
    END IF;
    IF TG_OP = 'DELETE' THEN
        DELETE FROM public.login_tenant_index
         WHERE tenant_id = OLD.tenant_id
           AND ((kind = 'email' AND identifier = OLD.email)
             OR (kind = 'username' AND identifier = OLD.username));
        RETURN OLD;
    END IF;

    IF TG_OP = 'UPDATE' THEN
        -- OLD.tenant_id is essential when moving a user to another tenant.
        DELETE FROM public.login_tenant_index
         WHERE tenant_id = OLD.tenant_id
           AND ((kind = 'email' AND identifier = OLD.email)
             OR (kind = 'username' AND identifier = OLD.username));
    END IF;

    INSERT INTO public.login_tenant_index(kind, identifier, tenant_id)
    VALUES ('email', NEW.email, NEW.tenant_id)
    ON CONFLICT (kind, identifier, tenant_id) DO NOTHING;

    IF NEW.username IS NOT NULL AND NEW.username <> NEW.email THEN
        INSERT INTO public.login_tenant_index(kind, identifier, tenant_id)
        VALUES ('username', NEW.username, NEW.tenant_id)
        ON CONFLICT (kind, identifier, tenant_id) DO NOTHING;
    END IF;

    RETURN NEW;
END;
$function$;
  $ddl$;
  FOREACH fn IN ARRAY ARRAY['sync_auth_token_tenant_index','sync_login_tenant_index'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM PUBLIC',fn);
    FOR g IN SELECT DISTINCT r.rolname FROM pg_proc p
      CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
      JOIN pg_roles r ON r.oid=a.grantee
      WHERE p.oid=to_regprocedure('public.'||fn||'()') AND a.grantee<>owner_oid LOOP
      EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM %I',fn,g.rolname);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_proc p CROSS JOIN LATERAL
      aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
      WHERE p.oid=to_regprocedure('public.'||fn||'()') AND a.grantee<>owner_oid)
      OR NOT EXISTS (SELECT 1 FROM pg_proc WHERE oid=to_regprocedure('public.'||fn||'()')
      AND proowner=owner_oid AND prosecdef AND proconfig=ARRAY['search_path=pg_catalog, pg_temp']) THEN
      RAISE EXCEPTION 'B01_FUNCTION_ACL %',fn USING ERRCODE='42501';
    END IF;
  END LOOP;
  FOREACH obj IN ARRAY ARRAY['auth_token_tenant_index','login_tenant_index'] LOOP
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON public.%I FROM sanad',obj);
    IF NOT has_table_privilege(runtime_oid,'public.'||obj,'SELECT') THEN
      RAISE EXCEPTION 'B01_LOOKUP_LOST %',obj USING ERRCODE='42501';
    END IF;
    FOR reachable IN SELECT oid,rolname FROM pg_roles WHERE oid=runtime_oid OR pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF has_any_column_privilege(reachable.oid,'public.'||obj,'INSERT')
         OR has_any_column_privilege(reachable.oid,'public.'||obj,'UPDATE')
         OR has_table_privilege(reachable.oid,'public.'||obj,'DELETE,TRUNCATE,TRIGGER,REFERENCES,MAINTAIN')
         OR has_schema_privilege(reachable.oid,'public','CREATE')
         OR has_function_privilege(reachable.oid,'public.sync_auth_token_tenant_index()','EXECUTE')
         OR has_function_privilege(reachable.oid,'public.sync_login_tenant_index()','EXECUTE') THEN
        RAISE EXCEPTION 'B01_REACHABLE_WRITER % %',obj,reachable.rolname USING ERRCODE='42501';
      END IF;
    END LOOP;
  END LOOP;
  FOREACH obj IN ARRAY ARRAY['users','refresh_tokens','password_reset_tokens'] LOOP
    FOR reachable IN SELECT oid FROM pg_roles WHERE oid=runtime_oid OR pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF has_table_privilege(reachable.oid,'public.'||obj,'TRIGGER,TRUNCATE') THEN
        RAISE EXCEPTION 'B01_SOURCE_TRIGGER_OR_TRUNCATE %',obj USING ERRCODE='42501';
      END IF;
    END LOOP;
  END LOOP;
END $migration$;
