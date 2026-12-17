-- C4-B02B RED: all 35 original runtime write probes must be denied.
-- This commit intentionally changes only the acceptance oracle for the remaining 20 probes.
-- No ACL/application migration is present yet; the isolated runtime-login gate MUST fail RED.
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
  existing_pe uuid := 'b0200000-0000-4000-8000-000000000002';
  probe_code varchar(50) := 'B02_' || replace(gen_random_uuid()::text,'-','');
  existing_id uuid;
  old_enabled boolean;
  iam_code varchar(50);
  old_status varchar(20);
  new_status varchar(20);
  changed bigint;
  tbl text;
  rel oid;
  reach record;
BEGIN
  IF current_database() NOT IN ('separation_cert','c4_owner_restore')
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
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
  SELECT id INTO STRICT mc FROM public.module_capabilities WHERE module_id=m AND code='CRM.MAX_CONTACTS';
  SELECT application_code,status INTO STRICT iam_code,old_status FROM public.application_iam_contracts ORDER BY application_code LIMIT 1;
  IF NOT EXISTS (SELECT 1 FROM public.product_entitlements WHERE id=existing_pe AND module_id=m AND capability_code='CRM.MAX_CONTACTS')
  THEN RAISE EXCEPTION 'B02A owner-created entitlement missing or unreadable'; END IF;
  -- All new data is synthetic, transaction-local and never committed.
  INSERT INTO public.saas_plans (id,code,name,status,currency_code,monthly_price_minor,annual_price_minor,
      trial_days,max_users,max_organizations,storage_mb,created_at,updated_at)
    VALUES (p,'B02_PROBE_' || replace(p::text,'-',''),'B02 synthetic probe','INACTIVE','SAR',100,1000,0,1,1,0,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p AND monthly_price_minor=100)
  THEN RAISE EXCEPTION 'plan insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plans|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.saas_plans SET monthly_price_minor=200 WHERE id=p;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p AND monthly_price_minor=200)
  THEN RAISE EXCEPTION 'plan update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plans|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.plan_module_entitlements (id,plan_id,module_id,module_enabled,capability_code,capability_value,
      limit_value,created_at,updated_at)
    VALUES (e,p,m,false,'CRM.MAX_CONTACTS','1',1,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e AND module_enabled=false AND limit_value=1)
  THEN RAISE EXCEPTION 'module entitlement insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_module_entitlements|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.plan_module_entitlements SET module_enabled=true,limit_value=2,capability_value='2' WHERE id=e;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e AND module_enabled=true AND limit_value=2 AND capability_value='2')
  THEN RAISE EXCEPTION 'module entitlement update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_module_entitlements|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.saas_plan_entitlements (id,plan_id,feature_code,enabled,limit_value,created_at,updated_at)
    VALUES (s,p,'CRM',false,1,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s AND enabled=false AND limit_value=1)
  THEN RAISE EXCEPTION 'SaaS entitlement insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plan_entitlements|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.saas_plan_entitlements SET enabled=true,limit_value=2 WHERE id=s;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s AND enabled=true AND limit_value=2)
  THEN RAISE EXCEPTION 'SaaS entitlement update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plan_entitlements|UPDATE|SQLSTATE=00000|rows=1';
  BEGIN
    INSERT INTO public.modules (id,code,name,status,enabled,created_at,updated_at) VALUES (m2,probe_code,'B02 module','INACTIVE',false,now(),now());
    RAISE EXCEPTION 'B02A unexpected permitted operation: modules INSERT';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|modules|INSERT|SQLSTATE=42501';
  END;
  BEGIN
    UPDATE public.modules SET enabled=true WHERE id=m;
    RAISE EXCEPTION 'B02A unexpected permitted operation: modules UPDATE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|modules|UPDATE|SQLSTATE=42501';
  END;
  BEGIN
    INSERT INTO public.module_capabilities (id,module_id,code,name,capability_type,status,default_value,created_at,updated_at) VALUES (gen_random_uuid(),m,probe_code || '.ENABLED','B02 capability','BOOLEAN_CAPABILITY','ACTIVE','false',now(),now());
    RAISE EXCEPTION 'B02A unexpected permitted operation: module_capabilities INSERT';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|module_capabilities|INSERT|SQLSTATE=42501';
  END;
  BEGIN
    UPDATE public.module_capabilities SET default_value='true' WHERE id=mc;
    RAISE EXCEPTION 'B02A unexpected permitted operation: module_capabilities UPDATE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|module_capabilities|UPDATE|SQLSTATE=42501';
  END;
  INSERT INTO public.applications (id,code,name,status,created_at,updated_at) VALUES (app,probe_code,'B02 application','INACTIVE',now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.applications WHERE id=app AND status='INACTIVE')
  THEN RAISE EXCEPTION 'applications insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: applications|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.applications SET status='ACTIVE' WHERE id=app;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.applications WHERE id=app AND status='ACTIVE')
  THEN RAISE EXCEPTION 'applications update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: applications|UPDATE|SQLSTATE=00000|rows=1';
  BEGIN
    INSERT INTO public.application_iam_contracts (application_code,contract_version,status) VALUES (probe_code,'1.0','INACTIVE');
    RAISE EXCEPTION 'B02A unexpected permitted operation: application_iam_contracts INSERT';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|application_iam_contracts|INSERT|SQLSTATE=42501';
  END;
  BEGIN
    UPDATE public.application_iam_contracts SET status='ACTIVE' WHERE application_code=iam_code;
    RAISE EXCEPTION 'B02A unexpected permitted operation: application_iam_contracts UPDATE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|application_iam_contracts|UPDATE|SQLSTATE=42501';
  END;
  INSERT INTO public.products (id,code,name,application_id,product_type,status,created_at,updated_at) VALUES (prod,probe_code,'B02 product',app,'ADD_ON','INACTIVE',now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.products WHERE id=prod AND status='INACTIVE')
  THEN RAISE EXCEPTION 'products insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: products|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.products SET status='ACTIVE' WHERE id=prod;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.products WHERE id=prod AND status='ACTIVE')
  THEN RAISE EXCEPTION 'products update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: products|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.plan_versions (id,plan_id,version_number,status,currency_code,monthly_price_minor,annual_price_minor,trial_days,max_users,max_organizations,storage_mb,created_at,updated_at) VALUES (pv,p,1,'DRAFT','SAR',100,1000,0,1,1,0,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv AND monthly_price_minor=100)
  THEN RAISE EXCEPTION 'plan_versions insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_versions|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.plan_versions SET monthly_price_minor=200 WHERE id=pv;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv AND monthly_price_minor=200)
  THEN RAISE EXCEPTION 'plan_versions update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_versions|UPDATE|SQLSTATE=00000|rows=1';
  INSERT INTO public.prices (id,product_id,price_model,currency_code,base_amount_minor,created_at,updated_at) VALUES (pr,prod,'FLAT','SAR',100,now(),now());
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.prices WHERE id=pr AND base_amount_minor=100)
  THEN RAISE EXCEPTION 'prices insert readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: prices|INSERT|SQLSTATE=00000|rows=1';
  UPDATE public.prices SET base_amount_minor=200 WHERE id=pr;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.prices WHERE id=pr AND base_amount_minor=200)
  THEN RAISE EXCEPTION 'prices update readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: prices|UPDATE|SQLSTATE=00000|rows=1';
  BEGIN
    INSERT INTO public.product_entitlements (id,product_id,module_id,module_enabled,capability_code,boolean_value,created_at,updated_at) VALUES (pe,prod,m,false,probe_code || '.ENABLED',false,now(),now());
    RAISE EXCEPTION 'B02A unexpected permitted operation: product_entitlements INSERT';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|product_entitlements|INSERT|SQLSTATE=42501';
  END;
  BEGIN
    UPDATE public.product_entitlements SET module_enabled=true,boolean_value=true WHERE id=existing_pe;
    RAISE EXCEPTION 'B02A unexpected permitted operation: product_entitlements UPDATE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|product_entitlements|UPDATE|SQLSTATE=42501';
  END;
  SET CONSTRAINTS ALL IMMEDIATE;
  BEGIN
    DELETE FROM public.product_entitlements WHERE id=existing_pe;
    RAISE EXCEPTION 'B02A unexpected permitted operation: product_entitlements DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|product_entitlements|DELETE|SQLSTATE=42501';
  END;
  DELETE FROM public.prices WHERE id=pr;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.prices WHERE id=pr)
  THEN RAISE EXCEPTION 'prices delete readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: prices|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.plan_versions WHERE id=pv;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.plan_versions WHERE id=pv)
  THEN RAISE EXCEPTION 'plan_versions delete readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_versions|DELETE|SQLSTATE=00000|rows=1';
  BEGIN
    DELETE FROM public.products WHERE id=prod;
    RAISE EXCEPTION 'B02A unexpected permitted operation: products DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|products|DELETE|SQLSTATE=42501';
  END;
  BEGIN
    DELETE FROM public.application_iam_contracts WHERE application_code=iam_code;
    RAISE EXCEPTION 'B02A unexpected permitted operation: application_iam_contracts DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|application_iam_contracts|DELETE|SQLSTATE=42501';
  END;
  BEGIN
    DELETE FROM public.applications WHERE id=app;
    RAISE EXCEPTION 'B02A unexpected permitted operation: applications DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|applications|DELETE|SQLSTATE=42501';
  END;
  BEGIN
    DELETE FROM public.module_capabilities WHERE id=mc;
    RAISE EXCEPTION 'B02A unexpected permitted operation: module_capabilities DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|module_capabilities|DELETE|SQLSTATE=42501';
  END;
  BEGIN
    DELETE FROM public.modules WHERE id=m;
    RAISE EXCEPTION 'B02A unexpected permitted operation: modules DELETE';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|modules|DELETE|SQLSTATE=42501';
  END;
  DELETE FROM public.plan_module_entitlements WHERE id=e;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=e)
  THEN RAISE EXCEPTION 'module entitlement delete readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_module_entitlements|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.saas_plan_entitlements WHERE id=s;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.saas_plan_entitlements WHERE id=s)
  THEN RAISE EXCEPTION 'SaaS entitlement delete readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plan_entitlements|DELETE|SQLSTATE=00000|rows=1';
  DELETE FROM public.saas_plans WHERE id=p;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR EXISTS (SELECT 1 FROM public.saas_plans WHERE id=p)
  THEN RAISE EXCEPTION 'plan delete readback failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: saas_plans|DELETE|SQLSTATE=00000|rows=1';
  -- Also prove modification of already-populated migration-seeded data;
  -- no application endpoint or administrator capability is used.
  SELECT e0.id,e0.module_enabled INTO STRICT existing_id,old_enabled
    FROM public.plan_module_entitlements e0 JOIN public.saas_plans p0 ON p0.id=e0.plan_id
    WHERE p0.code='STARTER' AND e0.module_id=m AND e0.capability_code='CRM.MAX_CONTACTS';
  UPDATE public.plan_module_entitlements SET module_enabled=NOT old_enabled WHERE id=existing_id;
  GET DIAGNOSTICS changed = ROW_COUNT;
  IF changed <> 1 OR NOT EXISTS (SELECT 1 FROM public.plan_module_entitlements WHERE id=existing_id AND module_enabled=NOT old_enabled)
  THEN RAISE EXCEPTION 'seeded module entitlement mutation failed'; END IF;
  RAISE EXCEPTION 'B02B unexpected permitted runtime operation: plan_module_entitlements|UPDATE_SEEDED|SQLSTATE=00000|rows=1';
  SELECT application_code,status INTO STRICT iam_code,old_status FROM public.application_iam_contracts ORDER BY application_code LIMIT 1;
  new_status := CASE WHEN old_status='ACTIVE' THEN 'INACTIVE' ELSE 'ACTIVE' END;
  BEGIN
    UPDATE public.application_iam_contracts SET status=new_status WHERE application_code=iam_code;
    RAISE EXCEPTION 'B02A unexpected permitted operation: application_iam_contracts UPDATE_SEEDED';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_DENIAL|application_iam_contracts|UPDATE_SEEDED|SQLSTATE=42501';
  END;
  -- Direct parent deletion against populated child rows, not just empty fixtures.
  BEGIN
    DELETE FROM public.products WHERE id='b0200000-0000-4000-8000-000000000001';
    RAISE EXCEPTION 'B02A populated product cascade permitted';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_CASCADE_DENIAL|products|DELETE|SQLSTATE=42501';
  END;
  BEGIN
    DELETE FROM public.applications WHERE code=iam_code;
    RAISE EXCEPTION 'B02A populated IAM cascade permitted';
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'B02_CASCADE_DENIAL|applications|DELETE|SQLSTATE=42501';
  END;
  FOREACH tbl IN ARRAY ARRAY['application_iam_contracts','module_capabilities','modules','product_entitlements','applications','products'] LOOP
    rel := to_regclass('public.' || tbl);
    IF NOT has_table_privilege(current_user,rel,'SELECT')
       OR has_table_privilege(current_user,rel,'DELETE,TRUNCATE')
       OR (tbl IN ('application_iam_contracts','module_capabilities','modules','product_entitlements')
          AND (has_any_column_privilege(current_user,rel,'INSERT') OR has_any_column_privilege(current_user,rel,'UPDATE')))
    THEN RAISE EXCEPTION 'B02A effective ACL mismatch: %',tbl; END IF;
    FOR reach IN SELECT oid,rolname FROM pg_roles WHERE rolname<>current_user AND pg_has_role(current_user,oid,'MEMBER') LOOP
      IF has_table_privilege(reach.oid,rel,'DELETE,TRUNCATE')
         OR (tbl IN ('application_iam_contracts','module_capabilities','modules','product_entitlements')
            AND (has_any_column_privilege(reach.oid,rel,'INSERT') OR has_any_column_privilege(reach.oid,rel,'UPDATE')))
      THEN RAISE EXCEPTION 'B02A reachable writer: % %',tbl,reach.rolname; END IF;
    END LOOP;
    EXECUTE format('SELECT count(*) FROM public.%I',tbl);
    BEGIN
      EXECUTE format('TRUNCATE public.%I',tbl);
      RAISE EXCEPTION 'B02A unexpected truncate privilege: %',tbl;
    EXCEPTION WHEN insufficient_privilege THEN
      RAISE NOTICE 'B02_EXTRA_DENIAL|%|TRUNCATE|SQLSTATE=42501',tbl;
    END;
  END LOOP;
END
$b02$;
ROLLBACK;
\echo B02_BASELINE_ROLLBACK_COMPLETE
