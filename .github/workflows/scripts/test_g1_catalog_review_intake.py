#!/usr/bin/env python3
"""Real OpenSSL permit verification and offline V4 binding. Fixture keys only."""
import copy
import hashlib
import json
import os
import subprocess
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path
from unittest.mock import patch

import g1_catalog_review_intake as intake
import g1_executable_catalog as catalog
import test_g1_recovery_policy as fixture


class IntakeTests(fixture.RecoveryPolicyTests):
    """Inherited V4 regressions plus distinct metadata permit tests."""
    def setUp(self):
        super().setUp()
        self.request = {
            "version":1,"purpose":intake.PURPOSE,"repository":intake.REPO,
            "sha":self.policy["sha"],"change_ticket":"G1-CHG-101",
            "decision_ref":"fixture-metadata-read-123",
            "data_custody":"APPROVED_ENCRYPTED_LOCAL_REVIEW_STORAGE",
            **{k:self.policy[k] for k in ("not_before","expires","source_host",
                "source_port","source_database","source_user","source_system_id",
                "source_ca_sha256","schemas")}}
        self.pin=hashlib.sha256(self.pub.read_bytes()).hexdigest()
        self.executable={"routines":[],"triggers":[],"schema_acl":[],"extensions":[]}
        self.roles={"roles":[],"memberships":[]}
        self.policy.update(executable_catalog_sha256=catalog.digest(self.executable),
                           role_catalog_sha256=catalog.digest(self.roles))
        summary={"scope":"METADATA_ONLY_NOT_APPROVED","observed_catalogs_equal":True,
                 **{k:self.policy[k] for k in ("sha","source_host","source_port",
                        "source_database","source_system_id","source_ca_sha256",
                        "executable_catalog_sha256","role_catalog_sha256")}}
        summary["schemas"]=sorted(self.policy["schemas"])
        self.bundle={"summary":summary,"executable_catalog":self.executable,
                     "role_catalog":self.roles}

    def permit_bytes(self):
        raw=json.dumps(self.request,sort_keys=True).encode()
        p=self.root/"permit.json"; sig=self.root/"permit.sig"
        p.write_bytes(raw)
        subprocess.run(["/usr/bin/openssl","dgst","-sha256","-sign",str(self.key),
                        "-out",str(sig),str(p)],check=True,capture_output=True)
        return raw,sig.read_bytes()

    def checked(self, raw, sig, pin=None, sha=None):
        return intake.permit(raw,sig,self.pub.read_bytes(),pin or self.pin,
                             sha or self.policy["sha"],self.now)

    def test_metadata_permit_valid_not_restore(self):
        raw,sig=self.permit_bytes()
        self.assertEqual(self.checked(raw,sig),self.request)
        self.env.update(G1_RECOVERY_POLICY_B64=fixture.b64(raw),
                        G1_RECOVERY_POLICY_SIGNATURE_B64=fixture.b64(sig))
        self.rejected("RECOVERY_POLICY_FIELDS_INVALID")

    def test_permit_tampering(self):
        raw,sig=self.permit_bytes()
        with self.assertRaisesRegex(SystemExit,"CATALOG_INTAKE_SIGNATURE_INVALID"):
            self.checked(raw+b" ",sig)

    def test_permit_wrong_pin_or_sha(self):
        raw,sig=self.permit_bytes()
        for opts,token in (({"pin":"0"*64},"CATALOG_INTAKE_SIGNER_NOT_PINNED"),
                           ({"sha":"c"*40},"CATALOG_INTAKE_PERMIT_BINDING_INVALID")):
            with self.subTest(opts=opts),self.assertRaisesRegex(SystemExit,token):
                self.checked(raw,sig,**opts)

    def test_permit_wrong_purpose_or_expired(self):
        for field,value,token in (("purpose","LIMITED_RESTORE_REHEARSAL","CATALOG_INTAKE_PERMIT_BINDING_INVALID"),
                                  ("expires","2026-12-07T11:30:00Z","CATALOG_INTAKE_WINDOW_INVALID"),
                                  ("schemas",["public","auth"],"CATALOG_INTAKE_SCOPE_INVALID")):
            original=self.request[field]
            self.request[field]=value
            try:
                raw,sig=self.permit_bytes()
                with self.subTest(field=field),self.assertRaisesRegex(SystemExit,token):
                    self.checked(raw,sig)
            finally:
                self.request[field]=original

    def test_offline_v4_binding(self):
        self.sign()
        with patch("g1_catalog_review_intake.integrity.exported",side_effect=AssertionError("unexpected DB access")):
            result=intake.verify_v4(self.bundle,self.env,self.now)
        self.assertFalse(result["restore_authorized"])
        self.assertFalse(result["independent_review_complete"])

    def test_offline_v4_rejects_changed_catalog_and_scope(self):
        self.sign()
        for mutation,token in (("catalog","RECOVERY_SIGNED_EXECUTABLE_CATALOG_SHA256_MISMATCH"),
                               ("summary","CATALOG_INTAKE_V4_BINDING_MISMATCH")):
            b=copy.deepcopy(self.bundle)
            if mutation=="catalog":
                b["executable_catalog"]["triggers"].append(["changed"])
            else:
                b["summary"]["schemas"]=["public"]
            with self.subTest(mutation=mutation),self.assertRaisesRegex(SystemExit,token):
                intake.verify_v4(b,self.env,self.now)

    def test_private_output_permissions_and_no_overwrite(self):
        with tempfile.TemporaryDirectory() as d:
            p=intake.private_directory(d)/"summary.json"
            intake.write_private(p,{"fixture":True})
            self.assertEqual(p.stat().st_mode & 0o777,0o600)
            with self.assertRaises(FileExistsError):
                intake.write_private(p,{})
            self.assertEqual(json.loads(p.read_text()),{"fixture":True})
            os.chmod(d,0o755)
            with self.assertRaisesRegex(SystemExit,"CATALOG_INTAKE_PRIVATE_DIRECTORY_REQUIRED"):
                intake.private_directory(d)


if __name__=="__main__":
    unittest.main(verbosity=2)
