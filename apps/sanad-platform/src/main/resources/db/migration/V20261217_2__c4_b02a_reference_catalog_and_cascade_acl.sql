-- C4-B02A #1595. Forward-only, separated runtime ACL; no data, RLS, FK,
-- ownership, default ACL, or role membership changes. B02 remains open.
-- Owner-maintained reference data: IAM discovery, modules and capabilities,
-- item-level entitlements. No production application writer was found for these.
-- Parent physical DELETE can bypass child ACL through ON DELETE CASCADE.
DO $b02a_acl$
DECLARE
  topology text := current_setting('sanad.deployment_topology',true);
  owner_oid oid := to_regrole('sanad_migrator');
  runtime_oid oid := to_regrole('sanad');
  tbl text;
  rel oid;
  reference_only boolean;
  reach record;
BEGIN
  IF topology IS NULL OR topology='migration-fixture' THEN
    RAISE WARNING 'SANAD_TOPOLOGY_FIXTURE: B02A validate-only; no separation certification';
    RETURN;
  END IF;
  IF topology <> 'separated' OR current_user <> 'sanad_migrator'
     OR owner_oid IS NULL OR runtime_oid IS NULL
     OR (SELECT datdba FROM pg_database WHERE datname=current_database())<>owner_oid
     OR pg_has_role(runtime_oid,owner_oid,'MEMBER')
     OR EXISTS (SELECT 1 FROM pg_roles WHERE oid IN (owner_oid,runtime_oid)
       AND (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb))
     OR has_schema_privilege(runtime_oid,'public','CREATE')
  THEN RAISE EXCEPTION 'B02A_SEPARATION_REQUIRED' USING ERRCODE='42501'; END IF;

  -- Fail closed on unforeseen FK-based indirect mutation of the four reference
  -- relations. Only the two known parent delete cascades are in this tranche.
  IF (SELECT count(*) FROM pg_constraint c WHERE c.contype='f' AND c.confdeltype='c'
      AND ((c.conrelid='public.application_iam_contracts'::regclass AND c.confrelid='public.applications'::regclass)
        OR (c.conrelid='public.product_entitlements'::regclass AND c.confrelid='public.products'::regclass)))<>2
     OR EXISTS (SELECT 1 FROM pg_constraint c WHERE c.contype='f'
      AND c.conrelid IN ('public.application_iam_contracts'::regclass,'public.modules'::regclass,
                        'public.module_capabilities'::regclass,'public.product_entitlements'::regclass)
      AND (c.confupdtype IN ('c','n','d') OR
           (c.confdeltype IN ('c','n','d') AND NOT
             (c.confdeltype='c' AND
               ((c.conrelid='public.application_iam_contracts'::regclass AND c.confrelid='public.applications'::regclass)
                OR (c.conrelid='public.product_entitlements'::regclass AND c.confrelid='public.products'::regclass))))))
  THEN RAISE EXCEPTION 'B02A_UNEXPECTED_FK_MUTATION_PATH' USING ERRCODE='42501'; END IF;

  FOREACH tbl IN ARRAY ARRAY['application_iam_contracts','module_capabilities','modules',
                             'product_entitlements','applications','products'] LOOP
    rel := to_regclass('public.' || tbl);
    reference_only := tbl IN ('application_iam_contracts','module_capabilities','modules','product_entitlements');
    IF NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.oid=rel AND c.relkind='r'
                   AND c.relowner=owner_oid AND NOT c.relrowsecurity AND NOT c.relforcerowsecurity)
    THEN RAISE EXCEPTION 'B02A_UNEXPECTED_RELATION table=%',tbl USING ERRCODE='42501'; END IF;
    IF reference_only THEN
      EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON TABLE public.%I FROM sanad',tbl);
    ELSE
      -- Preserve present application/product administrative I/U paths pending B02B.
      EXECUTE format('REVOKE DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON TABLE public.%I FROM sanad',tbl);
    END IF;
    IF NOT has_table_privilege(runtime_oid,rel,'SELECT')
       OR has_table_privilege(runtime_oid,rel,'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
       OR has_any_column_privilege(runtime_oid,rel,'REFERENCES')
       OR (reference_only AND (has_any_column_privilege(runtime_oid,rel,'INSERT') OR has_any_column_privilege(runtime_oid,rel,'UPDATE')))
       OR (NOT reference_only AND (NOT has_table_privilege(runtime_oid,rel,'INSERT') OR NOT has_table_privilege(runtime_oid,rel,'UPDATE')))
       OR NOT has_table_privilege(owner_oid,rel,'INSERT')
       OR NOT has_table_privilege(owner_oid,rel,'UPDATE')
       OR NOT has_table_privilege(owner_oid,rel,'DELETE')
    THEN RAISE EXCEPTION 'B02A_EFFECTIVE_ACL_FAILED table=%',tbl USING ERRCODE='42501'; END IF;
    FOR reach IN SELECT oid,rolname FROM pg_roles WHERE oid<>runtime_oid
                AND pg_has_role(runtime_oid,oid,'MEMBER') LOOP
      IF reach.oid=owner_oid OR has_table_privilege(reach.oid,rel,'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
         OR has_any_column_privilege(reach.oid,rel,'REFERENCES')
         OR (reference_only AND (has_any_column_privilege(reach.oid,rel,'INSERT') OR has_any_column_privilege(reach.oid,rel,'UPDATE')))
      THEN RAISE EXCEPTION 'B02A_REACHABLE_WRITER table=% role=%',tbl,reach.rolname USING ERRCODE='42501'; END IF;
    END LOOP;
  END LOOP;
  RAISE NOTICE 'B02A_REFERENCE_ACL_APPLIED (4 read-only, 2 cascade parent delete denied; B02B pending)';
END $b02a_acl$;
