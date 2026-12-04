#!/usr/bin/env python3
"""G1/C4 source-contract guard. Does NOT connect to PostgreSQL or prove runtime security.

Run: python3 -m unittest discover -s tests/security/g1-c4 -p 'test_g1_c4_preflight_contract.py'
"""
import csv
import pathlib
import re
import unittest


ROOT = pathlib.Path(__file__).resolve().parents[3]
SQL = ROOT / "tests/security/g1-c4/production-catalog-readonly-preflight.sql"
MATRIX = ROOT / "docs/security/g1-final-closure/26-table-decision-matrix-2026-12-04.csv"
MIGRATIONS = ROOT / "apps/sanad-platform/src/main/resources/db/migration"


class G1C4ReadOnlyContract(unittest.TestCase):
    def test_catalogue_preflight_is_select_only(self):
        text = SQL.read_text(encoding="utf-8")
        no_comments = "\n".join(
            ln for ln in text.splitlines() if not ln.lstrip().startswith("--")
        )
        # All top-level SQL statements must be SELECT; never run arbitrary SQL
        # merely because it appears in an evidence preflight.
        statements = [stmt.strip() for stmt in no_comments.split(";") if stmt.strip()]
        self.assertGreaterEqual(len(statements), 4)
        for statement in statements:
            self.assertRegex(statement, r"(?is)^SELECT\b")
            self.assertNotRegex(
                statement,
                r"(?is)\b(?:INSERT|UPDATE|DELETE|TRUNCATE|ALTER|CREATE|DROP|"
                r"GRANT|REVOKE|COPY|DO|CALL|EXECUTE|SET|RESET)\s+"
                r"(?:TABLE|ROLE|SCHEMA|DATABASE|FUNCTION|POLICY|INTO|FROM|ON|"
                r"SESSION|LOCAL)\b",
            )
        for expected in ("flyway_schema_history", "sanad_control_plane",
                         "has_table_privilege", "pg_default_acl", "prosecdef",
                         "relrowsecurity"):
            self.assertIn(expected, no_comments)

    def test_matrix_has_exact_live_26_table_names(self):
        expected = {
            "access_capabilities", "application_iam_contracts", "applications",
            "auth_token_tenant_index", "country_currencies",
            "flyway_schema_history", "hr_compliance_rules", "hr_country_packs",
            "login_tenant_index", "module_capabilities", "modules", "partners",
            "plan_module_entitlements", "plan_versions", "platform_audit_logs",
            "platform_countries", "prices", "product_entitlements", "products",
            "protected_system_roles", "saas_plan_entitlements", "saas_plans",
            "system_services", "tenants", "usage_metrics",
            "workflow_external_action_token_index",
        }
        with MATRIX.open(newline="", encoding="utf-8") as handle:
            rows = list(csv.DictReader(handle))
        names = [r["table_name"] for r in rows]
        self.assertEqual(len(names), 26)
        self.assertEqual(len(set(names)), 26)
        self.assertEqual(set(names), expected)
        self.assertTrue(all(r["decision_status"] in ("PENDING", "BLOCKED")
                            for r in rows))
        self.assertTrue(all(r["required_negative_or_compatibility_proof"]
                            for r in rows))

    def test_existing_forward_migration_security_guards_present(self):
        # Tests expected *source constraints*, NOT their production effects.
        paths = {
            "V20261115_1__platform_audit_logs_append_only_runtime_acl.sql":
                ("REVOKE UPDATE, DELETE, TRUNCATE", "G1_C4_POSTCONDITION"),
            "V20261118_1__tenants_control_plane_acl.sql":
                ("sanad_control_plane", "REVOKE INSERT, UPDATE, DELETE, TRUNCATE",
                 "G1_C4_CONTROL_PLANE_MEMBERSHIP_FORBIDDEN"),
            "V20261118_2__access_capabilities_control_plane_acl.sql":
                ("sanad_control_plane", "REVOKE INSERT, UPDATE, DELETE, TRUNCATE",
                 "G1_C4_POSTCONDITION"),
        }
        for name, markers in paths.items():
            with self.subTest(migration=name):
                text = (MIGRATIONS / name).read_text(encoding="utf-8")
                for marker in markers:
                    self.assertIn(marker, text)

    def test_separated_connection_implementation_exists(self):
        cp = ROOT / ("apps/sanad-platform/src/main/java/"
                     "com/sanad/platform/security/rls/ControlPlaneDataAccess.java")
        text = cp.read_text(encoding="utf-8")
        for marker in ("sanad.control-plane.datasource.url",
                       "sanad.control-plane.datasource.username",
                       "sanad.control-plane.datasource.password",
                       "HikariDataSource"):
            self.assertIn(marker, text)


if __name__ == "__main__":
    unittest.main()
