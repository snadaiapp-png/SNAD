# CHANGE MANAGEMENT — SANAD Execution Framework

**Status:** ACTIVE (v1.0.0) — see §10+ for the PROPOSED v2.0.0 operational extension (NOT yet in force)
**Version:** 1.0.0 (in force) / 2.0.0-PROPOSED (pending owner approval via PR review)
**Date:** 2026-08-03 (v1.0.0) / 2026-12-02 (proposed extension)
**Proposed by:** `G1-CHG-101` — linked to issue #1530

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

# §10 — OPERATIONAL CHANGE CONTROL (v2.0.0 — PROPOSED, NOT YET IN FORCE)

> **ADOPTION BANNER — READ FIRST:** This section is a **proposal** submitted for review.
> It is NOT approved, NOT adopted, and does NOT take effect merely by being merged.
> It takes effect ONLY when (a) the authorized change owner grants explicit approval
> recorded in the Evidence Log (§15), and (b) the approving PR is merged through the
> repository's normal protected review path. Until both occur, no change may claim
> CAB status, and `G1-CHG-101` remains a PROPOSED number. Owner decision `101`
> authorizes PREPARING this mechanism; it is not an approval of it, and not an
> approval of any production change.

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

No other entries. The register MUST NOT be edited retroactively; corrections are new
rows referencing the corrected ID version.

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

The Evidence Log is append-only. Each entry records: timestamp (UTC), change ID,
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

## 10.9 Initial effect

Once approved and merged, this section governs operational changes from the merge SHA
forward. The first register entry remains `G1-CHG-101 (PROPOSED)` until the Decision
Owner designates the formal registration channel and the entry is recorded there —
only then does its status move to `UNDER_REVIEW`.

---

## Change Log (extended — v1.0.0 content preserved above)

| Date | Change | Version | ADR | Status |
|------|--------|---------|-----|--------|
| 2026-08-03 | Initial release | 1.0.0 | ADR-000 | ACTIVE |
| 2026-12-02 | §10–§10.9 operational change control (unified register, decision ownership, risk-based approvals, authority separation, SHA binding, evidence log, rollback/closure) — PROPOSED | 2.0.0-PROPOSED | G1-CHG-101 (PROPOSED) | **NOT IN FORCE — pending owner approval + protected merge** |

**Certification note:** §10 certification checks are satisfied only AFTER adoption. Until then the operative change-management status of the repository remains v1.0.0 with NO CAB mechanism.

**CHANGE MANAGEMENT STATUS: ACTIVE (v1.0.0) + v2.0.0 PROPOSED**
