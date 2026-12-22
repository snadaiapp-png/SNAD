import pathlib
import unittest

WORKFLOW = pathlib.Path(".github/workflows/g1-production-order11-control-plane-provision.yml")

class Order11ConnectionContractTest(unittest.TestCase):
    def test_psql_is_bound_to_remote_supabase_pooler(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("PGHOST: aws-0-eu-central-1.pooler.supabase.com", text)
        self.assertIn("PGSSLMODE: require", text)
        self.assertNotIn("POOLER_HOST: aws-0-eu-central-1.pooler.supabase.com", text)
        self.assertGreaterEqual(text.count("psql "), 6)

if __name__ == "__main__":
    unittest.main()
