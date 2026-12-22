# Harbor Plugin Roadmap

This document records the architecture review and the planned evolution of the Jenkins Harbor
Plugin. It is a living document: milestone status is updated as work lands, and links to tracking
issues/PRs should be added when they are created.

- **Baseline reviewed:** `master` (Jenkins baseline 2.479.x, Java 17, Harbor API v2.0)
- **Status legend:** `[ ]` planned, `[~]` in progress, `[x]` done
- **Implementation status:** all milestones M1–M12 implemented (M7–M10 landed via
  #50/#51/#52/#53; M11 Java 21 baseline via #54/#55; scan-overview diagnostics via #59;
  global/server waiting-policy settings via #60)
- **Next phase:** M12 enterprise governance landed (permission `ExtendHarborConfiguration`,
  bounded configuration change history, JCasC round-trip support); `mvn clean verify` green on
  JDK 21 with 153 tests, Spotless and SpotBugs clean; M7–M11
  recorded in [Next phase milestones](#next-phase-milestones-m7m10)

## Review of M1–M6 (2026-12-22)

All checkbox items in M1–M6 are present in the code and covered by the automated suite; the
acceptance criteria are met except for the consciously documented deviations below. The phase is
considered complete. The review identified the following residual findings that drive the next
phase:

| ID | Area | Severity | Finding | Target | Status |
| --- | --- | --- | --- | --- | --- |
| R-01 | Waiting/resilience | High | While paused the step only reacts to webhooks (or a resume); a lost or misconfigured webhook is not detected until the overall `timeout` expires. There is no polling fallback even though Harbor scan status can be re-queried. | M7 | Resolved (#50) |
| R-02 | Retry behavior | Medium | A single transient Harbor API/network failure during `checkScanStatus()` records an `ERROR` report and aborts immediately. There is no bounded retry/backoff for 429/5xx/timeouts and no re-check of the remaining deadline. | M7 | Resolved (#50) |
| R-03 | CPS restart safety | Medium | No test exercises a paused execution across a Jenkins controller restart (`RestartableJenkinsRule`); `onResume()` reconstruction of timeout/listener/state is untested, and `onResume()` still registers a listener even when the execution is already `completed`. | M7/M8 | Resolved (#50, #51) |
| R-04 | Transport bounds | Medium | `HarborClientImpl.httpGet()` reads the full response body into memory without a byte cap. The vulnerability additions endpoint fetches the complete report in one request with no pagination/size limit; only the stored findings are truncated to 200. | M9 | Resolved (#52) |
| R-05 | Webhook policy | Medium | Backward-compatible default still accepts unauthenticated webhooks when no secret is configured (warning only) with no explicit fail-closed option. The endpoint has no abuse/rate controls, and delivered events stay in the digest-keyed cache for up to 2 hours. | M8 | Resolved (#51) |
| R-06 | Orchestration size | Low | `WaitForHarborWebhookExecution` is 609 lines versus the ~150-line target. It still contains webhook validation/aggregation (`severityRank`), report construction, credential lookup, and lifecycle helpers, with limited direct unit tests for aggregation. | M10 | Resolved (#53) |
| R-07 | Platform/CI | Low | Jenkins baseline is 2.479.3 (Java 17); there is no Java 21 test coverage, the JDK 17 requirement is not enforced (Maven on JDK 11 fails with "Unknown packaging: hpi"), and the E2E workflow is manual-only with no scheduled regression run. README uses text tables instead of screenshots and has no CI build badge (documented deviation). | M10 | Resolved (#53) |
| R-08 | Ecosystem | Low | Optional Checks API (`checks-api`) and Warnings NG/analysis-model integration remain deferred follow-ups; SARIF output is asserted structurally but not validated against an external SARIF 2.1.0 schema/validator. | M9 | Resolved (#52; Checks API/Warnings NG documented as non-goals) |

Documented deviations accepted in M1–M6:

- M2 execution class is larger than the rough 150-line target but holds no transport/policy
  implementation (see implementation notes); R-06 tracks finishing the extraction.
- M6 README replaced screenshots with text tables and omitted a separate build badge
  (commit `8bf410a`); R-07 tracks aligning README with CI evidence.
- M4 additions pagination/response-size bounds were not implemented; R-04 tracks this as a
  correctness/resource-safety gap rather than a functional blocker.
- Webhook authentication defaults to warning-only when no secret is configured for backward
  compatibility; R-05 tracks an explicit fail-closed policy.

## Goals

1. Make the plugin safe to expose to untrusted network traffic and reliable in long-running
   pipelines.
2. Make the Harbor compatibility surface explicit, testable, and documented.
3. Separate Pipeline orchestration, Harbor transport, domain logic, and Jenkins UI/reporting so
   that each layer can be tested independently.
4. Let Jenkins administrators and pipeline authors define the acceptable security level in one
   place, with a clear precedence order.
5. Publish a structured vulnerability report that other Jenkins plugins and external tools can
   consume.
6. Provide user, architecture, testing, and contributor documentation that matches Jenkins
   community conventions.

## Current state review

### What works well

- The plugin follows the core Jenkins plugin model: `@DataBoundConstructor`/`@DataBoundSetter`
  on the step, a `StepDescriptor` with `getRequiredContext()`, Jelly forms and help files, and
  credentials resolved through Jenkins Credentials.
- The test pyramid is already split sensibly: plain JUnit tests for pure model/parsing logic,
  `MockWebServer` for the Harbor HTTP client, `JenkinsRule` pipelines for step behavior, and a
  manual Docker-based E2E workflow against a real Harbor (`v2.15.5`) with Trivy.
- The Maven build uses the Jenkins plugin parent POM, BOM-managed dependencies, Spotless, and
  the standard CD workflow.
- The build badge action already links a build back to the Harbor artifact page.

### Findings and technical debt

The table below drives the milestones. Severity reflects user impact and security risk.

| ID | Area | Severity | Finding | Evidence / target |
| --- | --- | --- | --- | --- | --- |
| F-01 | Webhook security | Critical | Webhook authentication is not implemented. `validateWebhook()` always returns `true`, the endpoint is an `UnprotectedRootAction` with a CSRF crumb exclusion, and `webhookSecretId` is exposed in the UI but unused. Anyone who can reach `/harbor-webhook/` can forge `SCANNING_COMPLETED` events and change build outcomes. | `WaitForHarborWebhookExecution#validateWebhook`, `HarborWebHookAction`, `HarborServer#webhookSecretId` — M1 |
| F-02 | Webhook robustness | High | `new HarborWebhookEvent(payload)` indexes `resources[0]` and dereferences `repository`, `resource`, and `scan_overview` without validation. A malformed payload throws an uncaught runtime exception, and `doIndex()` reads the request body without a size limit and logs the complete raw payload at `FINE`. `rsp.setStatus(200)` also runs after `sendError()` in the error path. | `HarborWebhookEvent`, `HarborWebHookAction#doIndex` — M1 |
| F-03 | Scan completion / timeout | High | The step checks Harbor once and otherwise pauses indefinitely waiting for a webhook. If image scanning is disabled, the webhook is misconfigured, or the event is lost, the pipeline hangs with no timeout. There is no documented polling fallback despite the README describing "poll or consume a webhook". | `WaitForHarborWebhookExecution#start`, `checkScanCompleted()` — M1 |
| F-04 | Harbor compatibility | High | The client sends both v1.1 and legacy v1.0 vulnerability report MIME types in `Accept`, but only reads the v1.1 key from `scan_overview`. Older Harbor instances that return the legacy key will produce a `NullPointerException` or fail to recognize the scan. A lookup can also NPE when the map is non-empty but does not contain the v1.1 key. | `HarborClientImpl#getXAcceptVulnerabilities`, `WaitForHarborWebhookExecution#checkScanCompleted` — M1 |
| F-05 | Threshold logic | High | `handleSeverity()` relies on enum declaration order and `List.subList(indexOf(severity), ...)`. A missing/null step `severity` throws `IndexOutOfBoundsException`; `Unknown`/`None` semantics are implicit and untested; the UI blacklists values that still exist in the enum. The `help-severity.html` resource exists for a field that is not implemented on `HarborServer`. | `WaitForHarborWebhookExecution#handleSeverity`, `WaitForHarborWebhookStep.DescriptorImpl#doFillSeverityItems` — M1/M3 |
| F-06 | Listener / CPS lifecycle | High | `checkScanCompleted()` registers the execution as a webhook listener on every call; `onResume()` registers it and then calls `checkScanCompleted()` again, allowing duplicate listener entries and duplicate `onSuccess`/`onFailure` calls. Webhook callbacks can throw into the servlet thread when scan status is still pending, and multiple resources invoke `checkScanStatus()` multiple times on the same `StepContext`. | `WaitForHarborWebhookExecution#onResume`, `checkScanCompleted`, `validateWebhookAndCheckSeverityIfValid`, `HarborWebHookAction` — M1 |
| F-07 | Image resolution | Medium | Image name/digest extraction depends on Docker BuildKit console regexes limited to the last 1000 log lines. `docker inspect` output parsing uses `substring(1, len - 1)`, splits on spaces, and `split(":")[0]`, which breaks for registries with ports (`registry:8443/...`), digest references, and changed Docker output formats. | `WaitForHarborWebhookExecution#processStepParameters`, `getDigestByFullImageName` — M1/M2 |
| F-08 | HTTP client | Medium | `httpGet()` does not close `Response` with `try-with-resources`; `HttpLoggingInterceptor.Level.BODY` (even when opt-in) logs full request/response bodies through OkHttp's default logger; `setRetryOnConnectionFailure$okhttp(true)` is an internal-looking OkHttp method; `skipTlsVerify` uses the internal `hudson.cli.NoCheckTrustManager` and a lambda hostname verifier; the interface contains dead/stub methods (`getVulnerabilitiesAddition` returns `null`). | `HarborClientImpl`, `HarborInterceptor` — M1/M2 |
| F-09 | Data model boundaries | Medium | Wire DTOs (with Jackson annotations and many unused generated fields) are mixed with domain concepts; `Repository` exists in both `action.model` and `client.models`; models have null/typing issues (`HashMap<String, Objects>`, `get_package()`, uppercase fields, `@JsonIgnore` on a setter in `NativeReportSummary`). There is no immutable scan-result/report domain model. | `action/model/*`, `client/models/*` — M2/M4 |
| F-10 | Architecture / testability | Medium | `WaitForHarborWebhookExecution` is a ~320-line god class that performs console parsing, shelling out to `docker`, constructing the HTTP client, HTTP calls, severity policy, webhook validation, pause/resume, and build result handling. Most of this logic can only be tested through a full Jenkins pipeline. | `WaitForHarborWebhookExecution` — M2 |
| F-11 | Configuration / UI | Medium | `HarborPluginGlobalConfiguration.getServers()` can return `null`, causing an NPE in `getHarborServerByName()` and `doFillServerItems()`; server names are not validated for duplicates/emptiness; `doFillServerItems()` lacks permission and empty-list handling. The step resource directory is `WaitForHarborWebHookStep` while the class is `WaitForHarborWebhookStep` (case differs), risking missing config/help resources on case-sensitive filesystems. `config.jelly` comments out `fullImageName`, two help files are empty, and the step help example includes a parameter that is hidden from the form. | `configuration/*`, `steps/WaitForHarborWebhookStep.java`, `src/main/resources/.../WaitForHarborWebHookStep/` — M1 |
| F-12 | Reporting | Medium | The only build action is a badge link to Harbor (`HarborBuildBadgeAction`). There is no structured, persisted scan report, no vulnerability summary/details in Jenkins, no JSON API, and nothing that downstream plugins (e.g. Warnings NG/analysis-model, Checks API, SARIF consumers) can consume. The URL is also hard-coded to `https://` and ignores Harbor base path/HTTP. | `action/HarborBuildBadgeAction`, `WaitForHarborWebhookExecution#processStepParameters` — M4 |
| F-13 | Compatibility documentation | Medium | README states "Jenkins 2.x or later" (actual baseline is 2.479.3), does not list tested Harbor versions, scanner, API/MIME types, or webhook behavior differences. Only Harbor v2.15.5 is exercised by the manual E2E workflow, and only the failure path is asserted. | `README.md`, `.github/workflows/e2e.yaml` — M5/M6 |
| F-14 | Developer docs | Low | README is thin and not in the standard Jenkins plugin layout; `CONTRIBUTING.md` is still the generic Jenkins template; there is no architecture, testing, or development guide in `docs/`; `AGENTS.md` says baseline `2.479.1` while `pom.xml` sets `2.479.3`. | `README.md`, `CONTRIBUTING.md`, `AGENTS.md` — M6 |

## Target architecture

Keep the public Jenkins-facing API (the `waitForHarborWebHook` step name, its Groovy arguments,
global server configuration persistence, and build action classes) backward compatible, while
making the internal layers explicit:

```
steps/          Pipeline boundary only: WaitForHarborWebhookStep + thin
                WaitForHarborWebhookExecution (CPS orchestration, pause/resume)
  -> service/   ImageResolver, HarborScanService, SeverityPolicy,
                WebhookRegistry, ScanReportRecorder
       -> domain/  ExecutableImage, ScanOutcome, VulnerabilitySummary,
                   ScanReport (immutable, serializable, no Jackson annotations)
       -> client/  Harbor REST transport + wire DTOs (isolated, MockWebServer-tested)
configuration/  HarborPluginGlobalConfiguration, HarborServer (validation, defaults)
action/         HarborWebHookAction (endpoint + dispatch), HarborBuildBadgeAction,
                HarborScanReportAction (JSON API + UI page)
webhook/        Webhook payload wire models + validation/secret verification
util/           JSON parsing, constants
```

Design rules for the refactor:

- `WaitForHarborWebhookExecution` should only coordinate: resolve the image, ask the scan service
  for a result, wait for an event or timeout, evaluate the policy, record the report, and
  complete the `StepContext`. It must remain serializable and must not hold `HarborClient`,
  `OkHttpClient`, credentials, or other non-serializable runtime objects in CPS fields.
- Extract pure logic (`SeverityPolicy`, image reference parsing, scan outcome evaluation, report
  construction) into plain Java classes with no Jenkins dependencies so they are unit-testable.
- Keep Harbor HTTP wire DTOs in `client.models` (or `client.dto`) and map them to the domain
  model. Do not leak Jackson annotations into pipeline or persisted report state.
- Keep one responsibility per Jenkins action: webhook endpoint vs. badge vs. scan report.
- Persist only XStream-safe data in build actions. Do not rename serialized classes/fields
  without an alias or migration path.

## Milestones

Milestones are ordered by dependency and risk. Milestone 6 quick wins (README/help fixes) can
land in parallel with M1.

### M1 — Security and correctness stabilization (P0)

Goal: eliminate known security and hang/crash risks before adding features.

- [x] Implement webhook authentication using the configured `webhookSecretId` credential
      (shared secret / Harbor HTTP webhook auth header or equivalent), compare in constant time,
      never log the secret. Make verification behavior explicit and backward-compatible for
      existing installations, and document the exact Harbor webhook target configuration.
- [x] Harden `HarborWebHookAction`: cap request body size, validate required payload fields
      before creating events, reject malformed payloads with `400`, return a consistent status
      code, never log raw payloads outside opt-in debug logging (and redact sensitive fields),
      and execute listeners safely (catch per-listener failures without breaking the endpoint).
- [x] Fix listener lifecycle: register exactly once, remove on completion/abort, and make
      pause/resume idempotent. Aggregate multi-resource webhook events into one decision before
      completing the `StepContext`.
- [x] Add a configurable wait timeout (e.g., step `timeout` or server default) with a clear
      failure message; document and test the no-scanning / lost-webhook cases.
- [x] Support both Harbor vulnerability report MIME types (v1.1 and legacy v1.0) with a
      deterministic fallback and non-empty/null-safe lookup.
- [x] Replace ordinal threshold slicing with an explicit, null-safe `SeverityPolicy`; define
      `None`/`Unknown`/`Negligible` behavior and cover it with table-driven tests.
- [x] Close HTTP responses with try-with-resources, replace the internal OkHttp retry call, avoid
      body-level HTTP logging by default, and remove/implement dead client methods.
- [x] Fix configuration/UI defects: null-safe server lookup, duplicate/empty name validation,
      permission checks for form items, correct resource directory casing, fill empty help files,
      and keep `fullImageName` UI/help/snippet behavior consistent.
- [x] Add regression tests for forged webhook rejection, malformed payload handling, timeout,
      multi-resource events, listener de-duplication, and legacy MIME fallback.

Acceptance criteria: an unauthenticated forged webhook cannot change a build result; malformed
input never yields a 500; a missing scan/webhook times out with a user-visible failure; all new
paths are covered by unit/MockWebServer/JenkinsRule tests.

### M2 — Architecture refactor and domain model (P0/P1)

Goal: make the plugin modular and testable without a full pipeline.

- [x] Split `WaitForHarborWebhookExecution` into the layers described in Target architecture.
- [x] Introduce `ExecutableImage` parsing that handles registry ports, digest references,
      nested repository paths, and multiple digest sources; improve `docker inspect` parsing
      and console/pattern extraction, with unit tests for each format.
- [x] Introduce `SeverityPolicy` as a pure domain service and route both API and webhook results
      through it.
- [x] Introduce an immutable `ScanOutcome` / `ScanReport` domain model; map Harbor API and
      webhook DTOs into it at the boundary.
- [x] Clean up `client/models` and `action/model`: remove unused generated fields or isolate them,
      fix typing/naming issues, remove duplicate `Repository`, and make payload parsing null-safe.
- [x] Preserve backward compatibility of serialized global config and pipeline arguments; add
      migration tests if any persisted class changes.
- [x] Remove or deprecate dead code (`getVulnerabilitiesAddition` stub, unused badge fields,
      unused helper classes) with a clear public API decision.

Acceptance criteria: the execution class is under ~150 lines of orchestration; core policies and
parsing are covered by plain JUnit tests; the existing test suite and E2E behavior remain green.

### M3 — Configurable security policy in global settings (P1)

Goal: let administrators define the acceptable security level once, with clear overrides.

- [x] Add a global Harbor setting for the default acceptable severity threshold (e.g., global
      configuration field with options Critical/High/Medium/Low and documented defaults), and
      optionally a per-server override on `HarborServer` (reuse/replace the orphaned
      `help-severity.html`).
- [x] Define precedence: pipeline step `severity` > server default > global default. Existing
      pipelines that pass `severity` must behave exactly as before.
- [x] Add validation and form help; make the step `severity` optional when a default exists, and
      expose the effective threshold in the log and in the scan report.
- [x] Decide and test the policy for `Unknown`/`None`/`Negligible` and unfixed vulnerabilities;
      make `abortPipeline` behavior (fail vs. continue) explicit and consistent.
- [x] Add tests for precedence, empty configuration, invalid values, and serialized config
      backward compatibility.

Acceptance criteria: an administrator can set the acceptable level in Jenkins global
configuration; a pipeline without an explicit severity uses it; the effective policy is visible
in the build log and report.

### M4 — Structured scan report and ecosystem integration (P1)

Goal: make scan results first-class Jenkins data that other plugins and tools can consume.

- [x] Add a persisted `HarborScanReportAction` (XStream-safe, `@ExportedBean`) attached to the
      build for every terminal scan outcome (pass, threshold failure, scan error). It should
      include: server, image reference + digest, scanner name/version, scan status/report ID,
      timestamps/duration, overall severity, vulnerability counts by severity, fixable count,
      policy threshold/source, pass/fail decision, Harbor artifact URL, and (bounded) findings.
- [x] Expose the report through Jenkins' standard remote API (`.../api/json`) and a build page
      UI (`index.jelly`) with severity summary and links to Harbor; keep the existing badge
      action linking to the report/Harbor.
- [x] Implement retrieval of vulnerability details via the Harbor additions endpoint (complete
      or replace the current stub) with size limits, pagination, and graceful degradation when
      details are unavailable; never store credentials or raw API bodies in the report.
- [x] Publish optional machine-readable artifacts for downstream tools, following community
      conventions: SARIF 2.1.0 (for GitHub code scanning/DefectDojo/etc.) and a stable JSON
      document. Evaluate optional Checks API integration (`checks-api`) for SCM check runs and
      Warnings NG/analysis-model compatibility as a follow-up rather than a hard dependency.
- [x] Add JenkinsRule tests asserting report presence/content/JSON export on success and failure,
      plus unit tests for report serialization and mapping.

Acceptance criteria: after a pipeline completes, another plugin or external tool can read the
report from the build action/API or a generated SARIF/JSON artifact without parsing console
logs; the report contains no secrets.

### M5 — Harbor compatibility matrix and automated compatibility tests (P1)

Goal: replace implicit assumptions with a tested, published compatibility list.

- [x] Add a README compatibility matrix with columns: Harbor version, Harbor API, scan report
      MIME type, scanner, Jenkins plugin version, tested status (tested/expected/unsupported),
      and notes. Start with the currently verified `v2.15.5` row and explicitly mark untested
      rows instead of claiming support.
- [x] Turn the manual E2E workflow into a matrix over supported Harbor minor versions (planned
      candidates: `v2.13.x`, `v2.14.x`, `v2.15.x`, plus the latest stable 2.x at verification
      time; keep pinned patch versions in the table). Keep it manual/scheduled if runtime is
      heavy, and document how to run it locally.
- [x] Extend E2E coverage to the success path (below-threshold scan), the threshold failure path,
      webhook delivery, and the generated scan report/artifact assertion.
- [x] Add versioned JSON fixtures for Harbor API and webhook payloads (including legacy v1
      scan report MIME) and test them as contract tests.
- [x] Document unsupported versions (Harbor 1.x) and API assumptions (`/api/v2.0`, `with_scan_overview`,
      `X-Accept-Vulnerabilities`).

Acceptance criteria: the README table matches CI evidence; a new Harbor version can be added by
adding a matrix row and fixture without changing production code.

### M6 — Documentation and contributor experience (P2)

Goal: make the plugin easy to adopt and contribute to using Jenkins community conventions.

- [x] Rewrite `README.md` in standard Jenkins plugin style: badges (plugin portal, build,
      license), overview, features, requirements, compatibility matrix, installation, global
      configuration with screenshots, pipeline step reference table (all parameters, defaults,
      credentials, examples), webhook setup, security notes (`skipTlsVerify`, webhook secret
      status), report consumption, troubleshooting, contributing, license.
- [x] Add `docs/ARCHITECTURE.md` (layer responsibilities, CPS/serialization constraints, data
      flow, extension points), `docs/TESTING.md` (test pyramid, how to run unit/MockWebServer/
      JenkinsRule/E2E, Harbor matrix workflow), and `docs/DEVELOPMENT.md` (JDK/Maven
      prerequisites, `mvn hpi:run`, IDE, local Harbor setup, releasing).
- [x] Update `CONTRIBUTING.md` from the generic template to plugin-specific conventions (build,
      test, formatting, issue/PR expectations, security reporting link) and fix `AGENTS.md`
      baseline drift (`2.479.1` → `2.479.3`) and source-layout notes.
- [x] Refresh inline Jelly help for every user-configurable field and keep example pipelines
      (`src/test/pipeline/Jenkinsfile.groovy`) in sync with the documented syntax.
- [x] Add issue/PR templates or a short PR checklist if the repository adopts them, and document
      how generated release notes map to PR titles.

Acceptance criteria: a new user can install, configure, and run the plugin from README alone; a
new contributor can run and extend the test pyramid from `docs/` and `CONTRIBUTING.md` without
reading source code first.

## Requirement mapping

| User requirement | Milestone(s) |
| --- | --- |
| 1. Harbor version compatibility list/test list in README | M5 (matrix + E2E), M1 (legacy scan MIME support) |
| 2. Rewrite README in community style | M6 (quick win, can start immediately) |
| 3. Module/architecture review and improvements | M2 (target architecture), M1 (correctness) |
| 4. Global security setting for acceptable security level | M3 (global + per-server default, precedence) |
| 5. Machine-readable scan report consumable by other plugins | M4 (action + JSON API + SARIF/JSON) |
| 6. Design, test, and developer documentation | M6 (`docs/ARCHITECTURE.md`, `docs/TESTING.md`, `docs/DEVELOPMENT.md`, CONTRIBUTING) |

## Testing strategy

- **Plain JUnit:** severity policy/precedence, image reference parsing, report construction and
  serialization, webhook payload validation, MIME fallback.
- **MockWebServer + `JenkinsRule`:** Harbor client request shapes, auth, error/timeout handling,
  response closing, vulnerability details endpoint.
- **`JenkinsRule` pipelines:** pause/resume, timeout, webhook secret accept/reject, malformed
  payloads, multi-resource events, success/failure thresholds, report action JSON/UI.
- **Manual/scheduled E2E:** pinned Harbor matrix with Trivy, both success and failure paths,
  webhook delivery, report artifact verification.
- Every fix/feature must include tests at the lowest layer that can express it; a build-only
  change is not sufficient for security or scan-result logic.

## Design decisions and open questions

- **Webhook secret mechanism:** confirm the Harbor HTTP webhook target's supported auth
  header/custom-field mechanism and implement verification against `webhookSecretId`; keep the
  secret optional for upgrades but recommend it and warn when unset. (M1)
- **Acceptable severity default:** proposed global default `High` (fail on High/Critical), with
  server override and step override. Confirm with maintainers before releasing (M3).
- **Unknown/None handling:** proposed `None` = pass, `Unknown` = fail-safe (treated as risk) and
  `Negligible` handled explicitly rather than via enum order. Confirm and document (M1/M3).
- **Report storage:** store a bounded summary/details in the build action and full details as an
  optional workspace artifact (SARIF/JSON) rather than unbounded XML in `build.xml`. (M4)
- **Optional integrations:** prefer an `@ExportedBean` action + SARIF/JSON artifacts as the
  stable contract; add Checks API/analysis-model integration only as optional extensions to
  avoid forcing new dependencies on all users. (M4)
- **Versioning:** keep pipeline step arguments and serialized configuration backward compatible;
  document deprecations in README/PR release notes.

## Next phase milestones (M7–M10)

Milestones M7–M10 address residual findings R-01–R-08 while preserving the public Pipeline
arguments, serialized configuration, and build action compatibility established in M1–M6.

### M7 — Resilient waiting and restart safety (P0/P1)

Tracking PR: #50

Goal: a lost webhook or transient Harbor hiccup must not fail a healthy pipeline, and paused steps
must survive controller restarts.

- [x] Add a bounded polling fallback while paused (new optional step parameter
      `pollInterval`, default e.g. `30s`, empty/`0` disables) that re-queries Harbor artifact scan
      status and routes results through the same aggregation/policy/report path as webhooks.
      Webhook delivery should win over polling, and duplicate completion must be impossible.
- [x] Add bounded retry with backoff for transient Harbor API failures (HTTP 429/5xx and
      IO/timeout errors) respecting the overall `timeout` deadline; keep 4xx failures fast-fail
      and record the final `ERROR` report only after retries are exhausted.
- [x] Add an optional explicit `imageDigest` step parameter (or document/accept
      `fullImageName@sha256:...` consistently) so pipelines can bypass console regex and
      `docker inspect`; validate the `sha256:<64 hex>` format and define precedence with
      `fullImageName`.
- [x] Add `RestartableJenkinsRule` tests covering paused execution serialization, resume via
      webhook, resume via polling, timeout reconstruction after restart, and listener removal.
- [x] Update `config.jelly`, `help-*.html`, README step reference, and `src/test/pipeline`
      fixtures for new parameters. Keep all new parameters optional.

Acceptance: a missing/lost webhook completes via polling before the deadline; transient 5xx
responses are retried without aborting; a paused step resumes correctly after a controller
restart; existing pipelines behave unchanged.

### M8 — Webhook policy hardening and event lifecycle (P1)

Tracking PR: #51

Goal: make webhook authentication fail-closed when operators opt in (or by default for new
installations), bound all webhook state, and eliminate remaining lifecycle leaks.

- [x] Add a global configuration setting for strict webhook authentication (e.g. "Require
      webhook secret"), with form help/validation and a documented migration path from the
      warning-only default; reject requests with a clear log message and test misconfigured
      credentials.
- [x] Consume/invalidate cached events after a terminal decision, bound the event cache by
      entry count and/or payload weight, and make duplicate deliveries idempotent (no double
      completion or duplicate report actions).
- [x] Fix `onResume()` so completed executions do not re-register listeners; add lifecycle tests
      proving no listener leaks after success, failure, timeout, abort, and resume.
- [x] Add lightweight webhook diagnostics (counters for accepted/rejected-by-reason/dispatched
      exposed on the action or at FINE level) and evaluate a simple per-source rate limit or
      request throttling for the unauthenticated endpoint.
- [x] Document the shared-endpoint secret matching model (any configured server secret matches)
      and recommended per-instance deployment guidance.

Acceptance: strict mode rejects all unauthenticated deliveries; duplicate webhook deliveries
never double-complete; caches are bounded; listener count returns to zero after every terminal
path; tests cover each case.

### M9 — Transport bounds and ecosystem integration (P1/P2)

Tracking PR: #52

Goal: bound Harbor transport resource usage and validate/complete downstream report consumers.

- [x] Enforce a configurable maximum response size in `HarborClientImpl` (for example 10 MiB)
      for artifact and vulnerability additions endpoints, failing with a clear `HarborException`
      instead of reading unbounded bodies; cover with `MockWebServer` tests.
- [x] Implement pagination/chunked retrieval (or a documented size-limited request strategy) for
      the vulnerability additions endpoint where Harbor supports it; keep `findingsTruncated`
      accurate and avoid loading full reports into memory when only 200 findings are stored.
- [x] Validate generated SARIF against the SARIF 2.1.0 schema (or an external validator in
      tests) and add a regression fixture for downstream consumers.
- [x] Evaluate and, if accepted, implement optional Checks API (`checks-api`) integration to
      publish SCM check runs with summary/annotations, disabled by default and without forcing a
      hard dependency; otherwise document the decision.
- [x] Evaluate Warnings NG/analysis-model integration (native vs. SARIF artifact consumption) and
      document the supported consumption path.

Acceptance: Harbor responses are size-bounded; additions retrieval cannot exhaust controller
memory; SARIF is schema-validated; Checks/Warnings integration is either implemented with tests
or explicitly documented as out of scope.

### M10 — Platform modernization and architecture finish (P2)

Tracking PR: #53

Goal: finish the M2 refactor target, modernize the build platform, and make compatibility
evidence continuous.

- [x] Extract the remaining pure logic from `WaitForHarborWebhookExecution` (multi-resource
      decision aggregation, report construction, webhook validation helpers) into testable
      service classes, add direct unit tests for aggregation, and reduce the execution to
      lifecycle orchestration; update `docs/ARCHITECTURE.md`.
- [x] Upgrade the Jenkins baseline/BOM to the current supported LTS as one coordinated change,
      verify `mvn clean verify` on Java 17 and 21, and update `AGENTS.md`, README requirements,
      and docs.
- [x] Make the JDK 17+ requirement fail fast and clearly (Maven Enforcer rule, toolchains, or
      Maven wrapper) so a JDK 11 default does not produce "Unknown packaging: hpi".
- [x] Add a scheduled (e.g. weekly) E2E workflow run or release gate in addition to
      `workflow_dispatch`, retain report artifacts, and update the README compatibility matrix
      from scheduled evidence.
- [x] Add a CI build badge/status reference to README (or document the Jenkins CI pipeline) and
      refresh README UI examples/screenshots where text tables are insufficient.
- [x] Housekeeping: mark M7–M10 items and R-01–R-08 as they land and keep inline help,
      `docs/`, and `src/test/pipeline/` in sync.

Acceptance: execution class is reduced to orchestration with pure logic unit-tested; the current
Jenkins LTS baseline is green on Java 17/21; a wrong JDK fails with an actionable message;
scheduled E2E evidence keeps the compatibility matrix current.

### M11 — Java 21+ platform baseline (P1)

Goal: track the Jenkins LTS baseline onto the current Java 21-only line as a coordinated change.

- [x] Upgrade the Jenkins baseline/BOM from 2.541.3 to 2.580.3 (BOM `7583.vcc321db_c34c1`);
      per the [Jenkins Java support policy](https://www.jenkins.io/doc/book/platform-information/support-policy-java/)
      Java 17 ended with the final LTS 2.541.3 and Java 21 is supported until September 2027.
      The [baseline guide](https://www.jenkins.io/doc/developer/plugin-development/choosing-jenkins-baseline/)
      currently recommends 2.555.3/2.568.3; 2.580.3 (active LTS line with the newest security
      fixes) was chosen deliberately. Baseline ≥ 2.356 avoids implied plugin dependencies.
- [x] Align the test-only MockWebServer dependency with the OkHttp version managed by the new
      BOM (5.5.0).
- [x] Raise the Maven Enforcer rule to JDK 21+ with an actionable message; the hpi packaging
      itself also fails fast on older JDKs.
- [x] Update CI matrix (JDK 21 + 25), E2E fixture base image (`lts-jdk21`), README/AGENTS/docs
      requirements.
- [ ] Verify the weekly E2E matrix run against the new baseline and refresh the README
      compatibility matrix from that evidence.

Acceptance: `mvn clean verify` green on JDK 21 (and 25); a JDK 17 build fails with the actionable
Enforcer message; docs consistently state Java 21+ requirements.

### M12 — Enterprise governance (P1/P2)

Tracking PR: TBD (feat/m12-enterprise-governance)

Goal: make the plugin manageable in governed enterprise environments: who may change Harbor
server configuration, what changed and when, and reproducible configuration via configuration-as-code.

- [x] Restrict Harbor global configuration and server records to administrators: a dedicated
      permission (`ExtendHarborConfiguration`) checked by the form-fill endpoints and the
      global configure action; documented in README and AGENTS.
- [x] Record security-relevant configuration changes for audit: webhook-secret requirement,
      severity thresholds, abort policy, and server records. A bounded (100 entries, newest first)
      change log on the global config, attributed to the acting user, rendered on the global
      configuration page and logged at INFO.
- [x] Verify and document JCasC (configuration-as-code) support: `@Symbol("harbor")` with a
      round-trip test covering global severity, timeout, poll interval, require-webhook-secret,
      and the Harbor server list; YAML snippet documented in README.
- [ ] Optional: export webhook diagnostics counters (accepted/rejected-by-reason/dispatched) via
      the plugin's metrics surface if a low-overhead path exists; otherwise keep the FINE logging.
      (Deferred: no low-overhead metrics surface exists; diagnostics stay in the build log.)

Acceptance: a non-administrator cannot modify Harbor server records or the global waiting policy;
configuration changes are attributable; a documented JCasC YAML snippet manages all plugin
settings; tests cover permission enforcement and JCasC round-trip.

### Next-phase open questions

- **Webhook strict mode default:** keep warning-only for upgrades and require an explicit opt-in,
  or flip new installations to fail-closed while preserving an override for existing configs?
  Recommended: explicit global switch, default warning-only until the next major release, with a
  clear configuration warning.
- **Polling defaults:** enable polling by default (e.g. `30s` interval) or opt-in? Recommended:
  enabled by default with a conservative interval and a documented way to disable it, because it
  fixes the lost-webhook hang without changing Pipeline arguments.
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

- **M1/M3 policy:** effective threshold precedence is step > server > global (default `High`).
  `None` passes, `Unknown` fails safe, `Negligible` is ranked explicitly below `Low`.
- **M1/M2 webhook:** shared-secret verification uses a configured `StringCredentials`; Harbor sends
  the target `auth_header` value verbatim as `Authorization` (recommended `Bearer <secret>`). The
  endpoint also accepts `X-Harbor-Webhook-Token`.
- **M2 DTO decision:** `action/model/Repository` (webhook payload) and `client/models/Repository`
  (REST API) remain distinct because their wire shapes differ; typing/naming issues in client models
  were fixed and new domain types are Jackson-free.
- **M2 orchestration:** pure logic was moved to `service/` and `domain/`; `WaitForHarborWebhookExecution`
  keeps CPS pause/resume, timeout scheduling, webhook listener lifecycle, and report recording, so it
  is larger than the rough 150-line target but contains no transport/policy implementation.
- **M4 integration decision:** the stable contract is the `@ExportedBean` build action plus JSON and
  SARIF 2.1.0 endpoints. Checks API (`checks-api`) and Warnings NG/analysis-model integration were
  intentionally left as optional follow-ups to avoid forcing new dependencies on all users.
- **M4 storage:** findings are bounded to 200 per report with `findingsTruncated`; full vulnerability
  data remains in Harbor, linked from the report.
- **M5 evidence:** all four pinned matrix versions (`v2.13.6`, `v2.14.6`, `v2.15.5`, `v2.16.0`)
  are marked tested after the manual E2E workflow passed for each, including webhook secret auth,
  failure/success paths, and JSON/SARIF report assertions.

## Contribution process

- Open/link an issue for roadmap items and use PR titles suitable for release notes (e.g.
  `fix(webhook): validate configured webhook secret`).
- Keep changes scoped to one milestone item where possible; include Maven verification commands
  (`mvn clean verify`, `mvn spotless:check`) in the PR description.
- Never commit or push automatically; maintainers review and commit manually.
