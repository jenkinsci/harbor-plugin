# Harbor Plugin Roadmap

This document tracks the evolution of the Jenkins Harbor Plugin. Completed milestone details have
been pruned to a summary table below; the full history lives in the git log, and the current
architecture/test documentation is in `docs/` (`ARCHITECTURE.md`, `TESTING.md`, `DEVELOPMENT.md`).

- **Status legend:** `[ ]` planned, `[~]` in progress, `[x]` done
- **Implementation status:** M1–M12 implemented on `master`; M13 console scan summary implemented
  pending merge. `mvn clean verify` green on JDK 21 with Spotless and SpotBugs clean.

## Completed milestones

| Milestone | Scope | Landed |
| --- | --- | --- |
| M1 | Webhook authentication (constant-time shared secret), payload hardening (size limit, validation, 4xx/413), wait timeout, v1.1 + legacy v1.0 MIME support, null-safe `SeverityPolicy`, config/UI defect fixes | `master` |
| M2 | Architecture refactor: `domain/` + `service/` layers, `ExecutableImage` parsing, immutable `ScanOutcome`/`ScanReport`, wire DTO cleanup | `master` |
| M3 | Configurable acceptable severity threshold with precedence step > server > global (default `High`) | `master` |
| M4 | Structured scan report: `HarborScanReportAction` (`@ExportedBean`), JSON export, SARIF 2.1.0, bounded findings (200, `findingsTruncated`) | `master` |
| M5 | Harbor compatibility matrix in README; E2E matrix over `v2.13.6`/`v2.14.6`/`v2.15.5`/`v2.16.0`; contract fixtures | `master` |
| M6 | README/docs/contributor documentation in Jenkins community style | `master` |
| M7 | Polling fallback (`pollInterval`), bounded retry/backoff for 429/5xx, explicit `imageDigest` parameter, restart safety tests (#50) | `master` |
| M8 | Strict webhook authentication ("Require webhook secret"), bounded/digested event cache, listener lifecycle leak fixes, rate limiting (#51) | `master` |
| M9 | Response size bounds (10 MiB), SARIF schema validation in tests (#52) | `master` |
| M10 | Execution class reduced to orchestration, JDK 21+ Enforcer rule, scheduled E2E, CI badge (#53) | `master` |
| M11 | Java 21+ platform baseline: Jenkins 2.580.3 (BOM `7583.vcc321db_c34c1`), CI matrix JDK 21+25, E2E base image `lts-jdk21` | `master` (one item pending, below) |
| M12 | Enterprise governance: `ExtendHarborConfiguration` permission, bounded configuration change history, JCasC support (#61) | `master` |
| M13 | Console scan summary block and human-readable threshold-failure message (`ScanSummaryFormatter`) | pending merge (#62) |

## Active work

### M11 residual

- [ ] Verify the weekly E2E matrix run against the new baseline (Jenkins 2.580.3) and refresh the
      README compatibility matrix from that evidence.

### M12 residual

- [ ] Optional: export webhook diagnostics counters (accepted/rejected-by-reason/dispatched) via
      the plugin's metrics surface if a low-overhead path exists; otherwise keep the FINE logging.
      (Deferred: no low-overhead metrics surface exists; diagnostics stay in the build log.)

## Next-phase open questions

- **Webhook strict mode default:** keep warning-only for upgrades and require an explicit opt-in,
  or flip new installations to fail-closed while preserving an override for existing configs?
  Recommended: explicit global switch, default warning-only until the next major release, with a
  clear configuration warning.
- **Checks API dependency:** adopt optional `checks-api` integration or keep SARIF/JSON as the
  only contract? Confirm with maintainers before adding an optional plugin dependency.
- **Target Jenkins baseline:** confirm the next supported LTS and whether Java 21 runtime testing
  is in scope for the next release.

## Non-goals (for now)

- Replacing Harbor's own vulnerability database/scanner management or duplicating Trivy logic.
- Supporting Harbor 1.x or non-v2 Harbor APIs.
- A full security policy engine beyond a severity threshold (e.g. per-CVE allowlists) unless a
  concrete user request justifies it.
- Rewriting the plugin as a multi-module Maven build; the current single-module layout is
  sufficient for this size.

## Implementation notes

- **Policy:** effective threshold precedence is step > server > global (default `High`).
  `None` passes, `Unknown` fails safe, `Negligible` is ranked explicitly below `Low`.
- **Webhook:** shared-secret verification uses a configured `StringCredentials`; Harbor sends
  the target `auth_header` value verbatim as `Authorization` (recommended `Bearer <secret>`). The
  endpoint also accepts `X-Harbor-Webhook-Token`.
- **DTO boundaries:** `action/model/Repository` (webhook payload) and `client/models/Repository`
  (REST API) remain distinct because their wire shapes differ; domain types are Jackson-free.
- **Orchestration:** pure logic lives in `service/` and `domain/`;
  `WaitForHarborWebhookExecution` keeps CPS pause/resume, timeout scheduling, webhook listener
  lifecycle, and report recording.
- **Report contract:** the stable downstream contract is the `@ExportedBean` build action plus
  JSON and SARIF 2.1.0 endpoints. Findings are bounded to 200 per report with `findingsTruncated`;
  full vulnerability data remains in Harbor, linked from the report.
- **Configuration governance (M12):** the global configuration is `@Symbol("harbor")` for JCasC
  and keeps a bounded in-memory audit trail of changes; `ExtendHarborConfiguration` (implied by
  `Jenkins.ADMINISTER`) guards the configure action and server form-fill endpoints.
- **Console feedback (M13):** `ScanSummaryFormatter` renders the severity-count summary block and
  the threshold-failure abort message from the persisted `ScanReport`, so the console alone
  explains the outcome.

## Contribution process

- Open/link an issue for roadmap items and use PR titles suitable for release notes (e.g.
  `fix(webhook): validate configured webhook secret`).
- Keep changes scoped to one milestone item where possible; include Maven verification commands
  (`mvn clean verify`, `mvn spotless:check`) in the PR description.
- Never commit or push automatically; maintainers review and commit manually.
