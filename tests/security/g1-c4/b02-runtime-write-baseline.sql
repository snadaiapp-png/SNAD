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
  m2 uuid := gen_random_uuid();
  mc uuid := gen_random_uuid();
  app uuid := gen_random_uuid();
  prod uuid := gen_random_uuid();
  pv uuid := gen_random_uuid();
  pr uuid := gen_random_uuid();
  pe uuid := gen_random_uuid();
  probe_code varchar(50) := 'B02_' || replace(gen_random_uuid()::text,'-','');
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
  INSERT INTO public.modules (id,code,name,status,enabled,created_at,updated_at) VALUES (m2,probe_code,'B02 module','INACTIVE',false,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.modules WHERE id=m2 AND enabled=false)
  THEN RAISE EXCEPTION 'modules insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|modules|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.modules SET enabled=true WHERE id=m2;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.modules WHERE id=m2 AND enabled=true)
  THEN RAISE EXCEPTION 'modules update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|modules|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.module_capabilities (id,module_id,code,name,capability_type,status,default_value,created_at,updated_at) VALUES (mc,m2,probe_code || '.ENABLED','B02 capability','BOOLEAN_CAPABILITY','ACTIVE','false',now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.module_capabilities WHERE id=mc AND default_value='false')
  THEN RAISE EXCEPTION 'module_capabilities insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|module_capabilities|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.module_capabilities SET default_value='true' WHERE id=mc;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.module_capabilities WHERE id=mc AND default_value='true')
  THEN RAISE EXCEPTION 'module_capabilities update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|module_capabilities|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.applications (id,code,name,status,created_at,updated_at) VALUES (app,probe_code,'B02 application','INACTIVE',now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.applications WHERE id=app AND status='INACTIVE')
  THEN RAISE EXCEPTION 'applications insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|applications|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.applications SET status='ACTIVE' WHERE id=app;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.applications WHERE id=app AND status='ACTIVE')
  THEN RAISE EXCEPTION 'applications update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|applications|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.application_iam_contracts (application_code,contract_version,status) VALUES (probe_code,'1.0','INACTIVE');
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.application_iam_contracts WHERE application_code=probe_code AND status='INACTIVE')
  THEN RAISE EXCEPTION 'application_iam_contracts insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|application_iam_contracts|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.application_iam_contracts SET status='ACTIVE' WHERE application_code=probe_code;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.application_iam_contracts WHERE application_code=probe_code AND status='ACTIVE')
  THEN RAISE EXCEPTION 'application_iam_contracts update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|application_iam_contracts|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.products (id,code,name,application_id,product_type,status,created_at,updated_at) VALUES (prod,probe_code,'B02 product',app,'ADD_ON','INACTIVE',now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.products WHERE id=prod AND status='INACTIVE')
  THEN RAISE EXCEPTION 'products insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|products|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.products SET status='ACTIVE' WHERE id=prod;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.products WHERE id=prod AND status='ACTIVE')
  THEN RAISE EXCEPTION 'products update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|products|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.plan_versions (id,plan_id,version_number,status,currency_code,monthly_price_minor,annual_price_minor,trial_days,max_users,max_organizations,storage_mb,created_at,updated_at) VALUES (pv,p,1,'DRAFT','SAR',100,1000,0,1,1,0,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv AND monthly_price_minor=100)
  THEN RAISE EXCEPTION 'plan_versions insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_versions|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.plan_versions SET monthly_price_minor=200 WHERE id=pv;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv AND monthly_price_minor=200)
  THEN RAISE EXCEPTION 'plan_versions update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_versions|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.prices (id,product_id,price_model,currency_code,base_amount_minor,created_at,updated_at) VALUES (pr,prod,'FLAT','SAR',100,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.prices WHERE id=pr AND base_amount_minor=100)
  THEN RAISE EXCEPTION 'prices insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|prices|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.prices SET base_amount_minor=200 WHERE id=pr;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.prices WHERE id=pr AND base_amount_minor=200)
  THEN RAISE EXCEPTION 'prices update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|prices|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.product_entitlements (id,product_id,module_id,module_enabled,capability_code,boolean_value,created_at,updated_at) VALUES (pe,prod,m2,false,probe_code || '.ENABLED',false,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.product_entitlements WHERE id=pe AND module_enabled=false AND boolean_value=false)
  THEN RAISE EXCEPTION 'product_entitlements insert readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|product_entitlements|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.product_entitlements SET module_enabled=true,boolean_value=true WHERE id=pe;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.product_entitlements WHERE id=pe AND module_enabled=true AND boolean_value=true)
  THEN RAISE EXCEPTION 'product_entitlements update readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|product_entitlements|UPDATE|SQLSTATE=00000|rows=1';
  SET CONSTRAINTS ALL IMMEDIATE;
  DELETE FROM public.product_entitlements WHERE id=pe;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.product_entitlements WHERE id=pe)
  THEN RAISE EXCEPTION 'product_entitlements delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|product_entitlements|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.prices WHERE id=pr;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.prices WHERE id=pr)
  THEN RAISE EXCEPTION 'prices delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|prices|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.plan_versions WHERE id=pv;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv)
  THEN RAISE EXCEPTION 'plan_versions delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|plan_versions|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.products WHERE id=prod;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.products WHERE id=prod)
  THEN RAISE EXCEPTION 'products delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|products|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.application_iam_contracts WHERE application_code=probe_code;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.application_iam_contracts WHERE application_code=probe_code)
  THEN RAISE EXCEPTION 'application_iam_contracts delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|application_iam_contracts|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.applications WHERE id=app;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.applications WHERE id=app)
  THEN RAISE EXCEPTION 'applications delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|applications|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.module_capabilities WHERE id=mc;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.module_capabilities WHERE id=mc)
  THEN RAISE EXCEPTION 'module_capabilities delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|module_capabilities|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.modules WHERE id=m2;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.modules WHERE id=m2)
  THEN RAISE EXCEPTION 'modules delete readback failed'; END IF;
  RAISE NOTICE 'B02_EXPOSURE|modules|DELETE|SQLSTATE=00000|rows=1';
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
