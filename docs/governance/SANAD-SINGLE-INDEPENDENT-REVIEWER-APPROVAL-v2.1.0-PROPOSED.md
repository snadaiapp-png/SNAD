# SANAD — Single Independent Reviewer Approval Policy (PROPOSED v2.1.0)

**Status:** PROPOSED; NOT EFFECTIVE until authenticated owner ratification and protected merge.  
**Scope:** Internal human approval path for G1 security closure, production release and payments enablement.  
**Owner policy sponsor:** `snadaiapp-png` (must authenticate ratification).  
**Intended final human approver:** the properly authorized independent reviewer designated in the current change record; historically `abdulrhmansenan1985-creator` identified as Engineer Adel Bajaber, identity/independence to be personally confirmed.  
**Supersedes when effective:** Human-signature-count parts of `CHANGE-MANAGEMENT.md` §10.3–§10.5, and any contradictory owner/delegate *release-signature* instructions in `SANAD-CONTINUOUS-SECURITY-RELEASE-GOVERNANCE-2026-11-14.md`. Technical controls and external obligations always prevail.

## 1. Decision — ONE human final approver, evidence not optional

Replace sequential internal T + E + O/CAB signatures with **one accountable independent reviewer decision** for a specified SHA, image digest, environment, change ID and release scope. The reviewer may grant G1 security closure and non-payment production authorization first. **Only after both are verified complete**, the same authenticated reviewer identity may separately decide payment activation. The G1/core decision and PAYMENTS decision may be signed by the same reviewer, but payment testing, authorization and certification remain independent; no implicit combined GO.

**The project owner sets and adopts this delegation once through a protected policy decision.** Routine decisions under the effective delegation need no separate owner signature, internal CAB committee or independent certificate. CAB remains a **generated audit/unique change identifier and evidence log**, not another human approval. Operator, DBA and implementation personnel perform technical tasks; their work records are not extra sign-offs.

The reviewer must be a real authorized human account, not the change author/deployer, and cannot use alternate/shared accounts to self-approve. A second approval can still be legally or externally required (payment provider, regulator, customer contract, insurer, GitHub organization rules); this internal policy cannot waive it.

## 2. Minimal evidence package (one PR + one index)

Automate collection of:
- exact merged SHA, artifact/image digest, environment, timestamp, requested change ID and approved scope;
- required CI/PMV results and test outputs for the exact SHA (FAIL / SKIPPED / PENDING never PASS);
- relevant auth, RLS, tenant isolation, privileged role/SECURITY DEFINER and migration drift checks, including production-aware negative tests where necessary;
- backup and tested isolated recovery/rollback feasibility for state-affecting deployments, with custody and data protection, RPO/RTO appropriate to scope;
- payment-provider sandbox/production readiness, authorization/refund/idempotency, webhook signature/secret custody, duplicate-charge prevention, reconciliation and legal/provider obligations for PAYMENTS_GO.

All evidence must be real and linked. A reviewer may not convert unknown tests or critical unresolved cross-tenant, credential, funds-transfer or data-loss risks into PASS by signing.

## 3. One decision record and automated execution

A single authenticated record (e.g., a reviewer comment on the change issue or a signed document referenced from a protected PR) contains:

```text
POLICY=SANAD-SINGLE-REVIEWER-v2.1.0
CHANGE_ID=G1-CHG-NNN
SOURCE_SHA=<40-hex>
DEPLOYED_IMAGE_DIGEST=<sha256:... or N/A if not deploying>
TARGET_ENVIRONMENT=production
EVIDENCE_INDEX=<immutable URI>
REVIEWER_ACCOUNT=<authenticated reviewer>
REVIEWER_INDEPENDENCE=CONFIRMED|CONFLICT|UNVERIFIED
SECURITY_DECISION=APPROVED|HOLD|REJECTED
PRODUCTION_DECISION=GO|NO-GO|HOLD
PAYMENTS_DECISION=GO|OFF|HOLD
RESIDUAL_RISKS=<links and dispositions>
DECISION_TIME_UTC=<timestamp>
```

A machine gate validates reviewer identity, approval currency, exact SHA/digest and all objective prerequisites; an issue comment by itself cannot override existing GitHub environment protection. If GitHub requires an environment approval UI event, the **same independent reviewer** can provide that event as the mechanical implementation of the same human decision (not a second approver). The operator or automation dispatching the workflow must be a different identity; preserve `prevent_self_review`. An existing protected environment may require reconfiguration by an authorized repository administrator in a separate reviewed task; **this document does not change its settings**.

A valid reviewer decision may authorize executing **only the scopes expressly approved**. For example, `SECURITY_DECISION=APPROVED` does not enable payments. Actual production tests, safe deployment and payment-provider integration remain independent engineering work and automatic fail-closed gates.

## 3.1 Single attestation as the complete HUMAN approval record

For the specific approved SHA and release scope, the independent reviewer (Engineer Adel Bajaber, **after** the owner's authenticated designation and identity confirmation) may issue **one consolidated, authenticated attestation**. That single document is the full **human** evidence of approval; no second internal committee meeting, redundant signature, separate owner's per-release sign-off, or repeated manual review of documents is required.

An attestation may state that the reviewer personally inspected and accepted an immutable, machine-generated evidence index. That statement **does not replace the underlying test results** or independently certify unknown facts. Security/core-production readiness and payment readiness must be independently recorded and independently tested; an automated certificate may be issued **only for each verified scope** when all configured technical and legal/provider controls have terminal valid evidence.

Automation should gather and verify evidence without asking the reviewer or owner for additional administrative attachments where the same information is already captured in authoritative immutable CI, database and provider records. Missing evidence must be generated through real tests or independently verified; it must never be deemed present merely because the reviewer signed.

If any objective prerequisite fails or is unavailable, record `HOLD` for that scope rather than representing `PASS`. A release or payment certificate must not state unconditional security or absence of risks without grounds. The reviewer cannot use a policy document to bypass GitHub environment protection, legal obligations, or provider-specific payment controls.

## 3.1A Mandatory rollout order — finish G1 and production BEFORE payments

The reviewer first completes the **G1 security and non-payment production** approval and deployment with independent real test evidence, on the exact released SHA. While core launch is in progress, `PAYMENTS=OFF` and the production payment-disabled negative test remains mandatory. The project must record G1 closure and an independently verified non-payment `PRODUCTION=GO` before opening a new `PAY-CHG-NNN` work item or starting payment-activation execution.

**Only then** begin payments as a distinct project/change with independently executed payment tests, new evidence and a separate `PAYMENTS_DECISION`. A single named reviewer may be the decision maker for both phases, but the G1/prod signature neither activates payments nor substitutes for any payment test or provider requirement. If payments fail, the already safe payment-disabled production remains eligible to operate; shared critical controls still fail closed.

This temporal sequencing takes precedence over the convenience of a combined signature covering all scopes: **do not request a payment GO in the initial G1 closure decision.**

## 3.2 Separate PAYMENTS security lane and independent test execution (owner-requested amendment)

**Two independent release decisions and evidence chains:**

- **G1 / core production lane:** `SECURITY_DECISION` and `PRODUCTION_DECISION` verify core application, tenancy, RLS, role privileges, database migrations, recovery readiness and application production acceptance. They do not require the *payments-specific* provider activation test suite when payments remain technically disabled and core deployment cannot initiate live charges.
- **PAYMENTS lane:** `PAYMENTS_DECISION` is independently evaluated on its **own payment SHA/digest and configuration**, with a separate workflow, test report, immutable evidence index and **payment-only readiness certificate**. Successful G1/production tests are NOT proof of payment security and do not set `PAYMENTS_DECISION=GO`.

**Payment lane minimum required real evidence:** provider agreement/eligibility for live use where applicable, merchant keys and restricted credential custody, payment initiation/authorization/capture/settlement, webhook signature verification and replay defense, idempotency/no duplicate charges, amounts/currency/tenant binding, refund/cancellation/chargeback handling, ledger reconciliation, failure-path and rollback/disable switch, and any applicable PCI/data-protection requirements. Document actual sandbox and relevant production-safe tests, test counts, run IDs and traceable results.

**Independent failure semantics:** `PAYMENTS_TESTS=FAIL|SKIPPED|PENDING` forces `PAYMENTS=OFF` but should not, by itself, reject a separately safe non-payment core release **provided live payment functions are demonstrably disabled** and no shared authorization, data-isolation, financial-integrity, or deployment-safety dependency is broken. Conversely `PRODUCTION=NO-GO` prevents switching live payments ON because payment collection cannot safely operate without its production substrate. A shared severe control failure (tenant isolation, auth, secrets, payment tables, key material or any common service) blocks the affected lanes based on its actual impact; do not falsely claim all lanes are independent of shared dependencies.

**Distinct record format:**

```text
CORE_CHANGE_ID=G1-CHG-NNN
CORE_SOURCE_SHA=<40-hex>
G1_SECURITY_DECISION=APPROVED|HOLD|REJECTED
CORE_PRODUCTION_DECISION=GO|NO-GO|HOLD
CORE_EVIDENCE_INDEX=<immutable reference>
PAYMENTS_CHANGE_ID=PAY-CHG-NNN
PAYMENTS_SOURCE_SHA=<40-hex>
PAYMENTS_CONFIG_DIGEST=<recorded value>
PAYMENTS_TEST_RESULT=PASS|FAIL|SKIPPED|UNVERIFIED
PAYMENTS_EVIDENCE_INDEX=<independent immutable reference>
PAYMENTS_DECISION=GO|OFF|HOLD
PAYMENTS_CERTIFICATE=ISSUED|NOT_ISSUED
REVIEWER_ACCOUNT=<authenticated independent reviewer>
```

**Approval simplification is preserved:** the same formally designated independent reviewer may issue the human decision for each lane, but the evidence and test results are distinct and payment authorization must be explicit. Do not infer either from the other, from signature alone, or from GitHub PR merge. The separate payment test workflow and certificate issuance automation require a later technical PR and demonstrated execution; adding this policy does **not** create them.

## 4. No unapproved waiver of technical safety

STOP when required CI is incomplete/failed/skipped, production Flyway/RLS/ACL is discrepant, protected recovery evidence missing for relevant risks, unsafe secrets exposure, key controls fail, severe security defect unresolved, provider/legal approval missing or operator/reviewer separation violated. Record `HOLD` and remediate.

Do not lower RLS, give runtime `BYPASSRLS`, use `SET ROLE` to privileged control plane, skip HRM tests, fake a restoration test, permit production payment collection without required evidence, or remove audit trail merely to obtain GO.

## 5. Transition (NOT accomplished by merely merging this proposal)

1. The repository owner explicitly ratifies this one-time delegation and names the independent reviewer/account and scope, via authenticated protected approval.
2. Review PR, merge policy, and mark its effective exact SHA and date; reconcile `CHANGE-MANAGEMENT.md` §10 with this annex and document superseded human-signature clauses.
3. In a distinct technical PR, inventory current GitHub branch/environment rules and production/payment workflows, revise **only redundant human approval checkpoints** consistent with permissions; retain required checks and record approval events. Verify that there is still one human final approver plus a separate initiating identity. Never assume GitHub permissions or existing rule changes.
4. Existing `G1-CHG-101` and historical issues retain their previous `HOLD` / `UNDER_REVIEW` states until the named reviewer examines fresh evidence and records a **new exact-SHA decision**. Existing migration, isolated recovery, CAB uniqueness, production verification and payment security gaps are **not closed by this policy**.
5. Formal activation is separately evidenced via CI + actual environment/config checks; until verified, use current effective rules.

**Current state at proposal creation:** `G1=HOLD`, `PRODUCTION=NO-GO`, `PAYMENTS=OFF`.
