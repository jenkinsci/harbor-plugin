# Testing

The test suite runs without Docker or a real Harbor instance and follows a pyramid from pure JUnit
to `JenkinsRule` pipelines. A separate E2E workflow (manual or weekly scheduled) exercises real
Harbor releases. Run `mvn clean verify` with both JDK 21 and JDK 25 when changing the platform or
dependencies.

## Test pyramid

| Layer | Location | What it covers | Needs |
| --- | --- | --- | --- |
| Pure unit tests | `src/test/java/io/jenkins/plugins/harbor/**` (non-`JenkinsRule` tests) | Severity policy, duration parsing, image parsing/resolution, scan overview MIME selection, report JSON/SARIF, webhook authentication/validation, contract fixtures | JDK 21 + Maven |
| HTTP client tests | `src/test/java/io/jenkins/plugins/harbor/client/HarborClientImplTest.java` | Harbor request shape, Basic Auth, headers, `addition_links`, vulnerability additions endpoint with v1.1 and legacy v1.0 payloads, error responses | `MockWebServer` + `JenkinsRule` (proxy selector reads Jenkins proxy config) |
| Pipeline tests | `src/test/java/io/jenkins/plugins/harbor/steps/WaitForHarborWebhookStepTest.java` | Real pipelines in an in-process Jenkins: threshold pass/fail/continue, severity precedence, timeout, polling fallback/disable, transient API retry, webhook pause/resume, forged/missing-secret rejection, strict webhook mode, malformed payloads, duplicate deliveries, cache consumption/bounds, multi-resource aggregation, listener cleanup, report action and JSON/SARIF/UI endpoints | `workflow-*` test dependencies + `JenkinsRule` |
| Restart tests | `src/test/java/io/jenkins/plugins/harbor/steps/WaitForHarborWebhookRestartTest.java` | Paused execution survives a controller restart: CPS serialization, webhook resume, timeout reconstruction | `JenkinsSessionExtension` |
| Contract fixtures | `src/test/resources/io/jenkins/plugins/harbor/contracts/` and `WebhookPayloadParsingTest` | Versioned Harbor API and webhook payload shapes (v1.1, legacy v1.0, multi-resource) | none |
| End-to-end | `.github/workflows/e2e.yaml`, `src/test/pipeline/` | Real Harbor + Jenkins + Docker pipeline + Trivy + webhook secret + failure/success paths + report assertions | Docker, network, ~15–25 min per Harbor version |

## Running tests

```bash
# Full automated suite (unit + MockWebServer + JenkinsRule + contract fixtures)
mvn test

# Full verification including Spotless and plugin packaging
mvn clean verify

# Single class or method
mvn test -Dtest=SeverityPolicyTest
mvn test -Dtest=WaitForHarborWebhookStepTest#forgedWebhookIsRejectedWhenSecretConfigured

# Formatting
mvn spotless:check
mvn spotless:apply
```

The first `JenkinsRule` test run explodes a Jenkins war into `target/jenkins-for-test`; subsequent
runs reuse it.

## Key test files

- `service/SeverityPolicyTest`: table-driven severity ranking, `None`/`Unknown`/`Negligible`,
  threshold precedence, `abortPipeline` decisions.
- `util/DurationParserTest`: accepted duration formats and invalid values.
- `domain/ExecutableImageTest`, `service/ImageResolverTest`: registry ports, digest references,
  nested repositories, BuildKit console and `docker inspect` formats.
- `service/ScanOverviewResolverTest`: MIME preference (v1.1 → legacy v1.0 → deterministic
  fallback), null safety, wire-to-domain mapping.
- `service/ReportFormatTest`: stable JSON and SARIF 2.1.0 structure, validation against the
  vendored official SARIF 2.1.0 schema (`SarifSchemaValidator`), Harbor URL construction.
- `webhook/WebhookSecurityTest`: token header extraction, constant-time matching helper, payload
  validation, multi-resource helper behavior.
- `service/WebhookRateLimiterTest`: per-source fixed-window limiting and window reset.
- `service/ContractFixturesTest`: parses every fixture under `src/test/resources/.../contracts/`.
- `service/ScanDecisionAggregatorTest`, `service/ScanReportFactoryTest`,
  `service/WebhookEventValidatorTest`: pure aggregation/report/validation logic extracted from the
  CPS execution.
- `client/HarborClientImplTest`: `MockWebServer` request/response contract, including bounded
  response reading for content-length and chunked oversized bodies.
- `steps/WaitForHarborWebhookStepTest`: in-process pipeline behavior and build actions.
- `service/HarborApiRetryTest`: retry classification (429/5xx/IO vs. 4xx/malformed JSON) and
  bounded exponential backoff.
- `steps/WaitForHarborWebhookRestartTest`: paused step behavior across a controller restart.
- `security/HarborPermissionTest`: permission registration/implied-by check, form-fill
  enforcement via `MockAuthorizationStrategy` + `ACL.as2`, and denial of `configure()`.
- `configuration/HarborConfigurationAuditTest`: bounded, newest-first change log, attribution,
  and rendering of the change-history table on `manage/configure`.
- `configuration/JCasCRoundTripTest`: `@Symbol("harbor")` YAML round-trip through the
  configuration-as-code test harness (`harbor-jcasc.yml` fixture).

## Adding tests

- Keep pure logic in plain JUnit classes without Jenkins dependencies.
- Use `MockWebServer` for HTTP behavior; enqueue one response per request (artifact lookup with
  `addition_links.vulnerabilities` triggers a second request for findings).
- Use `JenkinsRule` for Pipeline pause/resume, reports, descriptors, credentials, and webhook
  endpoint status codes.
- Do not add freshness assertions against historical fixture timestamps (for example the
  `webhook-scanning-completed.json` fixture's `occur_at`); payload parsing is timestamp-agnostic.
- Never log or assert raw credentials or full webhook payloads in test failure output beyond
  what the test needs.

### Adding a Harbor version

1. Add a fixture under `src/test/resources/io/jenkins/plugins/harbor/contracts/` if the API or
   webhook payload shape differs.
2. Add expectations to `ContractFixturesTest`.
3. Add the pinned Harbor patch version to the `strategy.matrix.harbor-version` list in
   `.github/workflows/e2e.yaml`.
4. Run the E2E workflow manually and update the compatibility matrix in `README.md` (mark
   `Tested` only after a successful run).

## E2E workflow

`.github/workflows/e2e.yaml` runs via `workflow_dispatch` and on a weekly schedule (Monday
03:00 UTC) over a matrix of pinned Harbor releases (`v2.13.6`, `v2.14.6`, `v2.15.5`, `v2.16.0`
at the time of writing). Each matrix job:

1. Builds the plugin (`mvn -B -ntp package -DskipTests`) and a Jenkins image containing the HPI
   (`src/test/pipeline/jenkins.Dockerfile`).
2. Installs the pinned Harbor offline installer with Trivy and configures a project webhook with an
   `Authorization: Bearer <secret>` auth header. The secret matches the Jenkins Secret text
   credential configured by `src/test/pipeline/e2e-configure.groovy`.
3. Runs `e2e` (`src/test/pipeline/Jenkinsfile.groovy`, `nginx:1.14`, threshold `Medium`) and
   asserts `FAILURE`, webhook delivery, and a `FAILED` scan report.
4. Runs `e2e-success` (`src/test/pipeline/Jenkinsfile.success.groovy`, empty `scratch` image,
   threshold `High`) and asserts `SUCCESS` and a `PASSED` scan report.
5. Fetches `.../harbor-scan-report/json` and `.../harbor-scan-report/sarif` for both jobs and
   uploads them as workflow artifacts.

Trigger a manual run with `gh workflow run e2e.yaml` (runs on GitHub Actions, not locally) and
inspect the uploaded artifacts and diagnostics
step. The weekly schedule runs the same matrix because each Harbor stack is heavy; manual runs are
still supported for changes to pipeline-facing behavior, the Harbor client, or before a release.

### Local pipeline validation

For a lighter manual check, use `mvn hpi:run`, configure a disposable Harbor server and
credentials as described in `docs/DEVELOPMENT.md`, and run `src/test/pipeline/Jenkinsfile.groovy`
against a test project.
