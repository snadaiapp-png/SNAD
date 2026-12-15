-- C4-ACL-03 / #1462. Forward-only separated topology remediation.
-- The source remains FORCE RLS. The global owner directory remains readable.
-- Never modify historical migrations, synthesize missing mappings, or weaken RLS.
-- Two deferred FKs enforce exact ownership in BOTH directions at commit.
-- Existing missing/orphan/mismatched mappings abort this migration atomically.
-- Owner-as-runner fixtures are validate-only, never separated certification.
DO $migration$
DECLARE
  topology text := current_setting('sanad.deployment_topology', true);
  runtime_oid oid;
  owner_oid oid;
  source_oid oid := to_regclass('public.tenant_subscriptions');
  map_oid oid := to_regclass('public.platform_subscription_owners');
  fn oid;
  fn_name text;
  grantee record;
  reachable record;
  map_acl_before jsonb;
  map_acl_after jsonb;
  source_acl_before jsonb;
  source_acl_after jsonb;
BEGIN
  SELECT oid INTO runtime_oid FROM pg_roles WHERE rolname='sanad'
    AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb;
  SELECT oid INTO owner_oid FROM pg_roles WHERE rolname='sanad_migrator'
    AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole;
  IF runtime_oid IS NULL OR owner_oid IS NULL OR source_oid IS NULL OR map_oid IS NULL
     OR to_regprocedure('public.fn_sync_subscription_owner()') IS NULL
     OR to_regprocedure('public.fn_delete_subscription_owner()') IS NULL THEN
    RAISE EXCEPTION 'C4_OWNER_PRECONDITION_FAILED' USING ERRCODE='42501';
  END IF;
  IF topology IS NULL OR topology='migration-fixture' THEN
    RAISE WARNING 'SANAD_TOPOLOGY_FIXTURE: C4-ACL-03 validate-only; no separation certification';
    RETURN;
  END IF;
  IF topology <> 'separated' OR current_user <> 'sanad_migrator'
     OR pg_has_role(runtime_oid,owner_oid,'MEMBER')
     OR NOT EXISTS (SELECT 1 FROM pg_class WHERE oid=source_oid AND relowner=owner_oid
                    AND relkind='r' AND relrowsecurity AND relforcerowsecurity)
     OR NOT EXISTS (SELECT 1 FROM pg_class WHERE oid=map_oid AND relowner=owner_oid
                    AND relkind='r' AND NOT relrowsecurity)
     OR has_schema_privilege(runtime_oid,'public','CREATE') THEN
    RAISE EXCEPTION 'C4_OWNER_SEPARATION_REQUIRED' USING ERRCODE='42501';
  END IF;
  LOCK TABLE public.tenant_subscriptions, public.platform_subscription_owners IN SHARE ROW EXCLUSIVE MODE;
  -- Check both existing routines and their exact trigger attachment before replacement.
  IF (SELECT count(*) FROM pg_proc WHERE oid IN
      (to_regprocedure('public.fn_sync_subscription_owner()'),to_regprocedure('public.fn_delete_subscription_owner()'))
      AND proowner=owner_oid AND prorettype='pg_catalog.trigger'::regtype AND NOT prosecdef) <> 2
     OR (SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgfoid IN
      (to_regprocedure('public.fn_sync_subscription_owner()'),to_regprocedure('public.fn_delete_subscription_owner()'))) <> 2
     OR NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid=source_oid AND tgname='trg_sync_subscription_owner'
        AND tgfoid=to_regprocedure('public.fn_sync_subscription_owner()') AND tgtype=21 AND tgenabled='O')
     OR NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid=source_oid AND tgname='trg_delete_subscription_owner'
        AND tgfoid=to_regprocedure('public.fn_delete_subscription_owner()') AND tgtype=9 AND tgenabled='O') THEN
    RAISE EXCEPTION 'C4_OWNER_TRIGGER_BASELINE_MISMATCH' USING ERRCODE='42501';
  END IF;

  -- These two routines have no user parameters or dynamic SQL. Their only
  -- write target is the directory, and the trigger identity is pinned.
  EXECUTE $ddl$
    CREATE OR REPLACE FUNCTION public.fn_sync_subscription_owner()
    RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = pg_catalog, public, pg_temp
    AS $body$
    BEGIN
      IF TG_RELID <> 'public.tenant_subscriptions'::regclass
         OR TG_NAME <> 'trg_sync_subscription_owner' OR TG_LEVEL <> 'ROW'
         OR TG_WHEN <> 'AFTER' OR TG_OP NOT IN ('INSERT','UPDATE') THEN
        RAISE EXCEPTION 'C4_OWNER_UNTRUSTED_SYNC_TRIGGER' USING ERRCODE='42501';
      END IF;
      IF TG_OP='UPDATE' THEN
        IF OLD.id IS DISTINCT FROM NEW.id THEN
          DELETE FROM public.platform_subscription_owners WHERE subscription_id=OLD.id;
        END IF;
      END IF;
      INSERT INTO public.platform_subscription_owners(subscription_id,tenant_id,updated_at)
      VALUES (NEW.id,NEW.tenant_id,pg_catalog.now())
      ON CONFLICT (subscription_id) DO UPDATE
        SET tenant_id=EXCLUDED.tenant_id, updated_at=pg_catalog.now();
      RETURN NEW;
    END $body$
  $ddl$;
  EXECUTE $ddl$
    CREATE OR REPLACE FUNCTION public.fn_delete_subscription_owner()
    RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = pg_catalog, public, pg_temp
    AS $body$
    BEGIN
      IF TG_RELID <> 'public.tenant_subscriptions'::regclass
         OR TG_NAME <> 'trg_delete_subscription_owner' OR TG_LEVEL <> 'ROW'
         OR TG_WHEN <> 'AFTER' OR TG_OP <> 'DELETE' THEN
        RAISE EXCEPTION 'C4_OWNER_UNTRUSTED_DELETE_TRIGGER' USING ERRCODE='42501';
      END IF;
      DELETE FROM public.platform_subscription_owners WHERE subscription_id=OLD.id;
      RETURN OLD;
    END $body$
  $ddl$;
  DROP TRIGGER trg_sync_subscription_owner ON public.tenant_subscriptions;
  CREATE TRIGGER trg_sync_subscription_owner AFTER INSERT OR UPDATE OF id,tenant_id
    ON public.tenant_subscriptions FOR EACH ROW EXECUTE FUNCTION public.fn_sync_subscription_owner();

  -- Existing triggers do not require runtime EXECUTE; only trigger creation
  -- checks it. Revoke every non-owner direct EXECUTE, including PUBLIC.
  FOREACH fn_name IN ARRAY ARRAY['fn_sync_subscription_owner','fn_delete_subscription_owner'] LOOP
    fn := to_regprocedure('public.'||fn_name||'()');
    EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM PUBLIC',fn_name);
    FOR grantee IN SELECT DISTINCT r.rolname FROM pg_proc p
      CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
      JOIN pg_roles r ON r.oid=a.grantee
      WHERE p.oid=fn AND a.grantee<>owner_oid LOOP
      EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM %I',fn_name,grantee.rolname);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_proc p CROSS JOIN LATERAL
        aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
        WHERE p.oid=fn AND a.grantee<>owner_oid AND a.privilege_type='EXECUTE')
       OR NOT EXISTS (SELECT 1 FROM pg_proc WHERE oid=fn AND proowner=owner_oid
         AND prosecdef AND proconfig=ARRAY['search_path=pg_catalog, public, pg_temp']) THEN
      RAISE EXCEPTION 'C4_OWNER_FUNCTION_ACL_FAILED function=%',fn_name USING ERRCODE='42501';
    END IF;
  END LOOP;

  REVOKE INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER ON public.platform_subscription_owners FROM sanad;
  IF NOT has_table_privilege(runtime_oid,map_oid,'SELECT') THEN
    RAISE EXCEPTION 'C4_OWNER_LOOKUP_LOST' USING ERRCODE='42501';
  END IF;
  FOR reachable IN SELECT oid,rolname FROM pg_roles
      WHERE oid=runtime_oid OR pg_has_role(runtime_oid,oid,'MEMBER') LOOP
    IF reachable.oid=owner_oid
       OR has_any_column_privilege(reachable.oid,map_oid,'INSERT')
       OR has_any_column_privilege(reachable.oid,map_oid,'UPDATE')
       OR has_table_privilege(reachable.oid,map_oid,'DELETE')
       OR has_table_privilege(reachable.oid,map_oid,'TRUNCATE')
       OR has_table_privilege(reachable.oid,map_oid,'TRIGGER')
       OR has_table_privilege(reachable.oid,source_oid,'TRIGGER')
       OR has_table_privilege(reachable.oid,source_oid,'TRUNCATE')
       OR has_function_privilege(reachable.oid,'public.fn_sync_subscription_owner()','EXECUTE')
       OR has_function_privilege(reachable.oid,'public.fn_delete_subscription_owner()','EXECUTE')
       OR has_schema_privilege(reachable.oid,'public','CREATE') THEN
      RAISE EXCEPTION 'C4_OWNER_REACHABLE_WRITER role=%',reachable.rolname USING ERRCODE='42501';
    END IF;
  END LOOP;

  -- The source has an existing unique (tenant_id,id) key (used by operating-unit FKs).
  -- PG17.6 RI_Initial_Check overlooks FORCE RLS for table owners.
  -- Force native per-row validation by revoking SELECT ONLY on the referencing
  -- table for each FK, restoring it before reversing direction. The referenced
  -- table must remain readable for the native SELECT FOR KEY SHARE check.
  -- No RLS changes; any error rolls back the migration.
  ALTER TABLE public.platform_subscription_owners
    ADD CONSTRAINT uq_c4_owner_tenant_subscription UNIQUE (tenant_id,subscription_id);
  SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY a.grantor,a.grantee,a.privilege_type,a.is_grantable),'[]'::jsonb)
    INTO map_acl_before FROM pg_class c CROSS JOIN LATERAL
    aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a WHERE c.oid=map_oid;
  SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY a.grantor,a.grantee,a.privilege_type,a.is_grantable),'[]'::jsonb)
    INTO source_acl_before FROM pg_class c CROSS JOIN LATERAL
    aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a WHERE c.oid=source_oid;
  IF NOT EXISTS (SELECT 1 FROM pg_class c CROSS JOIN LATERAL
      aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a
      WHERE c.oid=map_oid AND a.grantee=owner_oid AND a.grantor=owner_oid
        AND a.privilege_type='SELECT' AND NOT a.is_grantable) THEN
    RAISE EXCEPTION 'C4_OWNER_VALIDATION_ACL_BASELINE_UNEXPECTED' USING ERRCODE='42501';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_class c CROSS JOIN LATERAL
      aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a
      WHERE c.oid=source_oid AND a.grantee=owner_oid AND a.grantor=owner_oid
        AND a.privilege_type='SELECT' AND NOT a.is_grantable) THEN
    RAISE EXCEPTION 'C4_OWNER_VALIDATION_ACL_BASELINE_UNEXPECTED' USING ERRCODE='42501';
  END IF;
  REVOKE SELECT ON public.platform_subscription_owners FROM sanad_migrator;
  IF has_any_column_privilege(owner_oid,map_oid,'SELECT') THEN
    RAISE EXCEPTION 'C4_OWNER_VALIDATION_FALLBACK_NOT_ENFORCED' USING ERRCODE='42501';
  END IF;
  ALTER TABLE public.platform_subscription_owners ADD CONSTRAINT fk_c4_owner_source
    FOREIGN KEY (tenant_id,subscription_id) REFERENCES public.tenant_subscriptions(tenant_id,id)
    DEFERRABLE INITIALLY DEFERRED;
  GRANT SELECT ON public.platform_subscription_owners TO sanad_migrator;
  REVOKE SELECT ON public.tenant_subscriptions FROM sanad_migrator;
  IF has_any_column_privilege(owner_oid,source_oid,'SELECT') THEN
    RAISE EXCEPTION 'C4_OWNER_VALIDATION_FALLBACK_NOT_ENFORCED' USING ERRCODE='42501';
  END IF;
  ALTER TABLE public.tenant_subscriptions ADD CONSTRAINT fk_c4_source_owner
    FOREIGN KEY (tenant_id,id) REFERENCES public.platform_subscription_owners(tenant_id,subscription_id)
    DEFERRABLE INITIALLY DEFERRED;
  GRANT SELECT ON public.tenant_subscriptions TO sanad_migrator;
  SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY a.grantor,a.grantee,a.privilege_type,a.is_grantable),'[]'::jsonb)
    INTO map_acl_after FROM pg_class c CROSS JOIN LATERAL
    aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a WHERE c.oid=map_oid;
  SELECT coalesce(jsonb_agg(to_jsonb(a) ORDER BY a.grantor,a.grantee,a.privilege_type,a.is_grantable),'[]'::jsonb)
    INTO source_acl_after FROM pg_class c CROSS JOIN LATERAL
    aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a WHERE c.oid=source_oid;
  IF map_acl_before IS DISTINCT FROM map_acl_after OR source_acl_before IS DISTINCT FROM source_acl_after THEN
    RAISE EXCEPTION 'C4_OWNER_VALIDATION_ACL_RESTORE_MISMATCH' USING ERRCODE='42501';
  END IF;
  RAISE NOTICE 'C4_OWNER_NATIVE_FK_VALIDATION_ACL_RESTORED';
  IF (SELECT count(*) FROM pg_constraint WHERE
        ((conname='fk_c4_owner_source' AND conrelid=map_oid AND confrelid=source_oid)
         OR (conname='fk_c4_source_owner' AND conrelid=source_oid AND confrelid=map_oid))
        AND contype='f' AND convalidated AND condeferrable AND condeferred) <> 2 THEN
    RAISE EXCEPTION 'C4_OWNER_INTEGRITY_CONSTRAINTS_FAILED';
  END IF;
END $migration$;
