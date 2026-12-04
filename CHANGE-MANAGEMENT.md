# CHANGE MANAGEMENT — SANAD Execution Framework

**Status:** ACTIVE v2.0.0 (governance only; effective on protected merge of this reconciliation PR)
**Version:** 2.0.0 (owner-ratified governance; repository status reconciliation pending merge)
**Date:** 2026-08-03 (v1.0.0) / 2026-12-03 (governance owner decision)
**Owner governance-only adoption evidence:** [GitHub repository OWNER decision](https://github.com/snadaiapp-png/SNAD/issues/1530#issuecomment-7370046638), 2026-12-03; governance code previously merged as [PR #1558](https://github.com/snadaiapp-png/SNAD/pull/1558). Operational `G1-CHG-101` remains PROPOSED.

---

## Overview

Every future framework change MUST follow this change management process.

---

## Change Management Requirements

### Required Documents

For every framework change, the following MUST be included:

| Document | Description | Required |
|----------|-------------|----------|
| **Architecture Decision Record (ADR)** | Documents the decision and rationale | ✅ Yes |
| **Migration Guide** | How to migrate from old to new | ✅ Yes |
| **Compatibility Analysis** | Impact on existing consumers | ✅ Yes |
| **Risk Assessment** | Potential risks and mitigations | ✅ Yes |
| **Regression Tests** | Tests to prevent regressions | ✅ Yes |

---

## Architecture Decision Record (ADR)

### Template

```markdown
# ADR-XXXX: [Title]

## Status

[Proposed | Accepted | Deprecated | Superseded]

## Context

[Describe the context and problem]

## Decision

[Describe the decision made]

## Consequences

### Positive
- [List positive consequences]

### Negative
- [List negative consequences]

### Risks
- [List risks]

## Alternatives Considered

### Alternative 1: [Name]
[Description and why not chosen]

### Alternative 2: [Name]
[Description and why not chosen]
```

### Example

```markdown
# ADR-001: Add ERP ExecutionProvider

## Status

Accepted

## Context

The ERP module needs to adopt the execution framework. We need to implement
an ExecutionProvider for ERP.

## Decision

Implement ErpExecutionProvider following the established pattern.

## Consequences

### Positive
- ERP module adopts framework
- Consistent execution model
- Dashboard coverage increases

### Negative
- Additional code to maintain
- More contract tests needed

### Risks
- ERP provider may not match expected patterns

## Alternatives Considered

### Alternative 1: Skip ERP
Not adopting ERP would leave gaps in platform coverage.

### Alternative 2: Custom implementation
Custom implementation would violate single source of truth principle.
```

---

## Migration Guide

### Template

```markdown
# Migration Guide: [Change]

## Overview

[Describe what changed and why]

## Before

```typescript
// Old code
```

## After

```typescript
// New code
```

## Steps

1. [Step 1]
2. [Step 2]
3. [Step 3]

## Breaking Changes

- [List breaking changes]

## Deprecations

- [List deprecations]

## Rollback

[How to rollback if needed]
```

---

## Compatibility Analysis

### Template

```markdown
# Compatibility Analysis: [Change]

## Backward Compatibility

| Change | Compatible | Action Required |
|--------|------------|-----------------|
| [Change 1] | Yes/No | [Action] |

## Consumer Impact

| Consumer | Impact | Migration Required |
|----------|--------|-------------------|
| CRM | None/Minor/Major | Yes/No |
| ERP | None/Minor/Major | Yes/No |

## Version Requirements

| Consumer Version | Compatible With |
|------------------|-----------------|
| 1.0.x | [New version]+ |

## Testing Requirements

- [ ] Unit tests updated
- [ ] Contract tests updated
- [ ] Integration tests updated
- [ ] E2E tests updated
```

---

## Risk Assessment

### Template

```markdown
# Risk Assessment: [Change]

## Risks Identified

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| [Risk 1] | Low/Medium/High | Low/Medium/High | [Mitigation] |

## Risk Matrix

| Probability \ Impact | Low | Medium | High |
|---------------------|-----|--------|------|
| High | Medium | High | Critical |
| Medium | Low | Medium | High |
| Low | Low | Low | Medium |

## Mitigation Strategies

### Risk 1: [Name]
- **Prevention:** [How to prevent]
- **Detection:** [How to detect]
- **Response:** [How to respond]

## Rollback Plan

1. [Step 1]
2. [Step 2]
3. [Step 3]
```

---

## Regression Tests

### Requirements

Every change MUST include:

| Test Type | Requirement |
|-----------|-------------|
| Unit tests | Cover new/changed code |
| Contract tests | Verify provider compliance |
| Integration tests | Verify component interaction |
| E2E tests | Verify user workflows |

### Test Template

```typescript
describe("[Change Name]", () => {
  it("should [expected behavior]", () => {
    // Arrange
    // Act
    // Assert
  });

  it("should not break [existing behavior]", () => {
    // Arrange
    // Act
    // Assert
  });
});
```

---

## Change Process

### Step 1: Proposal

1. Create ADR
2. Document decision rationale
3. Identify alternatives
4. Submit for review

### Step 2: Review

1. Architecture review
2. Security review
3. Performance review
4. Documentation review

### Step 3: Implementation

1. Implement changes
2. Add regression tests
3. Update documentation
4. Create migration guide

### Step 4: Testing

1. Run unit tests
2. Run contract tests
3. Run integration tests
4. Run E2E tests

### Step 5: Release

1. Update version
2. Generate release notes
3. Create git tag
4. Publish release

### Step 6: Communication

1. Announce change
2. Provide migration guide
3. Offer support
4. Monitor adoption

---

## Change Classification

### Minor Change

**Examples:**
- Bug fix
- Documentation update
- Internal refactoring

**Requirements:**
- Patch version bump
- Regression tests
- Updated documentation

### Major Change

**Examples:**
- New feature
- API addition
- Performance improvement

**Requirements:**
- Minor version bump
- ADR
- Migration guide
- Compatibility analysis
- Risk assessment
- Regression tests

### Breaking Change

**Examples:**
- API removal
- Signature change
- Type change

**Requirements:**
- Major version bump
- All of the above
- Deprecation period
- Rollback plan

---

## Change Log

| Date | Change | Version | ADR |
|------|--------|---------|-----|
| 2026-08-03 | Initial release | 1.0.0 | ADR-000 |

---

## Certification

✅ Change management process defined
✅ ADR template created
✅ Migration guide template created
✅ Compatibility analysis template created
✅ Risk assessment template created
✅ Regression test requirements defined

**CHANGE MANAGEMENT STATUS: ACTIVE**


---

# §10 — OPERATIONAL CHANGE CONTROL (v2.0.0 — OWNER RATIFIED, GOVERNANCE ONLY)

> **ADOPTION RECORD — READ FIRST:** The governance text was merged via [PR #1558](https://github.com/snadaiapp-png/SNAD/pull/1558) at `a740185f198dd8fbba02d13cf8baaab5648e222f`. An authenticated GitHub repository OWNER account explicitly recorded an **APPROVED** governance-only decision [in issue #1530](https://github.com/snadaiapp-png/SNAD/issues/1530#issuecomment-7370046638) on 2026-12-03. This reconciliation is proposed for protected review/merge and becomes authoritative in `main` only on that merge.
>
> **SCOPE LIMIT:** Approval adopts the governance mechanism, not operational `G1-CHG-101`, production access, backup/restore, migrations, deployment, payments, or any technical/environment approval. `G1-CHG-101 (PROPOSED)` remains unregistered and execution-blocked. `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.

## 10.1 Unified Change Register and unique identifiers

Every operational change (infrastructure, workflow, database, security, recovery)
MUST be registered in the **Change Register** (single table, §10.2) with a unique ID
before any non-reversible step is taken.

**Identifier scheme:** `<GATE>-CHG-<NNN>` — e.g. `G1-CHG-101`. The `<NNN>` segment is
allocated monotonically per gate from the register; a number is unique forever, and
superseded/cancelled numbers are never reused. Until a change is recorded in the
register by the register owner, its ID is **PROPOSED** and must be written as
`<ID> (PROPOSED)` in every artifact.

**Register columns:** `ID | Title | Risk level | Decision owner | Change PR | PR merge
SHA | Release/tag binding | Technical review | Environment approval | Owner decision
Ref | Status | Evidence refs`.

**Status vocabulary (exclusive):** `PROPOSED → UNDER_REVIEW → APPROVED → EXECUTING →
EXECUTED → CLOSED`, or `REJECTED / ROLLED_BACK / CANCELLED`. Any other state string is
invalid in the register.

## 10.2 Register (initial content)

| ID | Title | Risk | Decision owner | PR | Merge SHA | Release binding | Status | Evidence |
|----|-------|------|----------------|----|-----------|-----------------|--------|----------|
| G1-CHG-101 (PROPOSED) | Governance closure & recovery workflow implementation | L4-Critical (production-adjacent) | Repository/Change Owner (via issue #1530) | pending | pending | `main@5f774a03140412eb481019ba198939d2674a0b87` | PROPOSED — awaiting formal registration channel designated by owner | issue #1530; owner decision `101` |

No other entries were recorded in the initial proposal table. Existing entries are immutable historical evidence; subsequent transitions use the append-only operational register below.

### Authoritative operational change register — designation and pending transition (2026-12-03)

**Register location:** This section (`CHANGE-MANAGEMENT.md` §10.2) on protected `main` is the authoritative operational Change Register. The linked [issue #1530](https://github.com/snadaiapp-png/SNAD/issues/1530) is its append-only supporting Evidence Log and change-review case, not an alternative authoritative ID allocator.

**Accountable register custodian / Decision Owner:** repository owner account `snadaiapp-png` acting in the documented capacity of owner of decision 101. This proposed custodian designation is submitted for human protected-branch review in the registration PR; no tool-authored entry substitutes for a human-owner approval or reviewer attestation.

**Uniqueness check performed before submission:** repository code search found only references to the same proposed G1-CHG-101 recovery/governance work; repository issue search for the exact ID returned issue #1530 only. This is a bounded search, not an organization-wide or external-register uniqueness guarantee. The custodian must affirm no conflicting external/CAB allocation before the registration PR is merged.

**Registration effective condition:** the row below is a *proposed append-only transition*. It becomes the authoritative `UNDER_REVIEW` register entry **only after** protected review, custodian confirmation and merge of the registration PR. Do not construe branch content as a finalized register transition.

| ID | Title | Risk level | Decision owner | Register custodian | Change PR / implementation PRs | Prior merge SHA | Release binding | Technical review | Environment approval | Owner decision ref | Status | Evidence refs |
|----|-------|------------|----------------|--------------------|--------------------------------|-----------------|-----------------|------------------|----------------------|--------------------|--------|---------------|
| G1-CHG-101 | Production-derived backup & isolated full-scope restore — review request only | L4-Critical | owner decision 101 (`snadaiapp-png`) | `snadaiapp-png` (subject to PR ratification) | registration PR (this proposed change); #1558, #1559, #1561 | `7b95c2a0a77681bd0c28ed875112af8a79499590` | `main@7b95c2a0a77681bd0c28ed875112af8a79499590` (registration baseline; must refresh/lock at later execution approval), unreleased | PENDING — named reviewer decision not verified | PENDING — GitHub protected Production environment | [owner decision 101, conditional recovery scope](https://github.com/snadaiapp-png/SNAD/issues/1530); [governance policy approval](https://github.com/snadaiapp-png/SNAD/issues/1530#issuecomment-7370046638) | UNDER_REVIEW **only upon PR protected merge**; until then PROPOSED | [case #1530](https://github.com/snadaiapp-png/SNAD/issues/1530); [PMV PASS #47061995808](https://github.com/snadaiapp-png/SNAD/actions/runs/47061995808); [synthetic-only #46887330312](https://github.com/snadaiapp-png/SNAD/actions/runs/46887330312) |

**Unverified blocking facts:** current production Flyway head, backup source identity at execution time, isolated target approvals, encryption/key custody, scoped data controls, RPO/RTO acceptance criteria, maintenance window and signed technical/environment approvals. Review/registration `UNDER_REVIEW` is *not* `APPROVED`, `EXECUTING` or `G1 CERTIFIED`. No production backup or restore is authorized.

**Security state:** `G1=HOLD` · `PRODUCTION=NO-GO` · `PAYMENTS=OFF`.

## 10.3 Decision ownership per change

Every change names exactly one **Decision Owner** (a person or the documented owner
role, never a tool, agent, or automation account). The Decision Owner:

1. appoints the named Technical Reviewer for the change;
2. records the risk-level decision (§10.4);
3. is the only authority whose recorded decision moves a change from `UNDER_REVIEW`
   to `APPROVED`;
4. cannot delegate approval to an agent, workflow, or CI system; a recorded approval
   MUST be traceable to a human-issued artifact (owner decision reference, signed
   review comment, or environment-approval event) — never to an automated account.

## 10.4 Risk levels and required approvals

| Level | Definition (any one matches) | Required approvals (ALL of: T, E, O) | Examples |
|-------|------------------------------|--------------------------------------|----------|
| L1-Low | Docs, comments, no behavior change | T | README, report updates |
| L2-Medium | CI/workflow changes with no secrets/production surface | T + O-record | New CI checks, docs policy |
| L3-High | Changes touching credentials handling, environments, or data pipelines | T + E + O-record | New protected secret wiring, backup tooling |
| L4-Critical | Production backup/restore, recovery execution, schema/data-affecting runs | T + E (protected env reviewers) + O-record, plus CAB entry once in force | This change; any production restore |

Legend: **T** = independent technical review (qualified engineer, PR review approval);
**E** = GitHub Environment approval (protected-environment reviewers, `prevent_self_review`
respected, approvals issued ONLY through GitHub's environment UI by the reviewers'
own accounts); **O-record** = explicit Decision Owner approval recorded in the Evidence
Log (§15). The three authorities are **independent**: one person/account MUST NOT
occupy two of {T, E grantor, O} for the same change.

## 10.5 Separation of approval authorities (hard rules)

1. **Owner approval ≠ technical review.** An owner decision (e.g. decision `101`)
   authorizes process/preparation; it is never a technical correctness finding.
2. **Technical review ≠ environment approval.** A PR review approval never satisfies,
   replaces, or implies a protected-environment approval.
3. **GitHub Environment approval is UI-bound.** It exists only as recorded by GitHub
   (environment deployment approvals). Screenshots, quotes, or claims outside GitHub
   are NOT evidence of it.
4. **`prevent_self_review` is inviolable.** The actor requesting an environment
   deployment MUST NOT be one of its approvers; no substitute accounts, no shared
   accounts, no token-based approvals.
5. **No approval is inferred from silence.** Absence of a recorded decision is
   `PENDING`, never `APPROVED`.

## 10.6 Release, version and SHA binding

Every register entry MUST bind, at approval time: the change's PR number(s), the final
merge commit SHA (40-hex), the release or tag the change belongs to (or
`unreleased`), and the base SHA verified against the authoritative branch state at
submission time. A change whose recorded SHA no longer matches the merged state is
`STALE` and MUST be re-registered or re-approved before execution. Recovery/production
changes additionally bind the verified `expected_flyway` value at execution time.

## 10.7 Evidence Log

The Evidence Log is append-only; authenticated issue decisions (e.g., [#1530](https://github.com/snadaiapp-png/SNAD/issues/1530)) are permissible durable evidence. Each entry records: timestamp (UTC), change ID,
event type (`SUBMITTED | REVIEW_REQUESTED | REVIEW_APPROVED | REVIEW_REJECTED |
ENV_APPROVED | ENV_REJECTED | OWNER_APPROVED | OWNER_REJECTED | EXECUTED | ROLLED_BACK
| CLOSED`), actor (human account), artifact reference (PR comment URL, decision
number, run URL, environment event). Decisions of record are one of
`APPROVED / APPROVED_WITH_CONDITIONS / HOLD / REJECTED` — anything else is not a
decision. Rejections and holds MUST record their reason. Entries are never deleted;
corrections are appended with `CORRECTS:<entry-ref>`.

**Retention:** Evidence Log content lives in the repository (committed file or
linked issue with durable references); raw secrets, credentials, row data, or dump
files are NEVER evidence and MUST NOT be recorded.

## 10.8 Rollback conditions and change closure

**Mandatory rollback triggers (any one):**
1. Post-execution verification fails any parity/integrity gate (e.g. RLS, grants,
   ownership, flyway head mismatch);
2. An approval later found invalid (wrong authority, self-approval, unrecorded
   decision);
3. Unapproved scope discovered during execution (any action beyond the registered
   scope);
4. Data-integrity or security alarm during or after execution.

**Rollback procedure:** stop the executing pipeline (fail-closed tokens abort
automatically); restore the affected system to the pre-change state (for restore
rehearsals: target teardown per the target owner's retention policy); record
`ROLLED_BACK` with evidence; register a follow-up change for any retry.

**Closure criteria (ALL required):** executed scope == registered scope; all parity/
integrity evidence captured and attached; timing/RPO-RTO evidence attached (for
recovery changes); Evidence Log entries complete (submission → review → environment →
owner → execution → closure); Decision Owner records `CLOSED`. A change is never
closed by merge of its PR alone.

## 10.10 Proposed v2.1.0 simplification — ONE independent human approver (NOT YET EFFECTIVE)

**Proposal only; requires authenticated owner ratification and protected merge.** See [Single Independent Reviewer Approval v2.1.0](docs/governance/SANAD-SINGLE-INDEPENDENT-REVIEWER-APPROVAL-v2.1.0-PROPOSED.md).

On its effective date, the independent reviewer expressly delegated by the project owner is the **sole required internal human final approver** for G1 security, production and payments decisions. This **supersedes** the human-signature multiplicity in §10.3–§10.5: internal `T + E + O` becomes a single evidence-bound reviewer decision, and CAB becomes a uniquely identified audit/change record rather than a separate signature. The same reviewer may record the GitHub protected-environment approval event needed by the configured UI; the deployment **initiator must be a different identity**, preserving `prevent_self_review`. Technical tests, exact SHA, recovery, critical-risk safeguards, required external permissions and payment compliance are **not waived**.

**No authority change is immediate:** this proposal does not modify protected GitHub settings, CI workflows, payment controls, production release workflow or approvals already recorded. Ratification/merge and separate verified settings reconciliation are prerequisites. Until then §10.3–§10.5 and all current requirements remain in force, with `G1=HOLD`, `PRODUCTION=NO-GO`, `PAYMENTS=OFF`.

## 10.11 Proposed separate payment security and test lane (NOT YET EFFECTIVE)

**Amends the proposed v2.1.0 single-reviewer policy only.** Core G1 security and core production readiness are assessed separately from payment-provider activation. Payments require a distinct `PAY-CHG-NNN` decision record, independent payment-test CI run, payment evidence index and payment-only certificate. A core production GO **does not activate** payments; a payment-only test failure must keep `PAYMENTS=OFF` without automatically blocking demonstrably payment-disabled, otherwise-safe application deployment. Shared critical security/deployment dependencies remain blocking where impacted. A payment GO also requires a safe, running production substrate.

The same one designated independent reviewer may be responsible for both final human decisions, but each must explicitly state its result with evidence. No separate owner/CAB human sign-off is added to the proposed streamlined workflow. Technical/legal/provider checks continue; no test is waived or fabricated. No workflow or provider configuration is changed by this *proposed* policy amendment.

## 10.12 Sequenced G1 closure and independent payments stage (PROPOSED, NOT EFFECTIVE)

**Mandatory sequence for proposed v2.1.0 governance:** (1) clear G1 security findings and record actual G1 closure; (2) authorize and verify the core **non-payment** production release with payment capture disabled; (3) only **after** those outcomes, open a separate `PAY-CHG-NNN` and perform real independent payment security testing; (4) obtain a distinct reviewer payment decision and activate payments only if provider/legal/technical prerequisites are met.

The first G1/production review **must not grant payment authorization**. `G1=CLOSED`, `PRODUCTION=GO`, `PAYMENTS=OFF` is an acceptable planned interim state. Payment delays/failures do not block the already proven payment-disabled production release absent a shared critical defect. This is a proposal to future policy sequence, **not** execution authorization or evidence that G1 has closed.

## 10.9 Initial effect

The governance mechanism was owner-ratified via [decision #7370046638](https://github.com/snadaiapp-png/SNAD/issues/1530#issuecomment-7370046638), after the merged governance PR #1558. The present status reconciliation must complete protected review and merge before the repository documentation records it as active on `main`. The first operational change `G1-CHG-101 (PROPOSED)` remains PROPOSED until a Decision Owner designates an authoritative registration channel, verifies uniqueness and records the entry there. Only then may it advance to `UNDER_REVIEW`. Neither policy adoption nor registration authorizes production execution.

---

## Change Log (extended — v1.0.0 content preserved above)

| Date | Change | Version | ADR | Status |
|------|--------|---------|-----|--------|
| 2026-08-03 | Initial release | 1.0.0 | ADR-000 | ACTIVE |
| 2026-12-02 | §10–§10.9 governance text merged by PR #1558 | 2.0.0 | G1-CHG-101 (PROPOSED) | MERGED, PENDING OWNER DECISION | 
| 2026-12-03 | Owner-approved policy adoption #7370046638; status reconciliation by protected PR | 2.0.0 | G1-CHG-101 (PROPOSED) | ACTIVE UPON MERGE OF RECONCILIATION PR; NO EXECUTION APPROVAL |

**Certification note:** Governance adoption does not certify recovery, approve operational change registration or authorize production. Policy status becomes consistent on `main` only after this reconciliation is reviewed and merged.

**CHANGE MANAGEMENT STATUS: v2.0.0 OWNER-RATIFIED GOVERNANCE; ACTIVE ON MAIN UPON RECONCILIATION MERGE — G1-CHG-101 STILL PROPOSED**
