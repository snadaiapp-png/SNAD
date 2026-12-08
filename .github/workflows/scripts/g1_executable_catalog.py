#!/usr/bin/env python3
"""Metadata-only executable and role catalog review on PostgreSQL 17.

No password hashes or row values. Canonical source digests are signed by an
independent reviewer, not approved automatically by this module. Target
routine/schema ACL parity and normalized membership parity are separate.
"""
import hashlib
import hmac
import json
import re

import g1_snapshot_integrity as integrity


def require(ok, token):
    if not ok:
        raise SystemExit(token)


def rows(conn, query):
    # Every call imports the live snapshot when supplied.
    value = integrity.query(conn, query)
    result = [json.loads(line) for line in value.splitlines() if line]
    return sorted(result, key=canonical)


def canonical(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=True,
                      separators=(",", ":"), allow_nan=False)


def digest(value):
    return hashlib.sha256(canonical(value).encode("ascii")).hexdigest()


def executable(conn, schemas):
    selection = integrity.literal_schemas(schemas)
    scope = "n.nspname IN (" + selection + ")"
    # Extension-owned routines have separate version/namespace checks.
    nonext = (" NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid='pg_proc'::regclass"
              " AND d.objid=p.oid AND d.deptype='e')")
    require(integrity.query(conn, "SELECT count(*) FROM pg_proc p JOIN pg_namespace n"
            " ON n.oid=p.pronamespace WHERE " + scope + " AND p.prokind='a' AND" + nonext)
            == "0", "RECOVERY_CUSTOM_AGGREGATE_REQUIRES_REVIEW")
    require(integrity.query(conn, "SELECT count(*) FROM pg_event_trigger") == "0",
            "RECOVERY_EVENT_TRIGGER_REQUIRES_REVIEW")
    routines = rows(conn, """
        SELECT jsonb_build_object(
          'schema',n.nspname,'name',p.proname,
          'identity',pg_get_function_identity_arguments(p.oid),
          'definition',pg_get_functiondef(p.oid),
          'owner',pg_get_userbyid(p.proowner),'language',l.lanname,
          'kind',p.prokind,'security_definer',p.prosecdef,'leakproof',p.proleakproof,
          'config',coalesce(to_jsonb(p.proconfig),'[]'::jsonb),
          'acl',coalesce((SELECT jsonb_agg(v ORDER BY v::text COLLATE "C")
              FROM (SELECT jsonb_build_array(
                CASE WHEN a.grantee=0 THEN NULL ELSE pg_get_userbyid(a.grantee) END,
                pg_get_userbyid(a.grantor),a.privilege_type,a.is_grantable) v
                FROM aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a) q),
              '[]'::jsonb))::text
        FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
        JOIN pg_language l ON l.oid=p.prolang
        WHERE p.prokind <> 'a' AND """ + scope + " AND" + nonext)
    triggers = rows(conn, """
        SELECT jsonb_build_array(n.nspname,c.relname,t.tgname,
          pg_get_triggerdef(t.oid),t.tgenabled)::text
        FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
        JOIN pg_namespace n ON n.oid=c.relnamespace
        WHERE NOT t.tgisinternal AND """ + scope)
    schema_acl = rows(conn, """
        SELECT jsonb_build_array(n.nspname,pg_get_userbyid(n.nspowner),
          CASE WHEN a.grantee=0 THEN NULL ELSE pg_get_userbyid(a.grantee) END,
          pg_get_userbyid(a.grantor),a.privilege_type,a.is_grantable)::text
        FROM pg_namespace n CROSS JOIN LATERAL
          aclexplode(coalesce(n.nspacl,acldefault('n',n.nspowner))) a
        WHERE """ + scope)
    extensions = rows(conn, """
        SELECT jsonb_build_array(e.extname,e.extversion,n.nspname)::text
        FROM pg_extension e JOIN pg_namespace n ON n.oid=e.extnamespace
        WHERE """ + scope)
    return {"routines": routines, "triggers": triggers,
            "schema_acl": schema_acl, "extensions": extensions}


def role_catalog(conn):
    roles = rows(conn, """
        SELECT jsonb_build_object('name',rolname,'login',rolcanlogin,
            'superuser',rolsuper,'create_role',rolcreaterole,'create_db',rolcreatedb,
            'replication',rolreplication,'bypass_rls',rolbypassrls,'inherit',rolinherit,
            'connection_limit',rolconnlimit,'valid_until',rolvaliduntil,
            'config',coalesce(to_jsonb(rolconfig),'[]'::jsonb))::text
        FROM pg_roles WHERE rolname !~ '^pg_'""")
    memberships = rows(conn, """
        SELECT jsonb_build_array(m.rolname,r.rolname,pg_get_userbyid(a.grantor),
            a.admin_option,a.inherit_option,a.set_option)::text
        FROM pg_auth_members a JOIN pg_roles m ON m.oid=a.member
        JOIN pg_roles r ON r.oid=a.roleid""")
    return {"roles": roles, "memberships": memberships}


def effective_memberships(catalog, names):
    """Combine options from multiple grantors; provenance remains source-only."""
    edges = {}
    for member, role, grantor, admin, inherit, set_role in catalog["memberships"]:
        if member in names and role in names:
            old = edges.get((member,role), (False,False,False))
            edges[(member,role)] = tuple(a or b for a,b in zip(old,(admin,inherit,set_role)))
    return edges


def review(source_exec, source_roles, approved):
    for field, value in (("executable_catalog_sha256",source_exec),("role_catalog_sha256",source_roles)):
        expected = approved.get(field)
        require(isinstance(expected,str) and re.fullmatch(r"[a-f0-9]{64}",expected)
                and hmac.compare_digest(digest(value),expected),
                "RECOVERY_SIGNED_" + field.upper() + "_MISMATCH")
    require(not any(r["name"] == "g1_restore_admin" for r in source_roles["roles"]),
            "RECOVERY_RESERVED_TARGET_ROLE_COLLISION")
    # SECURITY DEFINER risk indicators require human semantic review. A
    # digest match binds that decision, not proof that search_path is safe.
    definer = [r for r in source_exec["routines"] if r["security_definer"]]
    return {
        "source_catalog_bound_to_signed_review": True,
        "routines_reviewed": len(source_exec["routines"]),
        "security_definer_count": len(definer),
        "definer_without_explicit_search_path": sum(not any(x.startswith("search_path=") for x in r["config"]) for r in definer),
        "definer_public_execute": sum(any(a[0] is None and a[2]=="EXECUTE" for a in r["acl"]) for r in definer),
        "trigger_count": len(source_exec["triggers"]),
        "source_roles_reviewed": len(source_roles["roles"]),
        "source_memberships_reviewed": len(source_roles["memberships"]),
        "semantic_safety_certified": False,
    }


def verify(source_exec, source_roles, target_exec, target_roles):
    require(source_exec == target_exec, "RECOVERY_EXECUTABLE_OR_SCHEMA_ACL_PARITY_MISMATCH")
    names = {r["name"] for r in source_roles["roles"]}
    target_names = {r["name"] for r in target_roles["roles"]}
    require(target_names == names | {"g1_restore_admin"}, "RECOVERY_TARGET_ROLE_SET_MISMATCH")
    for r in target_roles["roles"]:
        if r["name"] in names:
            require(not any(r[k] for k in ("login","superuser","create_role","create_db","replication","bypass_rls")),
                    "RECOVERY_TARGET_ROLE_PRIVILEGE_NOT_NORMALIZED")
    expected = effective_memberships(source_roles,names)
    actual = effective_memberships(target_roles,names)
    require(expected == actual, "RECOVERY_ROLE_MEMBERSHIP_OPTION_MISMATCH")
    # No extra edge involving an application role and a target/system role.
    require(all((m in names and r in names) or (m not in names and r not in names)
                for m,r,*_ in target_roles["memberships"]),
            "RECOVERY_TARGET_UNEXPECTED_EXTERNAL_ROLE_MEMBERSHIP")
    return {"routine_trigger_schema_acl_extension_parity":"EXACT",
            "application_membership_options":"MATCH_NORMALIZED_GRANTOR",
            "application_edges_compared":len(expected),
            "excluded_source_external_memberships":sum((m in names)!=(r in names)
                       for m,r,*_ in source_roles["memberships"]),
            "target_application_roles":"NOLOGIN_NO_ELEVATED_ATTRIBUTES",
            "source_grantor_provenance_restored":False,
            "semantic_safety_certified":False}
