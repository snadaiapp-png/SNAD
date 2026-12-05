-- G1 isolated restore target readiness — metadata-only, READ-ONLY.
-- Run only against the designated isolated project wmlimglmvfirxhiwfekb.
-- The target must be explicitly approved and empty per the fullscope pipeline.
-- This file deliberately does not fetch tenant/customer data or credentials.
WITH objects AS (
  SELECT n.nspname AS schema_name, c.relkind, count(*)::integer AS count
  FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
  WHERE c.relkind IN ('r','p','S','v','m','f')
    AND n.nspname NOT IN ('pg_catalog','information_schema','pg_toast')
  GROUP BY n.nspname,c.relkind
), table_state AS (
  SELECT count(*)::integer AS public_tables
  FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
  WHERE n.nspname='public' AND c.relkind IN ('r','p')
)
SELECT current_database() AS database_name,
       current_user AS inspected_as,
       current_setting('server_version') AS pg_version,
       (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) AS database_owner,
       (SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname='public') AS public_schema_owner,
       (SELECT public_tables FROM table_state) AS public_tables,
       to_regclass('public.flyway_schema_history') IS NOT NULL AS flyway_history_exists,
       EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad') AS sanad_exists,
       EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_migrator') AS migrator_exists,
       EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad_control_plane') AS control_plane_exists,
       (SELECT coalesce(sum(count),0)::integer FROM objects) AS target_guard_relation_count,
       (SELECT coalesce(jsonb_object_agg(schema_name, count), '{}'::jsonb)
          FROM (SELECT schema_name,sum(count)::integer AS count FROM objects GROUP BY schema_name ORDER BY schema_name) s) AS target_guard_objects_by_schema,
       (SELECT coalesce(sum(count),0) FROM objects) = 0 AS existing_fullscope_empty_guard_would_pass;
