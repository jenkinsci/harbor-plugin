# Architecture

The Harbor Plugin follows the standard Jenkins plugin model with explicit internal layers so that
Harbor transport, policy, and reporting logic can be tested without starting a Pipeline.

The end-to-end flow is diagrammed in [`workflow.svg`](workflow.svg) (editable Excalidraw source:
[`workflow.excalidraw`](workflow.excalidraw)). The Pipeline pushes an image, the plugin resolves
the image reference and threshold, waits for the Harbor scan via webhook/polling/timeout, applies
the severity policy, and records the console summary and scan report.

## Layers

```
steps/          Pipeline boundary (CPS orchestration, pause/resume, timeout)
  -> service/   ImageResolver, HarborScanService, SeverityPolicy,
                ScanOverviewResolver, ScanDecisionAggregator, ScanReportFactory,
                WebhookEventValidator, WebhookRegistry, TimeoutScheduler,
                ScanReportRecorder, ScanReportJson, SarifReportWriter
       -> domain/  ExecutableImage, ScanOutcome, VulnerabilitySummary,
                   VulnerabilityFinding, ScanReport, ScanStatus, ReportDecision,
                   ThresholdSource
       -> client/  Harbor REST transport + wire DTOs (isolated, MockWebServer-tested)
configuration/  HarborPluginGlobalConfiguration, HarborServer
action/         HarborWebHookAction (endpoint + dispatch), HarborBuildBadgeAction,
                HarborScanReportAction (build report + JSON/SARIF endpoints)
webhook/        WebhookAuthenticator (shared-secret verification)
action/model/   Webhook payload wire DTOs
util/           JSON parsing, constants, duration parsing
```

### `steps`

- `WaitForHarborWebhookStep` is the data-bound Pipeline step (`waitForHarborWebHook`) with Jelly
  configuration and inline help.
- `WaitForHarborWebhookExecution` extends `StepExecution` and coordinates only the lifecycle:
  resolve the image/threshold, check Harbor, pause the CPS flow, register/unregister the webhook
  listener, wait for the webhook/poll/timeout, delegate aggregation and report construction to
  pure services, record the report, and complete or abort the step context.

### `service`

Pure or nearly pure services that encapsulate behavior which used to live in the execution class:

- `ImageResolver`: extracts `ExecutableImage` from an explicit `fullImageName` (via `docker inspect`)
  or from Docker BuildKit console output.
- `HarborScanService`: calls the Harbor client, maps wire models to `ScanOutcome` and
  `VulnerabilityFinding`, and bounds stored findings.
- `SeverityPolicy`: resolves threshold precedence and evaluates risk/decision semantics.
- `ScanOverviewResolver`: selects a vulnerability report summary from `scan_overview` (v1.1,
  legacy v1.0, deterministic fallback) and maps it to the domain model.
- `ScanDecisionAggregator`: selects the aggregate outcome across multi-resource webhook events
  (failure precedence, highest severity success, pending).
- `ScanReportFactory`: builds persisted `ScanReport` instances from domain inputs.
- `WebhookEventValidator`: validates webhook payloads and image-digest matching for the step.
- `WebhookRegistry`: thread-safe listener registration, de-duplication, and isolated dispatch.
- `TimeoutScheduler`: shared daemon scheduler for wait timeouts.
- `ScanReportRecorder`, `ScanReportJson`, `SarifReportWriter`: persist and serialize reports.
- `HarborUrlBuilder`: builds Harbor portal artifact links from the API base URL.

### `domain`

Immutable, Jackson-free, XStream-safe value types used by services, the execution, and the build
action. Keep Jenkins/OkHttp/Jackson types out of this package.

### `client`

`HarborClient`/`HarborClientImpl` own HTTP transport (OkHttp via `okhttp-api`), Basic Auth,
Jenkins proxy selector integration, opt-in TLS bypass, request headers, and response parsing.
Response bodies are read with a configurable byte cap (default 10 MiB) so oversized Harbor
responses cannot exhaust controller memory; the vulnerability additions endpoint is treated as a
single report and findings are bounded to 200 when mapped into `ScanReport`. Wire DTOs in
`client/models` mirror the Harbor `/api/v2.0` JSON schema and must not leak into persisted build
state.

### `configuration`

`HarborPluginGlobalConfiguration` stores the global default threshold and named `HarborServer`
records (name, base URL, optional webhook secret credential ID, optional server threshold,
`skipTlsVerify`, `debugLogging`). Existing serialized fields keep their names for backward
compatibility.

### `action` and `webhook`

- `HarborWebHookAction` is an `UnprotectedRootAction` with a CSRF `CrumbExclusion` at
  `/harbor-webhook/`. It applies a per-host rate limit, verifies the request, reads a bounded
  payload, validates and parses the event, caches events by resource digest (bounded Caffeine
  cache), and dispatches to listeners through `WebhookRegistry`. It tracks accepted/rejected/
  dispatched counters for diagnostics.
- `WebhookAuthenticator` resolves configured `StringCredentials` and compares presented tokens
  using SHA-256 hashes and `MessageDigest.isEqual`; the global `requireWebhookSecret` setting
  switches the endpoint from warning-only mode to fail-closed.
- `WebhookRateLimiter` is a bounded fixed-window per-source limiter (`429` on excess).
- `HarborBuildBadgeAction` links the build to the Harbor artifact page.
- `HarborScanReportAction` persists a `ScanReport` on the build, exposes it via `@ExportedBean`
  and `api/json`, serves stable JSON/SARIF endpoints, and renders `index.jelly`.

## Data flow

### Pipeline start

1. `WaitForHarborWebhookExecution.start()` registers the webhook listener before querying Harbor so
   events that arrive during the API call are not lost.
2. `initialize()` resolves the image, server record, effective threshold, deadline, and badge link.
3. `checkScanStatus()` calls `HarborScanService.fetchScanOutcome()`, retrying transient Harbor
   failures (HTTP 429/5xx and IO/timeouts) with bounded backoff within the overall deadline:
   - success with a `SUCCESS`/failure scan status completes immediately;
   - pending/running scan status pauses the CPS flow (`PauseAction`) and waits;
   - a missing scan overview waits for a webhook and times out after the configured duration.
4. If a scan result is already cached for the image digest, it is consumed immediately instead of
   pausing.
5. While paused, `PollScheduler` re-runs `checkScanStatus()` every `pollInterval` (default `30s`)
   as a fallback for lost webhooks; a blank interval inherits the Harbor server
   setting, then the global default, while an explicit `0` disables polling.
   Webhook delivery completes the
   step first and cancels polling.
6. Timeout is scheduled through `TimeoutScheduler` (separate from `PollScheduler` so blocking
   polls cannot delay timeouts); on timeout the step records a `TIMED_OUT` report, removes the
   listener, cancels polling, ends the pause, and fails with an `AbortException`.

### Webhook delivery

1. Harbor POSTs to `/harbor-webhook/` using the Default payload format. Configure the policy to
   send all terminal scan events: `SCANNING_COMPLETED`, `SCANNING_FAILED`, and
   `SCANNING_STOPPED`.
2. `HarborWebHookAction` authenticates the request, enforces the 1 MiB payload cap, parses JSON,
   validates required fields, caches the event for each resource digest, and dispatches.
3. Each paused execution ignores events for other digests or event types. Matching resources for
   the execution digest are aggregated: scan failures take precedence, otherwise the highest
   severity among `SUCCESS` results is evaluated once. Pending resources keep the build paused.
4. `SeverityPolicy` decides `PASSED`, `FAILED`, or `PASSED_WITH_FINDINGS`.
5. Vulnerability details are fetched from the additions endpoint only when the artifact exposes
   `addition_links.vulnerabilities`; failure to fetch details degrades gracefully to a summary.
6. The report is attached to the build. Listener removal and pause cleanup happen before
   `StepContext.onSuccess`/`onFailure`.

### Build resume

`onResume()` re-registers the listener (idempotent) only when the execution is not completed,
re-schedules the timeout and polling from the persisted deadline/interval, re-checks Harbor, and
falls back to the cached webhook event. Completed executions are guarded by a `completed` flag so
callbacks are delivered at most once; `JenkinsSessionExtension` tests cover paused execution across
controller restarts.

## CPS and serialization constraints

- `WaitForHarborWebhookExecution` may be serialized by Pipeline CPS while paused. Its non-transient
  fields hold only `Serializable` step data, the domain `ExecutableImage`, strings, enums, epoch
  timestamps, and booleans. Never add `HarborClientImpl`, `OkHttpClient`, credentials, listeners,
  or other runtime objects to non-transient fields.
- `timeoutFuture` and `pollFuture` are transient and reconstructed in `onResume()` from
  `deadlineEpochMillis` and `pollIntervalMillis`.
- `HarborScanReportAction` persists only the immutable `ScanReport` domain model and primitive/
  collection fields; keep it XStream-safe (no Jackson annotations or HTTP objects).
- The webhook registry lives on the singleton `HarborWebHookAction` extension and is not
  serialized.

## Webhook security model

- Harbor sends the configured target `auth_header` value verbatim as the `Authorization` header.
  The recommended configuration is `Bearer <secret>`.
- The plugin accepts `Authorization` (with or without `Bearer `) or `X-Harbor-Webhook-Token`.
- If no server configures a secret, deliveries are accepted with a one-time warning for backward
  compatibility unless the global **Require webhook secret** setting is enabled, in which case
  they are rejected fail-closed. Once any server configures a secret, every request must match a
  configured secret credential.
- Malformed requests return `400`, missing/invalid credentials `401`, oversized bodies `413`,
  rate-limited requests `429`, and valid deliveries `200`. Raw payloads and secrets are never
  logged at INFO or above.
- Cached events are bounded (10,000 entries, 2-hour TTL) and invalidated when a terminal scan
  report is recorded so delivered events do not linger in memory.

## Severity policy

`SeverityPolicy.resolve(step, server, global)` returns the effective threshold and its source.
`isRisk` treats `None` as pass, `Unknown`/null as fail-safe risk, and ranks
`Negligible < Low < Medium < High < Critical` explicitly. A scan is risky when its severity is at
or above the threshold. `decide` maps risk plus `abortPipeline` to `FAILED` or
`PASSED_WITH_FINDINGS`.

## Extension points and compatibility

- Public Pipeline step name and arguments (`waitForHarborWebHook`, `server`, `credentialsId`,
  `fullImageName`, `severity`, `timeout`, `abortPipeline`) are kept backward compatible.
- `HarborBuildBadgeAction` and `HarborScanReportAction` are build actions; downstream plugins can
  read the report via `run.getAction(HarborScanReportAction.class)`, the remote API, or the JSON/
  SARIF endpoints.
- New Harbor versions are supported by extending `ScanOverviewResolver`/contract fixtures if their
  payloads differ; no Pipeline changes are expected.

## Optional downstream integrations

The stable integration contract is the `HarborScanReportAction` (`@ExportedBean` + JSON) and the
SARIF 2.1.0 endpoint, validated against the official OASIS schema in `ReportFormatTest`. Checks API
(`checks-api`) and Warnings NG are intentionally not hard dependencies: adding `checks-api` would
introduce an optional plugin dependency for all users without a concrete demand yet, while Warnings
NG's analysis-model already consumes SARIF. Teams that want SCM check runs or Warnings NG native
results can publish or archive the SARIF/JSON endpoints in their Pipeline. Revisit native Checks
API support if maintainers accept the optional dependency.
