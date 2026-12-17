BEGIN;
SET LOCAL statement_timeout='20s'; SET LOCAL lock_timeout='5s';
DO $b02$
DECLARE r record;
BEGIN
 IF current_setting('server_version_num')<>'170006' OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
 OR session_user<>'sanad' OR current_user<>'sanad' THEN RAISE EXCEPTION 'B02 unsafe topology or identity'; END IF;
 FOR r IN SELECT * FROM (VALUES
 ('saas_plans','INSERT','INSERT INTO public.saas_plans DEFAULT VALUES'),('saas_plans','UPDATE','UPDATE public.saas_plans SET id=id WHERE false'),('saas_plans','DELETE','DELETE FROM public.saas_plans WHERE false'),
 ('plan_module_entitlements','INSERT','INSERT INTO public.plan_module_entitlements DEFAULT VALUES'),('plan_module_entitlements','UPDATE','UPDATE public.plan_module_entitlements SET id=id WHERE false'),('plan_module_entitlements','DELETE','DELETE FROM public.plan_module_entitlements WHERE false'),('plan_module_entitlements','UPDATE_SEEDED','UPDATE public.plan_module_entitlements SET id=id WHERE false'),
 ('saas_plan_entitlements','INSERT','INSERT INTO public.saas_plan_entitlements DEFAULT VALUES'),('saas_plan_entitlements','UPDATE','UPDATE public.saas_plan_entitlements SET id=id WHERE false'),('saas_plan_entitlements','DELETE','DELETE FROM public.saas_plan_entitlements WHERE false'),
 ('applications','INSERT','INSERT INTO public.applications DEFAULT VALUES'),('applications','UPDATE','UPDATE public.applications SET id=id WHERE false'),('applications','DELETE','DELETE FROM public.applications WHERE false'),
 ('products','INSERT','INSERT INTO public.products DEFAULT VALUES'),('products','UPDATE','UPDATE public.products SET id=id WHERE false'),('products','DELETE','DELETE FROM public.products WHERE false'),
 ('plan_versions','INSERT','INSERT INTO public.plan_versions DEFAULT VALUES'),('plan_versions','UPDATE','UPDATE public.plan_versions SET id=id WHERE false'),('plan_versions','DELETE','DELETE FROM public.plan_versions WHERE false'),
 ('prices','INSERT','INSERT INTO public.prices DEFAULT VALUES'),('prices','UPDATE','UPDATE public.prices SET id=id WHERE false'),('prices','DELETE','DELETE FROM public.prices WHERE false'),
 ('application_iam_contracts','INSERT','INSERT INTO public.application_iam_contracts DEFAULT VALUES'),('application_iam_contracts','UPDATE','UPDATE public.application_iam_contracts SET status=status WHERE false'),('application_iam_contracts','DELETE','DELETE FROM public.application_iam_contracts WHERE false'),('application_iam_contracts','UPDATE_SEEDED','UPDATE public.application_iam_contracts SET status=status WHERE false'),
 ('modules','INSERT','INSERT INTO public.modules DEFAULT VALUES'),('modules','UPDATE','UPDATE public.modules SET id=id WHERE false'),('modules','DELETE','DELETE FROM public.modules WHERE false'),
 ('module_capabilities','INSERT','INSERT INTO public.module_capabilities DEFAULT VALUES'),('module_capabilities','UPDATE','UPDATE public.module_capabilities SET id=id WHERE false'),('module_capabilities','DELETE','DELETE FROM public.module_capabilities WHERE false'),
 ('product_entitlements','INSERT','INSERT INTO public.product_entitlements DEFAULT VALUES'),('product_entitlements','UPDATE','UPDATE public.product_entitlements SET id=id WHERE false'),('product_entitlements','DELETE','DELETE FROM public.product_entitlements WHERE false')
 ) AS v(tbl,op,sql_text) LOOP
  BEGIN EXECUTE r.sql_text; RAISE EXCEPTION 'B02B unexpected permitted runtime operation: %|%',r.tbl,r.op;
  EXCEPTION WHEN insufficient_privilege THEN RAISE NOTICE 'B02_DENIAL|%|%|SQLSTATE=42501',r.tbl,r.op; END;
 END LOOP;
 FOR r IN SELECT unnest(ARRAY['application_iam_contracts','module_capabilities','modules','product_entitlements','applications','products']) AS tbl LOOP
  BEGIN EXECUTE format('TRUNCATE public.%I',r.tbl); RAISE EXCEPTION 'B02B unexpected truncate privilege: %',r.tbl;
  EXCEPTION WHEN insufficient_privilege THEN RAISE NOTICE 'B02_EXTRA_DENIAL|%|TRUNCATE|SQLSTATE=42501',r.tbl; END;
 END LOOP;
END $b02$;
ROLLBACK;
\echo B02_BASELINE_ROLLBACK_COMPLETE
