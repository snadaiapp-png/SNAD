# G1-CHG-101 — candidate protected ephemeral rehearsal (NOT APPROVED)

This change implements an alternate same-job native PostgreSQL 17 target, not a durable backup, release, G1 closure, or authorization to use production data. The existing external-target workflow and its independently approved system-ID check remain separate.

## Independent approval package — BLOCKED until humans complete it

- Data controller, DBA, CAB and independent technical reviewer must approve the precise source endpoint, read-only role, physical source identifier, CA certificate, application schema scope and retained/excluded data; record named decisions and the approved evidence in #1530, #1528 and #1563. A policy signature cannot substitute for these decisions.
- Review custody and data residency of the GitHub-hosted runner, source dump content including executable database definitions, process/host isolation, local services and Unix sockets, provider/kernel privileges, crash/cancellation disposal, memory/COW/WAL/temporary-file bounds, and redacted evidence retention. The UID/iptables isolation is defense in depth, not a complete sandbox or secure erase proof.
- Independently verify the Production environment has required reviewers, restricted main branch, no self-approval or bypass, correct secret/variable scope, and trustworthy separation of operator and signer. The verifier public key and its SHA-256 fingerprint must be provisioned out of band by authorized administrators after independently authenticating the reviewer. Never create approval keys inside the production job. The test-only ephemeral signer is not an approver.
- Approve the exact merged main SHA with successful post-merge evidence. An authorized operator may initiate a manual run only after its governance and runner policy have been approved. The independent signer must bind the authorization to that specific run ID and attempt, before the protected job proceeds. No reusable standing authorization, no reuse on retry or another SHA. Verify that the approved run can obtain its signed decision under the actual environment-review mechanism; do not bypass the review to solve an operational deadlock.
- Use a dedicated read-only credential rather than the application's normal production credential. The candidate enforces certificate-authenticated TLS, read-only sessions, exact source identity and privilege checks on selected schemas, but these checks alone do not prove least privilege over every function/database object. Explicitly review and provision needed catalog and RLS-bypass read permissions without granting production writes.
- Do not dispatch with production data until the review, controls and source credential have been verified. Do not treat the synthetic/preflight CI as a protected-run authorization.

## Signed policy contract

The protected workflow consumes these values from independently managed Production environment configuration:
- Secrets: G1_RECOVERY_POLICY_B64 (exact UTF-8 signed JSON), G1_RECOVERY_POLICY_SIGNATURE_B64, G1_RECOVERY_SIGNER_PUBLIC_KEY_B64 (PEM), G1_RECOVERY_READONLY_DATABASE_URL, G1_RECOVERY_SOURCE_CA_PEM_B64.
- Variable: G1_RECOVERY_SIGNER_KEY_SHA256 (lowercase hexadecimal SHA-256 of the exact public PEM bytes, authenticated separately).
- Input: change_ticket = G1-CHG-101.

The exact JSON fields and signed semantics are specified by g1_recovery_policy.py and demonstrated by test_g1_recovery_policy.py. The latter contains fixtures only, not an approval template with live values. The verifier requires an OpenSSL SHA-256-verifiable signature, exact repository/workflow/main SHA/run ID/attempt, a UTC authorization window no longer than four hours, a decision reference, exact source endpoint and system ID and CA digest, allowed application schemas/extensions and Flyway version, explicit bounded capacity/archive/elapsed-time criteria, and explicit limited-rehearsal limitations. The signer must use their separately controlled private key; the private key must never be uploaded or stored on GitHub Actions.

## Hosted runner swap preparation

The isolation contract on run 47953495884 (job 147097407946) failed before target creation: one active swap entry, 15285412 KiB available memory versus 2621440 KiB required. The replacement preparation step runs only on a disposable GitHub-hosted Linux job, before binding source credentials. It checks available memory including used swap, disables active swap with a bounded command, then verifies zero swap entries and zero SwapTotal. It rejects self-hosted runners and leaves the existing no-swap fail-closed checks in the provisioner and runtime recheck intact. No fstab modification or swap reactivation is performed; the disposable VM is discarded. This is not an attestation of provider-level memory custody or physical erasure. Independent review of this runner policy remains required.

## Evidence and remaining work

Only a small whitelisted metadata report is emitted after verified normal teardown. The target uses an independent OS account, no-new-privileges, private directories on no-swap tmpfs, SCRAM loopback, and target-UID outbound filtering. A new CI gate checks the signed policy and actual isolation preflight without secrets. This does not prove cloud-provider custody, physical secure erasure, abrupt termination cleanup, or integrity of actual customer records. A bounded RAM budget is not proof of production capacity. No source data, DSN or raw DB log should be uploaded.

The engine still uses estimated row-count parity and separate source catalog reads; transaction-consistent snapshot-based integrity checks and a meaningful RPO proof remain necessary before claiming complete production recovery, and durable backup/key ownership and production migrations/live RLS tests are separate gates. The limited elapsed time excludes some orchestration and teardown; it is not final RTO certification. A successful limited rehearsal is not permission to migrate or release.

G1=HOLD; PRODUCTION=NO-GO; PAYMENTS=OFF; SECURITY_CERTIFICATE=NOT_ISSUED.
