# G1/C4 evidence ledger — 2026-12-04 (APPEND ONLY)

**Change:** `G1-CHG-101`. **Source base SHA:** `73dae67bbd51d978d3e87a34e3240ab8e09b5307`. **Review baseline:** issue [#1563](https://github.com/snadaiapp-png/SNAD/issues/1563). **Owner/CAB:** [#1530](https://github.com/snadaiapp-png/SNAD/issues/1530); [#1528](https://github.com/snadaiapp-png/SNAD/issues/1528).

**Status definitions:** VERIFIED = observed in actual returned source/test logs; VERIFIED_PREVIOUS_SHA = proof from other commit, not transferable automatically; PENDING = evidence not received; BLOCKED = prerequisite prevents legal/safe execution; UNVERIFIED = claimed but not independently revalidated. A link to code or a passing synthetic test is NEVER equivalent to an executed production guard.

| Evidence | Evidence source | Observed status | Must still prove |
|---|---|---|---|
| E01 code source SHA | [main merge](https://github.com/snadaiapp-png/SNAD/commit/73dae67bbd51d978d3e87a34e3240ab8e09b5307) | VERIFIED | Lock exact candidate SHA at future operational decision |
| E02 post-merge CI six jobs | [run 47220246440](https://github.com/snadaiapp-png/SNAD/actions/runs/47220246440) | VERIFIED: six SUCCESS on base SHA | Repeat after future code changes, do not infer production authorization |
| E03 production 3-user gate | [run 47220246294](https://github.com/snadaiapp-png/SNAD/actions/runs/47220246294) | SKIPPED | Authenticated live test after approval |
| E04 prior synthetic fullscope | [run 46887330312](https://github.com/snadaiapp-png/SNAD/actions/runs/46887330312) | VERIFIED_PREVIOUS_SHA: 34/34 synthetic PASS; protected fullscope SKIPPED | Production-derived authorized isolated restore, exact approved SHA, immutable evidence |
| E05 live production Flyway | Supabase MCP read-only `public.flyway_schema_history` query executed 2026-12-04 | VERIFIED direct read: `20261111.1` | Migration preflight / actual pending versions on deploy SHA, issue immutable redacted signed artifact |
| E06 role isolation live | Supabase `pg_roles` metadata read | VERIFIED direct read: `sanad_control_plane` ABSENT | Approved role provisioning, no membership between runtime and control-plane |
| E07 26-table RLS exception set | Supabase `pg_class` and `has_table_privilege` | VERIFIED direct read: 26 RLS-OFF; 24 runtime UPDATE/DELETE; specific `tenants`, `access_capabilities`, `platform_audit_logs` runtime DML still present | Every table classified; app caller tests; post-migration effective grants |
| E08 12 SECURITY DEFINER functions | Supabase catalog metadata query | VERIFIED direct read: 12 owned by `sanad_migrator`, `sanad` EXECUTE; PUBLIC/anon/authenticated EXECUTE denied | Per-routine authorized caller / hostile context tests, risks accepted or mitigated |
| E09 current source compensating migrations | Source `V20261115_1`, `V20261118_1`, `V20261118_2` | VERIFIED source presence only | Exact sequence on isolated PG17 and direct effective ACL/role/tenant verification |
| E10 preflight SQL | [PR #1564](https://github.com/snadaiapp-png/SNAD/pull/1564) | VERIFIED merged source | Entire script run and stored redacted result on final SHA |
| E11 current PR static source tests | New PR (this change) | UNVERIFIED until workflow reports | Run `python3 -m unittest discover -s tests/security/g1-c4 -p 'test_g1_c4_preflight_contract.py'` and inspect logs |
| E12 isolated DB negative test | Existing separated-topology security suite | PENDING on new SHA | Real logins, SQLSTATE 42501 denials, positive admin-path, role membership, tenant A/B |
| E13 backup encryption and key custody | Data owner & operations attestation | PENDING | Encryption at rest/in transit, keys, retention, purge, redaction, independent custodian |
| E14 isolated approved target | Supabase project `wmlimglmvfirxhiwfekb` historically INACTIVE | BLOCKED | Explicitly designated, separate empty system id, independent approval, and managed-platform scope |
| E15 RPO/RTO actual recovery metrics | Protected fullscope recovery action | BLOCKED | CAB & GitHub environment authorizations, actual production-derived evidence |
| E16 external CAB uniqueness | [owner register](https://github.com/snadaiapp-png/SNAD/issues/1530#issuecomment-7385651786) | PENDING: literal placeholder remains | Owner independently verifies all applicable external CAB sources or documents inapplicability |
| E17 independent reviewer technical decision | [#1563](https://github.com/snadaiapp-png/SNAD/issues/1563) | HOLD as last verified security decision; [PR #1564 approval](https://github.com/snadaiapp-png/SNAD/pull/1564) is **not** full security approval | Per-requirement risk sign-off from actual reviewer with independence attestation |
| E18 Production environment authorization | GitHub protected environment | PENDING | Approval event for exact scoped action by authorized independent reviewer |
| E19 production security deployment and payments | Release/CAB gate | BLOCKED | All dependencies, exact SHA and immutable image digest, smoke/3 user acceptance, payment approval separate |

**Execution performed by this evidence-collection PR:** only new documents/matrix and non-invasive source test; no data mutation, no PostgreSQL permission changes, no production restore/deploy/payment changes. No owner or independent reviewer approval asserted.

**Gate:** `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.

Reviewer: confirm evidence hashes, immutable run IDs, authentic account identity and role separation. Owner: record real CAB uniqueness and risk acceptance only after inspection.