"""Source contract for rate-limit resilient pre-merge backend startup.

These tests validate workflow wiring only; real backend smoke must still run in Actions.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/pre-merge-operational-smoke.yml"
TRANSPORT = ROOT / "scripts/ci/prepare-maven-central.sh"
RETRY = ROOT / "scripts/ci/run-pmv-hrm-maven-429-retry.sh"


class SmokeMavenTransportContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = WORKFLOW.read_text()
        cls.transport = TRANSPORT.read_text()
        cls.retry = RETRY.read_text()
        cls.backend = cls.workflow.split("  backend-smoke:", 1)[1].split(
            "  frontend-smoke:", 1)[0]

    def test_approved_transport_is_before_app_launch(self):
        self.assertLess(self.backend.index("bash scripts/ci/prepare-maven-central.sh"),
                        self.backend.index("mvn --batch-mode --no-transfer-progress spring-boot:run"))
        self.assertIn("MAVEN_ARGS=", self.transport)

    def test_prestart_dependency_resolution_has_bounded_429_retry(self):
        self.assertIn("dependency:go-offline", self.backend)
        self.assertIn("bash ../../scripts/ci/run-pmv-hrm-maven-429-retry.sh", self.backend)
        self.assertLess(self.backend.index("dependency:go-offline"),
                        self.backend.index("mvn --batch-mode --no-transfer-progress spring-boot:run"))
        self.assertIn("max_attempts=3", self.retry)
        self.assertIn("Too Many Requests", self.retry)

    def test_backend_application_is_not_automatically_restarted(self):
        self.assertEqual(
            self.backend.count("mvn --batch-mode --no-transfer-progress spring-boot:run"), 1)
        self.assertNotIn("run-pmv-hrm-maven-429-retry.sh --batch-mode --no-transfer-progress spring-boot:run",
                         self.backend)

    def test_security_database_provisioning_not_removed(self):
        self.assertIn("Control-plane role membership isolation violated", self.backend)
        self.assertIn("runtime role inherits migration role", self.backend)
        self.assertIn("validate_backend_smoke.py", self.backend)

    def test_preflight_binds_to_pr_sha(self):
        self.assertIn('test "$(git rev-parse HEAD)"', self.backend)
        self.assertIn("github.event.pull_request.head.sha || github.sha", self.backend)
        self.assertIn("ref: ${{ github.event.pull_request.head.sha || github.sha }}", self.backend)


if __name__ == "__main__":
    unittest.main()
