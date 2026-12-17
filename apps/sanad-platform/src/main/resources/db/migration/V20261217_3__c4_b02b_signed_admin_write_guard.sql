DO $main$
DECLARE v_hmac_schema text; v_tbl text;
BEGIN
 SELECT n.nspname INTO v_hmac_schema FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
 WHERE p.proname='hmac' AND pg_get_function_identity_arguments(p.oid)='bytea, bytea, text' LIMIT 1;
 IF v_hmac_schema IS NULL THEN RAISE EXCEPTION 'B02B_PGCRYPTO_HMAC_MISSING' USING ERRCODE='0A000'; END IF;
 EXECUTE format($f$CREATE OR REPLACE FUNCTION public.app_bind_admin_write_ctx(p_scope text,p_mac text)
 RETURNS boolean LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path=pg_catalog,public AS $body$
 DECLARE r record; expected text; verified boolean:=false; scope_norm text:=lower(btrim(p_scope));
 BEGIN
  IF scope_norm !~ '^[a-z0-9_]+:(insert|update|delete)$' OR p_mac IS NULL THEN RAISE EXCEPTION 'B02B_ADMIN_CTX_INVALID' USING ERRCODE='22000'; END IF;
  FOR r IN SELECT secret FROM public.platform_tenant_ctx_keys WHERE status='ACTIVE' ORDER BY created_at DESC LOOP
   expected:=encode(%I.hmac(convert_to('B02B:'||scope_norm||':'||txid_current()::text||':'||pg_backend_pid()::text,'UTF8'),r.secret,'sha256'),'hex');
   IF expected=lower(btrim(p_mac)) THEN verified:=true; EXIT; END IF;
  END LOOP;
  IF NOT verified THEN RAISE EXCEPTION 'B02B_ADMIN_CTX_REJECTED' USING ERRCODE='22000'; END IF;
  PERFORM set_config('app.b02b_admin_scope',scope_norm,true); PERFORM set_config('app.b02b_admin_mac',lower(btrim(p_mac)),true); RETURN true;
 END $body$$f$,v_hmac_schema);
 EXECUTE format($f$CREATE OR REPLACE FUNCTION public.app_b02b_admin_scope()
 RETURNS text LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=pg_catalog,public AS $body$
 DECLARE scope_norm text:=current_setting('app.b02b_admin_scope',true); mac text:=current_setting('app.b02b_admin_mac',true); r record; expected text;
 BEGIN
  IF scope_norm IS NULL OR mac IS NULL THEN RETURN NULL; END IF;
  FOR r IN SELECT secret FROM public.platform_tenant_ctx_keys WHERE status='ACTIVE' ORDER BY created_at DESC LOOP
   expected:=encode(%I.hmac(convert_to('B02B:'||scope_norm||':'||txid_current()::text||':'||pg_backend_pid()::text,'UTF8'),r.secret,'sha256'),'hex');
   IF expected=lower(mac) THEN RETURN scope_norm; END IF;
  END LOOP; RETURN NULL;
 END $body$$f$,v_hmac_schema);
 CREATE OR REPLACE FUNCTION public.app_b02b_write_guard() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public AS $body$
 DECLARE required_scope text:=lower(TG_TABLE_NAME)||':'||lower(TG_OP);
 BEGIN
  IF session_user='sanad' AND public.app_b02b_admin_scope() IS DISTINCT FROM required_scope THEN
   RAISE EXCEPTION 'B02B_RUNTIME_WRITE_DENIED: %',required_scope USING ERRCODE='42501';
  END IF; RETURN NULL;
 END $body$;
 REVOKE ALL ON FUNCTION public.app_bind_admin_write_ctx(text,text) FROM PUBLIC;
 REVOKE ALL ON FUNCTION public.app_b02b_admin_scope() FROM PUBLIC;
 REVOKE ALL ON FUNCTION public.app_b02b_write_guard() FROM PUBLIC;
 GRANT EXECUTE ON FUNCTION public.app_bind_admin_write_ctx(text,text) TO sanad;
 GRANT EXECUTE ON FUNCTION public.app_b02b_admin_scope() TO sanad;
 FOREACH v_tbl IN ARRAY ARRAY['applications','products','plan_versions','prices','saas_plans','saas_plan_entitlements','plan_module_entitlements'] LOOP
  EXECUTE format('DROP TRIGGER IF EXISTS trg_b02b_write_guard ON public.%I',v_tbl);
  IF current_setting('sanad.deployment_topology',true)='separated' THEN
   EXECUTE format('CREATE TRIGGER trg_b02b_write_guard BEFORE INSERT OR UPDATE OR DELETE ON public.%I FOR EACH STATEMENT EXECUTE FUNCTION public.app_b02b_write_guard()',v_tbl);
  END IF;
 END LOOP;
 IF current_setting('sanad.deployment_topology',true)='separated' THEN
  ALTER FUNCTION public.app_bind_admin_write_ctx(text,text) OWNER TO sanad_migrator;
  ALTER FUNCTION public.app_b02b_admin_scope() OWNER TO sanad_migrator;
  ALTER FUNCTION public.app_b02b_write_guard() OWNER TO sanad_migrator;
 END IF;
END $main$;
