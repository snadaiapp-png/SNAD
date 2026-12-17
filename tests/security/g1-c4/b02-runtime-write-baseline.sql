-- C4-B02 forensic baseline only (not a hardened-state acceptance gate).
-- Invoked by isolated GitHub Actions certification via a real sanad login.
-- No COMMIT; a failure closes the connection and rolls back.
BEGIN;
SET LOCAL statement_timeout = '20s';
SET LOCAL lock_timeout = '5s';
DO $b02$
DECLARE
  p uuid := gen_random_uuid();
  m uuid;
  e uuid := gen_random_uuid();
  s uuid := gen_random_uuid();
  existing_id uuid;
  old_enabled boolean;
  iam_code varchar(50);
  old_status varchar(20);
  new_status varchar(20);
  changed bigint;
BEGIN
  IF current_database() <> 'separation_cert'
     OR current_setting('server_version_num') <> '170006'
     OR current_setting('sanad.deployment_topology', true) IS DISTINCT FROM 'separated'
     OR session_user <> 'sanad' OR current_user <> 'sanad'
     OR inet_server_addr() IS DISTINCT FROM '127.0.0.1'::inet
     OR inet_server_port() IS DISTINCT FROM 5432
     OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad' AND rolcanlogin
                      AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb)
     OR pg_has_role('sanad','sanad_migrator','MEMBER')
     OR pg_has_role('sanad','sanad_control_plane','MEMBER')
  THEN RAISE EXCEPTION 'B02 unsafe topology or identity'; END IF;
  SELECT id INTO STRICT m FROM public.modules WHERE code='CRM';
  -- All new data is synthetic, transaction-local and never committed.
  INSERT INTO public.saas_plans (id,code,name,status,currency_code,monthly_price_minor,annual_price_minor,
      trial_days,max_users,max_organizations,storage_mb,created_at,updated_at)
    VALUES (p,'B02_PROBE_' || replace(p::text,'-',''),'B02 synthetic probe','INACTIVE','SAR',100,1000,0,1,1,0,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p AND monthly_price_minor=100)
  THEN RAISE EXCEPTION 'plan insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plans|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.saas_plans SET monthly_price_minor=200 WHERE id=p;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p AND monthly_price_minor=200)
  THEN RAISE EXCEPTION 'plan update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plans|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.plan_module_entitlements (id,plan_id,module_id,module_enabled,capability_code,capability_value,
      limit_value,created_at,updated_at)
    VALUES (e,p,m,false,'CRM.MAX_CONTACTS','1',1,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e AND module_enabled=false AND limit_value=1)
  THEN RAISE EXCEPTION 'module entitlement insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_module_entitlements|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.plan_module_entitlements SET module_enabled=true,limit_value=2,capability_value='2' WHERE id=e;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e AND module_enabled=true AND limit_value=2 AND capability_value='2')
  THEN RAISE EXCEPTION 'module entitlement update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_module_entitlements|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.saas_plan_entitlements (id,plan_id,feature_code,enabled,limit_value,created_at,updated_at)
    VALUES (s,p,'CRM',false,1,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s AND enabled=false AND limit_value=1)
  THEN RAISE EXCEPTION 'SaaS entitlement insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plan_entitlements|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.saas_plan_entitlements SET enabled=true,limit_value=2 WHERE id=s;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s AND enabled=true AND limit_value=2)
  THEN RAISE EXCEPTION 'SaaS entitlement update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plan_entitlements|UPDATE|SQLSTATE=00000|rows=1';
  SET CONSTRAINTS ALL IMMEDIATE;
  DELETE FROM public.plan_module_entitlements WHERE id=e;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e)
  THEN RAISE EXCEPTION 'module entitlement delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_module_entitlements|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.saas_plan_entitlements WHERE id=s;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s)
  THEN RAISE EXCEPTION 'SaaS entitlement delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plan_entitlements|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.saas_plans WHERE id=p;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p)
  THEN RAISE EXCEPTION 'plan delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|saas_plans|DELETE|SQLSTATE=00000|rows=1';
  -- Also prove modification of already-populated migration-seeded data;
  -- no application endpoint or administrator capability is used.
  SELECT e0.id,e0.module_enabled INTO STRICT existing_id,old_enabled
    FROM public.plan_module_entitlements e0 JOIN public.saas_plans p0 ON p0.id=e0.plan_id
    WHERE p0.code='STARTER' AND e0.module_id=m AND e0.capability_code='CRM.MAX_CONTACTS';
  UPDATE public.plan_module_entitlements SET module_enabled=NOT old_enabled WHERE id=existing_id;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=existing_id AND module_enabled=NOT old_enabled)
  THEN RAISE EXCEPTION 'seeded module entitlement mutation failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_module_entitlements|UPDATE_SEEDED|SQLSTATE=00000|rows=1';
  SELECT application_code,status INTO STRICT iam_code,old_status FROM public.application_iam_contracts ORDER BY application_code LIMIT 1;
  new_status := CASE WHEN old_status='ACTIVE' THEN 'INACTIVE' ELSE 'ACTIVE' END;
  UPDATE public.application_iam_contracts SET status=new_status WHERE application_code=iam_code;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.application_iam_contracts WHERE application_code=iam_code AND status=new_status)
  THEN RAISE EXCEPTION 'IAM metadata mutation readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|application_iam_contracts|UPDATE_SEEDED|SQLSTATE=00000|rows=1';
END
$b02$;
ROLLBACK;
\echo B02_BASELINE_ROLLBACK_COMPLETE
