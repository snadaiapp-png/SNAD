-- G1/C4 production RLS-OFF inventory — READ-ONLY evidence collection.
-- NOT a security certificate. Do not run as a substitute for actual sanad
-- authenticated negative probes, independent sign-off or Production approval.
-- Verify the source sha / database identity externally.
-- Run using psql -X -v ON_ERROR_STOP=1 -f <file> via an APPROVED read-only connection.
-- Never echo credentials or export customer rows. Metadata only.

SELECT current_database() AS database_name,
       current_user AS catalog_reader,
       current_setting('server_version') AS server_version,
       (SELECT version FROM public.flyway_schema_history
          WHERE success AND installed_rank = (
            SELECT max(installed_rank)
            FROM public.flyway_schema_history WHERE success
          )) AS installed_flyway_head,
       EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_control_plane')
         AS control_plane_login_exists;

-- Output all RLS-off base/partitioned tables and effective privilege flags.
SELECT c.relname AS table_name,
       pg_get_userbyid(c.relowner) AS owner,
       c.relrowsecurity AS rls_enabled,
       c.relforcerowsecurity AS force_rls,
       has_table_privilege('sanad',c.oid,'SELECT') AS sanad_select,
       has_table_privilege('sanad',c.oid,'INSERT') AS sanad_insert,
       has_table_privilege('sanad',c.oid,'UPDATE') AS sanad_update,
       has_table_privilege('sanad',c.oid,'DELETE') AS sanad_delete,
       has_table_privilege('sanad',c.oid,'TRUNCATE') AS sanad_truncate,
       has_table_privilege('anon',c.oid,'SELECT') AS anon_select,
       has_table_privilege('authenticated',c.oid,'SELECT') AS authenticated_select,
       EXISTS (SELECT 1 FROM pg_attribute a
                 WHERE a.attrelid=c.oid AND a.attname='tenant_id'
                   AND a.attnum>0 AND NOT a.attisdropped) AS has_tenant_id,
       (SELECT count(*) FROM pg_trigger t
          WHERE t.tgrelid=c.oid AND NOT t.tgisinternal) AS user_triggers
  FROM pg_class c
  JOIN pg_namespace n ON n.oid=c.relnamespace
 WHERE n.nspname='public' AND c.relkind IN ('r','p')
   AND NOT c.relrowsecurity
 ORDER BY c.relname;

-- Explicit production blockers. Counts are NOT a blanket policy decision:
-- global control-plane catalogs may require a documented RLS-off exception.
SELECT count(*) AS public_tables,
       count(*) FILTER (WHERE c.relrowsecurity AND c.relforcerowsecurity)
         AS force_rls_tables,
       count(*) FILTER (WHERE NOT c.relrowsecurity) AS rls_off_tables,
       count(*) FILTER (WHERE NOT c.relrowsecurity
         AND (has_table_privilege('sanad',c.oid,'UPDATE')
           OR has_table_privilege('sanad',c.oid,'DELETE')))
         AS rls_off_runtime_update_or_delete
  FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
 WHERE n.nspname='public' AND c.relkind IN ('r','p');

-- These three postconditions deliberately describe the intended *future*
-- separated-topology contract; any true result in the first column is a
-- current blocker, NOT permission to modify production directly.
SELECT 'tenants' AS relation_name,
       has_table_privilege('sanad','public.tenants','UPDATE')
         OR has_table_privilege('sanad','public.tenants','DELETE')
         AS unauthorized_runtime_write_available
UNION ALL
SELECT 'access_capabilities',
       has_table_privilege('sanad','public.access_capabilities','UPDATE')
         OR has_table_privilege('sanad','public.access_capabilities','DELETE')
UNION ALL
SELECT 'platform_audit_logs',
       has_table_privilege('sanad','public.platform_audit_logs','UPDATE')
         OR has_table_privilege('sanad','public.platform_audit_logs','DELETE');

-- EXECUTE grants do not establish whether a SECURITY DEFINER body's
-- authorization is safe. Reviewer must separately test all caller paths.
SELECT p.oid::regprocedure AS routine,
       pg_get_userbyid(p.proowner) AS owner,
       EXISTS (
          SELECT 1
            FROM aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) acl
           WHERE acl.grantee=0 AND acl.privilege_type='EXECUTE'
       ) AS public_execute,
       has_function_privilege('anon',p.oid,'EXECUTE') AS anon_execute,
       has_function_privilege('authenticated',p.oid,'EXECUTE')
         AS authenticated_execute,
       has_function_privilege('sanad',p.oid,'EXECUTE') AS sanad_execute
  FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
 WHERE n.nspname='public' AND p.prosecdef
 ORDER BY p.oid::regprocedure::text;

-- Default privileges: absence of PUBLIC entries is not proof that
-- 'sanad' has the correct future-object privileges.
SELECT pg_get_userbyid(d.defaclrole) AS owner,
       coalesce(n.nspname,'<GLOBAL>') AS target_schema,
       d.defaclobjtype AS object_type,
       CASE WHEN a.grantee=0 THEN 'PUBLIC'
            ELSE pg_get_userbyid(a.grantee) END AS grantee,
       a.privilege_type
  FROM pg_default_acl d
  LEFT JOIN pg_namespace n ON n.oid=d.defaclnamespace
 CROSS JOIN LATERAL aclexplode(d.defaclacl) a
 WHERE n.nspname='public' OR n.nspname IS NULL
 ORDER BY 1,2,3,4,5;

-- No data mutation. Do not replace with SET ROLE from a privileged reader:
-- runtime-denial tests must open a real login session as sanad.
