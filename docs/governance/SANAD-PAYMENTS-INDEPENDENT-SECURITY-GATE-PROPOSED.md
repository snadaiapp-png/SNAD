# SANAD — Separate payment security gate and test plan (PROPOSAL)

**Effective status:** PROPOSED / NOT IMPLEMENTED. This is a test and authorization contract, **not** a passing test report, a payment provider certification or activation approval.

## Boundary

- `G1-CHG-NNN` controls base platform RLS/identity/privileged database/production release. G1 and core production may become GO while live payments stay **OFF**, but only if payment-disabled behavior is verified and there is no unresolved shared critical dependency affecting core safety.
- `PAY-CHG-NNN` controls live money movement. It requires its own reviewer decision, exact source SHA and config/provider digest, immutable payment test artifact and payment-only readiness certificate.
- The same independent reviewer can make each final **human** decision; a valid core approval never substitutes for a payment decision or payment test.

## Required independent payment checks

| Check ID | Required proof | Pass criteria |
|---|---|---|
| PAY-01 | Provider connection, merchant eligibility, live-mode authorization | Provider status and allowed mode verified; no activation solely by app toggle |
| PAY-02 | Secret/key isolation and webhook signature | Incorrect signatures, expired secrets and wrong key scope rejected |
| PAY-03 | Payment intent / amount / currency / tenant ownership | Amount and currency immutable after authorization; cross-tenant or forged payment denied |
| PAY-04 | Idempotency, retries and concurrent requests | Repeat/replay does not create a duplicate charge or ledger posting |
| PAY-05 | Webhook replay/ordering | Invalid, stale, duplicate or out-of-order events fail closed or are safely idempotent |
| PAY-06 | Authorization/capture/settlement events | State machine and provider reconciliation match test evidence |
| PAY-07 | Refund, cancel and dispute | Correct entitlement/accounting state; negative paths handled without data loss |
| PAY-08 | Ledger and reconciliation | Balances and immutable audit events agree with provider transaction results |
| PAY-09 | Outage/timeout/network rollback | No false-paid status, double-charge or uncontrolled retry |
| PAY-10 | Payment OFF mode | On payment-disabled core release, no live charge/capture/settlement initiation; dedicated negative test PASS |
| PAY-11 | Applicable regulatory/provider/compliance requirements | Evidence of actual obligations and applicable permissions, not blanket assertion |
| PAY-12 | Payment scoped CI + evidence and certificate | Non-zero real tests, terminal PASS on payment SHA, redacted immutable run report, independent reviewer authenticated GO |

## Distinct execution outcomes

| Core G1 / production | Payments gate | Intended action |
|---|---|---|
| GO | OFF / HOLD / FAIL | Permit **non-payment** core deployment only if payment-disabled negative test passes and shared safety controls pass. Payments stay OFF |
| GO | PASS + reviewer PAYMENTS GO | May activate live payments **only** after provider/external/legal requirements, separate protected activation execution and live-mode safeguards pass |
| HOLD or NO-GO | PASS | No payment activation until underlying production substrate is approved and safe |
| HOLD or NO-GO | FAIL | Neither unsafe production nor payments may be approved |

## Evidence records required

`payments-test-results.json` with SHA, environment, provider mode, test names/counts, PASS/FAIL/SKIPPED, workflow run and timestamp; `payments-security-decision.md` signed by the appointed reviewer with `PAY-CHG-NNN` and explicit GO/OFF/HOLD; `payment-certificate.json` only for eligible GO (must never claim proofs not available).

**Existing behavior requiring later technical reconciliation:** `.github/workflows/production-release.yml` currently invokes `scripts/production/verify-r0c13-g11-disabled.sh` and records provider DISABLED/live payment OFF. Do **not** remove this negative smoke from core production until a tested replacement enforces payment-disabled non-payment releases. A new independent payment-security workflow and payment-activation path require separate implementation and review. The proposed policy changes neither one now.

**Current real project status:** `G1=HOLD`, `PRODUCTION=NO-GO`, `PAYMENTS=OFF`. 
