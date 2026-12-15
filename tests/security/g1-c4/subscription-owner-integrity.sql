-- Isolated catalog and constraint regression; do not change ACLs here.
\set ON_ERROR_STOP on
BEGIN;
DO $guard$
BEGIN
  IF current_database() NOT IN ('separation_cert','c4_owner_restore') OR current_user<>'postgres'
     OR session_user<>'postgres' OR inet_server_addr() IS NOT NULL
     OR current_setting('server_version_num')::int/10000<>17
     OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
     OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database())<>'sanad_migrator'
     OR (current_database()='separation_cert' AND
         (SELECT string_agg(datname,',' ORDER BY datname) FROM pg_database WHERE NOT datistemplate)
           IS DISTINCT FROM 'postgres,separation_cert')
     OR (current_database()='c4_owner_restore' AND (
         (SELECT string_agg(datname,',' ORDER BY datname) FROM pg_database WHERE NOT datistemplate)
           IS DISTINCT FROM 'c4_owner_restore,postgres,separation_cert'
         OR NOT EXISTS (SELECT 1 FROM pg_database WHERE datname='separation_cert'
                        AND pg_get_userbyid(datdba)='sanad_migrator')
         OR (SELECT count(*) FROM pg_db_role_setting s JOIN pg_database d ON d.oid=s.setdatabase
              WHERE d.datname IN ('separation_cert','c4_owner_restore') AND s.setrole=0
                AND s.setconfig=ARRAY['sanad.deployment_topology=separated'])<>2)) THEN
    RAISE EXCEPTION 'C4_OWNER_TEST_ISOLATION_FAILED';
  END IF;
END $guard$;
DO $catalog$
DECLARE
  f oid;
  src oid := 'public.tenant_subscriptions'::regclass;
  dst oid := 'public.platform_subscription_owners'::regclass;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_class WHERE oid=src AND relrowsecurity AND relforcerowsecurity)
     OR NOT has_table_privilege('sanad',dst,'SELECT')
     OR has_any_column_privilege('sanad',dst,'INSERT')
     OR has_any_column_privilege('sanad',dst,'UPDATE')
     OR has_table_privilege('sanad',dst,'DELETE')
     OR has_table_privilege('sanad',dst,'TRUNCATE')
     OR has_table_privilege('sanad',src,'TRIGGER')
     OR has_table_privilege('sanad',src,'TRUNCATE') THEN
    RAISE EXCEPTION 'C4_OWNER_EFFECTIVE_ACL_FAILED';
  END IF;
  FOREACH f IN ARRAY ARRAY[to_regprocedure('public.fn_sync_subscription_owner()')::oid,
                         to_regprocedure('public.fn_delete_subscription_owner()')::oid] LOOP
    IF f IS NULL OR NOT EXISTS (SELECT 1 FROM pg_proc WHERE oid=f AND prosecdef
        AND pg_get_userbyid(proowner)='sanad_migrator'
        AND proconfig=ARRAY['search_path=pg_catalog, public, pg_temp'])
       OR has_function_privilege('sanad',f,'EXECUTE')
       OR EXISTS (SELECT 1 FROM pg_proc p CROSS JOIN LATERAL
          aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
          WHERE p.oid=f AND a.grantee<>p.proowner AND a.privilege_type='EXECUTE') THEN
      RAISE EXCEPTION 'C4_OWNER_DEFINER_CONTRACT_FAILED';
    END IF;
  END LOOP;
  IF (SELECT count(*) FROM pg_constraint WHERE
        ((conname='fk_c4_owner_source' AND conrelid=dst AND confrelid=src)
          OR (conname='fk_c4_source_owner' AND conrelid=src AND confrelid=dst))
        AND contype='f' AND convalidated AND condeferrable AND condeferred)<>2 THEN
    RAISE EXCEPTION 'C4_OWNER_FK_CONTRACT_FAILED';
  END IF;
  -- Admin visibility is intentional for the disposable test only.
  IF EXISTS (SELECT 1 FROM public.tenant_subscriptions s FULL JOIN public.platform_subscription_owners o
               ON s.id=o.subscription_id AND s.tenant_id=o.tenant_id
               WHERE s.id IS NULL OR o.subscription_id IS NULL) THEN
    RAISE EXCEPTION 'C4_OWNER_PHYSICAL_MISMATCH';
  END IF;
END $catalog$;

-- Test actual validated constraints using the retained S6 synthetic subscription.
-- Savepoint semantics of EXCEPTION roll back each deliberately invalid change.
SET LOCAL ROLE sanad_migrator;
DO $integrity$
DECLARE
  bad_state text;
  bad_constraint text;
  source_id uuid := 'dddddddd-dddd-dddd-dddd-dddddddddddd';
  tenant_a uuid := '22222222-2222-2222-2222-222222222222';
  tenant_b uuid := '33333333-3333-3333-3333-333333333333';
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.platform_subscription_owners WHERE subscription_id=source_id AND tenant_id=tenant_a) THEN
    RAISE EXCEPTION 'C4_OWNER_EXPECTED_S6_FIXTURE_MISSING';
  END IF;
  BEGIN
    UPDATE public.platform_subscription_owners SET tenant_id=tenant_b WHERE subscription_id=source_id;
    SET CONSTRAINTS public.fk_c4_owner_source IMMEDIATE;
  EXCEPTION WHEN foreign_key_violation THEN
    GET STACKED DIAGNOSTICS bad_state=RETURNED_SQLSTATE,bad_constraint=CONSTRAINT_NAME;
  END;
  IF bad_state IS DISTINCT FROM '23503' OR bad_constraint IS DISTINCT FROM 'fk_c4_owner_source' THEN
    RAISE EXCEPTION 'C4_OWNER_WRONG_TENANT_FK_NOT_PROVEN';
  END IF;
  bad_state := NULL; bad_constraint := NULL;
  BEGIN
    INSERT INTO public.platform_subscription_owners(subscription_id,tenant_id)
    VALUES ('eeeeeeee-0000-4000-8000-000000000099',tenant_a);
    SET CONSTRAINTS public.fk_c4_owner_source IMMEDIATE;
  EXCEPTION WHEN foreign_key_violation THEN
    GET STACKED DIAGNOSTICS bad_state=RETURNED_SQLSTATE,bad_constraint=CONSTRAINT_NAME;
  END;
  IF bad_state IS DISTINCT FROM '23503' OR bad_constraint IS DISTINCT FROM 'fk_c4_owner_source' THEN
    RAISE EXCEPTION 'C4_OWNER_ORPHAN_FK_NOT_PROVEN';
  END IF;
  bad_state := NULL; bad_constraint := NULL;
  BEGIN
    DELETE FROM public.platform_subscription_owners WHERE subscription_id=source_id;
    SET CONSTRAINTS public.fk_c4_source_owner IMMEDIATE;
  EXCEPTION WHEN foreign_key_violation THEN
    GET STACKED DIAGNOSTICS bad_state=RETURNED_SQLSTATE,bad_constraint=CONSTRAINT_NAME;
  END;
  IF bad_state IS DISTINCT FROM '23503' OR bad_constraint IS DISTINCT FROM 'fk_c4_source_owner' THEN
    RAISE EXCEPTION 'C4_OWNER_MISSING_MAP_FK_NOT_PROVEN';
  END IF;
  RAISE NOTICE 'C4_OWNER_FK_DENIALS=PASS_3_OF_3';
END $integrity$;
RESET ROLE;

-- Runtime owns a disposable temp table but must not attach either privileged routine.
SET LOCAL ROLE sanad;
CREATE TEMP TABLE c4_owner_untrusted_runtime(id uuid, tenant_id uuid);
DO $attach$
DECLARE
  f text; ddl text; got text; denied int:=0;
BEGIN
  FOREACH f IN ARRAY ARRAY['fn_sync_subscription_owner','fn_delete_subscription_owner'] LOOP
    ddl:=format('CREATE TRIGGER c4_fake AFTER INSERT ON pg_temp.c4_owner_untrusted_runtime FOR EACH ROW EXECUTE FUNCTION public.%I()',f);
    got:=NULL;
    BEGIN EXECUTE ddl;
    EXCEPTION WHEN insufficient_privilege THEN GET STACKED DIAGNOSTICS got=RETURNED_SQLSTATE;
    END;
    IF got IS DISTINCT FROM '42501' THEN RAISE EXCEPTION 'C4_OWNER_ATTACH_NOT_DENIED function=%',f; END IF;
    denied:=denied+1;
  END LOOP;
  IF denied<>2 THEN RAISE EXCEPTION 'C4_OWNER_ATTACH_COUNT'; END IF;
END $attach$;
RESET ROLE;

-- Independent guard proof: operator can attach to a temp table, but even an
-- owner-authorized attachment with the expected trigger name is refused on
-- any relation other than the actual canonical source. No permanent writes.
CREATE TEMP TABLE c4_owner_untrusted_operator(id uuid, tenant_id uuid);
INSERT INTO c4_owner_untrusted_operator VALUES ('dddddddd-dddd-dddd-dddd-dddddddddddd','22222222-2222-2222-2222-222222222222');
CREATE TRIGGER trg_sync_subscription_owner AFTER INSERT ON c4_owner_untrusted_operator
  FOR EACH ROW EXECUTE FUNCTION public.fn_sync_subscription_owner();
CREATE TRIGGER trg_delete_subscription_owner AFTER DELETE ON c4_owner_untrusted_operator
  FOR EACH ROW EXECUTE FUNCTION public.fn_delete_subscription_owner();
DO $fake$
DECLARE got text; msg text;
BEGIN
  BEGIN
    INSERT INTO pg_temp.c4_owner_untrusted_operator VALUES ('eeeeeeee-0000-4000-8000-000000000098','33333333-3333-3333-3333-333333333333');
  EXCEPTION WHEN insufficient_privilege THEN GET STACKED DIAGNOSTICS got=RETURNED_SQLSTATE,msg=MESSAGE_TEXT;
  END;
  IF got IS DISTINCT FROM '42501' OR msg IS DISTINCT FROM 'C4_OWNER_UNTRUSTED_SYNC_TRIGGER' THEN
    RAISE EXCEPTION 'C4_OWNER_SYNC_GUARD_NOT_PROVEN';
  END IF;
  got:=NULL; msg:=NULL;
  BEGIN DELETE FROM pg_temp.c4_owner_untrusted_operator;
  EXCEPTION WHEN insufficient_privilege THEN GET STACKED DIAGNOSTICS got=RETURNED_SQLSTATE,msg=MESSAGE_TEXT;
  END;
  IF got IS DISTINCT FROM '42501' OR msg IS DISTINCT FROM 'C4_OWNER_UNTRUSTED_DELETE_TRIGGER' THEN
    RAISE EXCEPTION 'C4_OWNER_DELETE_GUARD_NOT_PROVEN';
  END IF;
END $fake$;
ROLLBACK;
\echo C4_OWNER_CONSTRAINT_AND_TRIGGER_GUARDS=PASS
