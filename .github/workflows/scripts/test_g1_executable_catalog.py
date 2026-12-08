#!/usr/bin/env python3
"""Pure contract tests; real PostgreSQL mutations run in scoped integration."""
import copy
import unittest
import g1_executable_catalog as catalog


class CatalogTests(unittest.TestCase):
    def setUp(self):
        self.source = {"routines":[{"security_definer":True,"config":[],
                        "acl":[[None,"owner","EXECUTE",False]],"definition":"fixture"}],
                       "triggers":[],"schema_acl":[],"extensions":[]}
        normal = dict(login=False,superuser=False,create_role=False,create_db=False,
                      replication=False,bypass_rls=False)
        self.roles = {"roles":[dict(normal,name="owner"),dict(normal,name="member")],
                      "memberships":[["member","owner","owner",False,False,False]]}
        self.target = copy.deepcopy(self.roles)
        self.target["roles"].append(dict(normal,name="g1_restore_admin",superuser=True,login=True))
        self.approved={"executable_catalog_sha256":catalog.digest(self.source),
                       "role_catalog_sha256":catalog.digest(self.roles)}

    def test_signed_review_counts_without_claiming_safety(self):
        r=catalog.review(self.source,self.roles,self.approved)
        self.assertTrue(r["source_catalog_bound_to_signed_review"])
        self.assertEqual(r["definer_without_explicit_search_path"],1)
        self.assertEqual(r["definer_public_execute"],1)
        self.assertFalse(r["semantic_safety_certified"])

    def test_definition_change_invalidates_review(self):
        self.source["routines"][0]["definition"]="changed"
        with self.assertRaisesRegex(SystemExit,"RECOVERY_SIGNED_EXECUTABLE_CATALOG_SHA256_MISMATCH"):
            catalog.review(self.source,self.roles,self.approved)

    def test_membership_options_change_invalidates_review(self):
        self.roles["memberships"][0][-1]=True
        with self.assertRaisesRegex(SystemExit,"RECOVERY_SIGNED_ROLE_CATALOG_SHA256_MISMATCH"):
            catalog.review(self.source,self.roles,self.approved)

    def test_normalized_membership_match(self):
        self.target["memberships"][0][2]="g1_restore_admin"
        r=catalog.verify(self.source,self.roles,self.source,self.target)
        self.assertEqual(r["application_membership_options"],"MATCH_NORMALIZED_GRANTOR")
        self.assertFalse(r["source_grantor_provenance_restored"])

    def test_set_role_escalation_rejected(self):
        self.target["memberships"][0][-1]=True
        with self.assertRaisesRegex(SystemExit,"RECOVERY_ROLE_MEMBERSHIP_OPTION_MISMATCH"):
            catalog.verify(self.source,self.roles,self.source,self.target)

    def test_external_edge_rejected(self):
        self.target["memberships"].append(["member","pg_read_all_data","g1_restore_admin",False,True,True])
        with self.assertRaisesRegex(SystemExit,"RECOVERY_TARGET_UNEXPECTED_EXTERNAL_ROLE_MEMBERSHIP"):
            catalog.verify(self.source,self.roles,self.source,self.target)

    def test_elevated_target_attribute_rejected(self):
        self.target["roles"][0]["bypass_rls"]=True
        with self.assertRaisesRegex(SystemExit,"RECOVERY_TARGET_ROLE_PRIVILEGE_NOT_NORMALIZED"):
            catalog.verify(self.source,self.roles,self.source,self.target)


if __name__=="__main__":
    unittest.main(verbosity=2)
