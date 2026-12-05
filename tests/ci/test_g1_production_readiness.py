"""Behavioral tests of the metadata-only, fail-closed G1 readiness evaluator."""
import importlib.util
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("g1_gate", ROOT / "scripts/ci/g1_production_readiness.py")
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


def nominal():
    return dict(
        flyway_head="20261205.1", control_plane_present=True,
        rls_off=2, approved_rls_off_exceptions=2, rls_off_write=0,
        tables_total=321, security_definers=12, runtime_executable_definers=12,
        reviewed_runtime_definer_callers=12,
        critical_runtime_dml={name: {"update": False, "delete": False}
                              for name in gate.CRITICAL_TABLES},
    )


class G1ReadinessContractTest(unittest.TestCase):
    def test_conditions_met_is_not_production_approval(self):
        self.assertEqual(gate.evaluate(nominal(), "20261205.1"), [])

    def test_observed_production_drift_stays_blocked(self):
        data = nominal()
        data.update(flyway_head="20261111.1", control_plane_present=False,
                    rls_off=26, rls_off_write=24)
        data["critical_runtime_dml"]["tenants"]["update"] = True
        self.assertGreaterEqual(len(gate.evaluate(data, "20261205.1")), 4)

    def test_missing_review_is_blocked(self):
        data = nominal()
        del data["reviewed_runtime_definer_callers"]
        self.assertTrue(gate.evaluate(data, "20261205.1"))

    def test_unreviewed_rls_exceptions_blocked(self):
        data = nominal()
        data["approved_rls_off_exceptions"] = 0
        self.assertTrue(gate.evaluate(data, "20261205.1"))

    def test_invalid_critical_acl_blocked(self):
        data = nominal()
        del data["critical_runtime_dml"]["tenants"]
        self.assertTrue(gate.evaluate(data, "20261205.1"))

    def test_incomplete_snapshot_blocked(self):
        data = nominal()
        del data["flyway_head"]
        self.assertIn("missing field: flyway_head", gate.evaluate(data, "20261205.1"))

    def test_boolean_not_accepted_as_count(self):
        data = nominal()
        data["rls_off_write"] = False
        self.assertTrue(gate.evaluate(data, "20261205.1"))


if __name__ == "__main__":
    unittest.main()
