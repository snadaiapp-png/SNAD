-- G1 production preflight: SINGLE READ-ONLY statement, metadata only.
-- Never execute as a schema mutation or as a substitute for real runtime tests.
WITH relations AS (
 SELECT c.oid,c.relname,c.relrowsecurity,
 has_table_privilege('sanad',c.oid,'UPDATE') AS u,
 has_table_privilege('sanad',c.oid,'DELETE') AS d
 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
 WHERE n.nspname='public' AND c.relkind IN ('r','p')
), definers AS (
 SELECT p.oid,has_function_privilege('sanad',p.oid,'EXECUTE') AS allowed
 FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
 WHERE n.nspname='public' AND p.prosecdef
)
SELECT json_build_object(
 'flyway_head',(SELECT version FROM public.flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1),
 'control_plane_present',EXISTS(SELECT 1 FROM pg_roles WHERE rolname='sanad_control_plane'),
 'tables_total',(SELECT count(*) FROM relations),
 'rls_off',(SELECT count(*) FROM relations WHERE NOT relrowsecurity),
 'rls_off_write',(SELECT count(*) FROM relations WHERE NOT relrowsecurity AND (u OR d)),
 'security_definers',(SELECT count(*) FROM definers),
 'runtime_executable_definers',(SELECT count(*) FROM definers WHERE allowed),
 'critical_runtime_dml',(SELECT json_object_agg(relname,json_build_object('update',u,'delete',d))
                         FROM relations WHERE relname IN ('tenants','access_capabilities','platform_audit_logs'))
) AS g1_read_only_catalog_snapshot;
