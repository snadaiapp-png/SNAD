-- #1591: catalog-only evidence, never production. No secret or business row reads.
\set ON_ERROR_STOP on
\pset format unaligned
\pset tuples_only on
BEGIN READ ONLY;
DO $guard$
BEGIN
 IF current_database() <> 'separation_cert' OR current_user <> 'postgres'
 OR session_user <> 'postgres' OR inet_server_addr() IS NOT NULL
 OR current_setting('server_version_num')::int <> 170006
 OR current_setting('sanad.deployment_topology',true) IS DISTINCT FROM 'separated'
 OR (SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()) <> 'sanad_migrator'
 OR (SELECT string_agg(datname,',' ORDER BY datname) FROM pg_database WHERE NOT datistemplate) IS DISTINCT FROM 'postgres,separation_cert'
 THEN RAISE EXCEPTION 'C4_PHASE_A_ISOLATION_FAILED'; END IF;
 IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sanad' AND NOT rolsuper AND NOT rolbypassrls AND NOT rolcreaterole AND NOT rolcreatedb)
 THEN RAISE EXCEPTION 'C4_PHASE_A_RUNTIME_UNSAFE'; END IF;
END $guard$;
-- No pg_authid, role passwords, connection settings, or data-table contents.
SELECT 'ROLE|' || jsonb_build_object('role',rolname,'login',rolcanlogin,'inherit',rolinherit,'super',rolsuper,'bypassrls',rolbypassrls,'createdb',rolcreatedb,'createrole',rolcreaterole)::text FROM pg_roles ORDER BY rolname;
SELECT 'MEMBERSHIP|' || jsonb_build_object('member',m.rolname,'role',r.rolname,'grantor',g.rolname,'admin',a.admin_option,'inherit',a.inherit_option,'set',a.set_option)::text FROM pg_auth_members a JOIN pg_roles m ON m.oid=a.member JOIN pg_roles r ON r.oid=a.roleid JOIN pg_roles g ON g.oid=a.grantor ORDER BY m.rolname,r.rolname,g.rolname;
SELECT 'ROLE_REACH|' || jsonb_build_object('actor',a.rolname,'role',r.rolname,'member',pg_has_role(a.oid,r.oid,'MEMBER'),'usage',pg_has_role(a.oid,r.oid,'USAGE'),'set',pg_has_role(a.oid,r.oid,'SET'))::text FROM pg_roles a CROSS JOIN pg_roles r WHERE a.rolname IN ('sanad','sanad_control_plane','sanad_migrator','service_role','anon','authenticated') AND pg_has_role(a.oid,r.oid,'MEMBER') ORDER BY a.rolname,r.rolname;
SELECT 'ROLE_PRESENCE|' || jsonb_build_object('role',v.name,'exists',r.oid IS NOT NULL)::text FROM (VALUES ('sanad'),('sanad_control_plane'),('sanad_migrator'),('service_role'),('anon'),('authenticated')) v(name) LEFT JOIN pg_roles r ON r.rolname=v.name ORDER BY v.name;
SELECT 'RELATION|' || jsonb_build_object('object',c.relname,'kind',c.relkind,'owner',pg_get_userbyid(c.relowner),'rls',c.relrowsecurity,'force',c.relforcerowsecurity,'acl',coalesce(c.relacl,acldefault('r',c.relowner)))::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','f') ORDER BY c.relname;
SELECT 'TABLE_EFFECTIVE|' || jsonb_build_object('object',c.relname,'role',r.rolname,'privilege',p.priv,'allowed',has_table_privilege(r.oid,c.oid,p.priv))::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace CROSS JOIN pg_roles r CROSS JOIN (VALUES ('SELECT'),('INSERT'),('UPDATE'),('DELETE'),('TRUNCATE'),('REFERENCES'),('TRIGGER'),('MAINTAIN')) p(priv) WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','f') AND r.rolname IN ('sanad','sanad_control_plane','sanad_migrator','service_role','anon','authenticated') ORDER BY c.relname,r.rolname,p.priv;
SELECT 'COLUMN_ACL|' || jsonb_build_object('object',c.relname,'column',a.attname,'acl',a.attacl)::text FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND a.attnum>0 AND NOT a.attisdropped AND a.attacl IS NOT NULL ORDER BY c.relname,a.attnum;
-- Report effective column privileges that exceed table-wide privileges (including inherited grants).
SELECT 'COLUMN_EXTRA|' || jsonb_build_object('object',c.relname,'column',a.attname,'role',r.rolname,'privilege',p.priv)::text FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace CROSS JOIN pg_roles r CROSS JOIN (VALUES ('SELECT'),('INSERT'),('UPDATE'),('REFERENCES')) p(priv) WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','f') AND a.attnum>0 AND NOT a.attisdropped AND r.rolname IN ('sanad','sanad_control_plane','sanad_migrator','service_role','anon','authenticated') AND has_column_privilege(r.oid,c.oid,a.attnum,p.priv) AND NOT has_table_privilege(r.oid,c.oid,p.priv) ORDER BY c.relname,a.attnum,r.rolname,p.priv;
SELECT 'SEQUENCE|' || jsonb_build_object('object',c.relname,'owner',pg_get_userbyid(c.relowner),'acl',coalesce(c.relacl,acldefault('s',c.relowner)),'role',r.rolname,'usage',has_sequence_privilege(r.oid,c.oid,'USAGE'),'select',has_sequence_privilege(r.oid,c.oid,'SELECT'),'update',has_sequence_privilege(r.oid,c.oid,'UPDATE'))::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace CROSS JOIN pg_roles r WHERE n.nspname='public' AND c.relkind='S' AND r.rolname IN ('sanad','sanad_control_plane','sanad_migrator','service_role','anon','authenticated') ORDER BY c.relname,r.rolname;
SELECT 'ROUTINE|' || jsonb_build_object('object',p.oid::regprocedure::text,'owner',pg_get_userbyid(p.proowner),'definer',p.prosecdef,'acl',coalesce(p.proacl,acldefault('f',p.proowner)),'role',r.rolname,'execute',has_function_privilege(r.oid,p.oid,'EXECUTE'))::text FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace CROSS JOIN pg_roles r WHERE n.nspname='public' AND r.rolname IN ('sanad','sanad_control_plane','sanad_migrator','service_role','anon','authenticated') ORDER BY p.oid::regprocedure::text,r.rolname;
SELECT 'POLICY|' || jsonb_build_object('object',c.relname,'policy',p.polname,'command',p.polcmd,'permissive',p.polpermissive,'roles',p.polroles,'using',pg_get_expr(p.polqual,p.polrelid),'check',pg_get_expr(p.polwithcheck,p.polrelid))::text FROM pg_policy p JOIN pg_class c ON c.oid=p.polrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' ORDER BY c.relname,p.polname;
SELECT 'TRIGGER|' || jsonb_build_object('object',c.relname,'trigger',t.tgname,'routine',t.tgfoid::regprocedure::text,'enabled',t.tgenabled,'definition',pg_get_triggerdef(t.oid))::text FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND NOT t.tgisinternal ORDER BY c.relname,t.tgname;
SELECT 'DEFAULT_ACL|' || jsonb_build_object('owner',pg_get_userbyid(d.defaclrole),'schema',coalesce(n.nspname,'GLOBAL'),'type',d.defaclobjtype,'acl',d.defaclacl)::text FROM pg_default_acl d LEFT JOIN pg_namespace n ON n.oid=d.defaclnamespace ORDER BY d.defaclrole,d.defaclnamespace,d.defaclobjtype;
ROLLBACK;
SELECT 'C4_PHASE_A_EXPANDED_CAPTURE_COMPLETE_NOT_SECURITY_PASS';
