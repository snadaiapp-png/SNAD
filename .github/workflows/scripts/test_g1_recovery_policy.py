#!/usr/bin/env python3
"""Real signature verification with ephemeral fixture keys; no DB access."""
import base64
import hashlib
import json
import subprocess
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

from g1_recovery_policy import load_policy, PolicyError


def b64(value):
    return base64.b64encode(value).decode("ascii")


class RecoveryPolicyTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.root = Path(cls.temp.name)
        cls.key = cls.root / "fixture-private.pem"
        cls.pub = cls.root / "fixture-public.pem"
        subprocess.run(["/usr/bin/openssl", "genpkey", "-algorithm", "RSA",
                        "-pkeyopt", "rsa_keygen_bits:2048", "-out", str(cls.key)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(["/usr/bin/openssl", "pkey", "-in", str(cls.key), "-pubout",
                        "-out", str(cls.pub)], check=True, capture_output=True)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def setUp(self):
        self.now = datetime(2026, 12, 7, 12, tzinfo=timezone.utc)
        self.env = {
            "GITHUB_REPOSITORY": "snadaiapp-png/SNAD",
            "GITHUB_REF": "refs/heads/main", "GITHUB_EVENT_NAME": "workflow_dispatch",
            "GITHUB_WORKFLOW_REF": "snadaiapp-png/SNAD/.github/workflows/g1-production-restore-ephemeral.yml@refs/heads/main",
            "GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1",
            "CHANGE_TICKET": "G1-CHG-101",
            "G1_RECOVERY_SIGNER_PUBLIC_KEY_B64": b64(self.pub.read_bytes()),
            "G1_RECOVERY_SIGNER_KEY_SHA256": hashlib.sha256(self.pub.read_bytes()).hexdigest(),
        }
        self.policy = {
            "version": 4, "purpose": "LIMITED_RESTORE_REHEARSAL",
            "change_ticket": "G1-CHG-101", "repository": "snadaiapp-png/SNAD",
            "sha": "a" * 40, "run_id": "123", "run_attempt": "1",
            "not_before": "2026-12-07T11:00:00Z", "expires": "2026-12-07T13:00:00Z",
            "decision_ref": "fixture-review-123", "target_policy": "SAME_JOB_LOCAL_PG17_DYNAMIC_ID",
            "data_custody": "APPROVED_EPHEMERAL_GITHUB_HOSTED_TMPFS",
            "source_host": "fixture.invalid", "source_port": 5432,
            "source_database": "postgres", "source_user": "fixture_reader",
            "source_system_id": "1234567890123456789", "source_ca_sha256": "b"*64,
            "schemas": ["public", "audit"], "flyway": "20261111.1",
            "extensions": ["btree_gist", "pgcrypto"], "tmpfs_mib": 512,
            "max_source_bytes": 50000000, "max_archive_bytes": 10000000,
            "max_rehearsal_seconds": 600, "max_snapshot_age_seconds": 300,
            "executable_catalog_sha256": "d"*64, "role_catalog_sha256": "e"*64,
            "max_tmpfs_used_bytes": 480 * 1024 * 1024,
            "min_host_available_bytes": 2048 * 1024 * 1024,
            "limitations_accepted": [
                "NO_DURABLE_BACKUP", "NO_G1_CERTIFICATION",
                "LOGICAL_ROW_HASH_PARITY_NOT_PHYSICAL_OR_DURABLE_PROOF", "NO_SECURE_ERASE_ATTESTATION",
                "NON_MVCC_SEQUENCE_OBSERVATIONS_NOT_QUIESCENCE_PROOF", "LOCAL_LOOPBACK_SCRAM_WITHOUT_TLS",
                "SAMPLED_RESOURCE_LIMITS_NOT_CONTINUOUS_PEAK_PROOF", "REHEARSAL_TIME_NOT_BUSINESS_RTO_OR_DURABLE_RPO",
                "EXECUTION_SANDBOX_NOT_VM_CUSTODY_ATTESTATION",
                "SIGNED_CATALOG_REVIEW_NOT_SEMANTIC_SAFETY_PROOF",
                "TARGET_ROLE_ATTRIBUTES_AND_GRANTOR_NORMALIZED"],
        }

    def sign(self, raw=None):
        raw = json.dumps(self.policy, sort_keys=True).encode() if raw is None else raw
        p = self.root / "policy.json"
        sig = self.root / "policy.sig"
        p.write_bytes(raw)
        subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-sign", str(self.key),
                        "-out", str(sig), str(p)], check=True, capture_output=True)
        self.env.update(G1_RECOVERY_POLICY_B64=b64(raw),
                        G1_RECOVERY_POLICY_SIGNATURE_B64=b64(sig.read_bytes()))
        return raw

    def rejected(self, token):
        with self.assertRaisesRegex(PolicyError, "^" + token + "$"):
            load_policy(self.env, self.now)

    def test_valid_signature_and_run_binding(self):
        raw = self.sign()
        actual, digest = load_policy(self.env, self.now)
        self.assertEqual(actual, self.policy)
        self.assertEqual(digest, hashlib.sha256(raw).hexdigest())

    def test_missing_policy(self):
        self.rejected("RECOVERY_POLICY_MATERIAL_MISSING_OR_OVERSIZED")

    def test_unsigned_modified_policy(self):
        raw = self.sign()
        self.env["G1_RECOVERY_POLICY_B64"] = b64(raw + b" ")
        self.rejected("RECOVERY_POLICY_SIGNATURE_INVALID")

    def test_unpinned_key(self):
        self.sign()
        self.env["G1_RECOVERY_SIGNER_KEY_SHA256"] = "c"*64
        self.rejected("RECOVERY_SIGNER_KEY_NOT_PINNED")

    def test_wrong_sha_run_or_attempt(self):
        self.sign()
        for key, value in (("GITHUB_SHA", "b"*40), ("GITHUB_RUN_ID", "999"),
                           ("GITHUB_RUN_ATTEMPT", "2")):
            with self.subTest(key=key):
                old = self.env[key]
                self.env[key] = value
                self.rejected("RECOVERY_POLICY_RUN_BINDING_MISMATCH")
                self.env[key] = old

    def test_wrong_workflow_context(self):
        self.sign()
        for key, value in (("GITHUB_EVENT_NAME", "pull_request"),
                           ("GITHUB_REF", "refs/heads/topic"), ("CHANGE_TICKET", "G1-CHG-999"),
                           ("GITHUB_WORKFLOW_REF", "other"), ("GITHUB_REPOSITORY", "fork/SNAD")):
            with self.subTest(key=key):
                old = self.env[key]
                self.env[key] = value
                self.rejected("RECOVERY_CONTEXT_NOT_AUTHORIZED")
                self.env[key] = old

    def test_expired_signed_policy(self):
        self.policy["expires"] = "2026-12-07T11:30:00Z"
        self.sign()
        self.rejected("RECOVERY_POLICY_WINDOW_INVALID")

    def test_oversized_signed_capacity(self):
        self.policy["max_archive_bytes"] = 999999999
        self.sign()
        self.rejected("RECOVERY_POLICY_CAPACITY_INVALID")

    def test_invalid_signed_resource_and_time_budgets(self):
        for key, value in (("max_tmpfs_used_bytes", 513*1024*1024),
                           ("min_host_available_bytes", 1),
                           ("max_snapshot_age_seconds", 601),
                           ("max_rehearsal_seconds", 5401)):
            with self.subTest(key=key):
                old = self.policy[key]
                self.policy[key] = value
                self.sign()
                self.rejected("RECOVERY_POLICY_CAPACITY_INVALID")
                self.policy[key] = old

    def test_v2_policy_not_reusable(self):
        self.policy["version"] = 2
        self.sign()
        self.rejected("RECOVERY_POLICY_RUN_BINDING_MISMATCH")

    def test_v3_policy_not_reusable(self):
        self.policy["version"] = 3
        self.sign()
        self.rejected("RECOVERY_POLICY_RUN_BINDING_MISMATCH")

    def test_catalog_digest_required_and_valid(self):
        for field in ("executable_catalog_sha256","role_catalog_sha256"):
            with self.subTest(field=field):
                original = self.policy.pop(field)
                self.sign()
                self.rejected("RECOVERY_POLICY_FIELDS_INVALID")
                self.policy[field] = "not-a-digest"
                self.sign()
                self.rejected("RECOVERY_POLICY_CATALOG_DIGEST_INVALID")
                self.policy[field] = original

    def test_scope_limitation_must_be_explicit(self):
        self.policy["limitations_accepted"] = []
        self.sign()
        self.rejected("RECOVERY_POLICY_SCOPE_NOT_AUTHORIZED")

    def test_managed_schema_in_signed_scope(self):
        self.policy['schemas'].append('auth')
        self.sign()
        self.rejected('RECOVERY_POLICY_MANAGED_SCHEMA_FORBIDDEN')

    def test_duplicate_key_signed_json(self):
        raw = json.dumps(self.policy).encode()
        self.sign(raw[:-1] + b', "version": 1}')
        self.rejected("RECOVERY_POLICY_DUPLICATE_KEY")


if __name__ == "__main__":
    unittest.main(verbosity=2)
