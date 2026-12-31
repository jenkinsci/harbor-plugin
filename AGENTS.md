# AGENTS.md

## Repository overview

- Jenkins pipeline plugin for integrating Jenkins builds with Harbor vulnerability scanning.
- Maven plugin (`hpi` packaging), Java 21+, Jenkins baseline `2.580.3` (current LTS; Jenkins
  2.555+ requires Java 21 to run and no longer supports Java 17).
- Pipeline entry point: `waitForHarborWebHook`.
- Primary behavior: resolve a container image and digest, wait for a Harbor scan result or webhook event (bounded by a timeout), apply the configured severity threshold, attach a structured scan report, then fail or continue the build.

## Source layout

- `src/main/java/io/jenkins/plugins/harbor/steps/`
  - `WaitForHarborWebhookStep`: Pipeline step, data-bound properties, credential/server/severity form models.
  - `WaitForHarborWebhookExecution`: CPS orchestration (listener lifecycle, pause/resume, timeout, report recording). Keep it serializable and avoid storing Jenkins/XStream-unsafe runtime objects in execution state.
  - `Image`: deprecated compatibility wrapper; prefer `domain/ExecutableImage` and `service/ImageResolver`.
- `src/main/java/io/jenkins/plugins/harbor/service/`
  - Pure/domain services: `SeverityPolicy`, `ImageResolver`, `ScanOverviewResolver`, `HarborScanService`, `WebhookRegistry`, `TimeoutScheduler`, `ScanReportRecorder`, `ScanReportJson`, `SarifReportWriter`, `HarborUrlBuilder`.
- `src/main/java/io/jenkins/plugins/harbor/domain/`
  - Immutable Jackson-free domain types: `ExecutableImage`, `ScanOutcome`, `ScanReport`, `VulnerabilitySummary`, `VulnerabilityFinding`, `ScanStatus`, `ReportDecision`, `ThresholdSource`, `ConfigurationChange` (audit-trail entry).
- `src/main/java/io/jenkins/plugins/harbor/webhook/`
  - `WebhookAuthenticator`: constant-time shared-secret verification against configured `StringCredentials`.
- `src/main/java/io/jenkins/plugins/harbor/configuration/`
  - Global Jenkins configuration (global default severity, waiting-policy defaults) and named Harbor server records (optional server severity, webhook secret credential ID). The global configuration is `@Symbol("harbor")` for JCasC and keeps a bounded persisted audit trail (most recent 100 entries) of configuration changes (`ConfigurationSnapshot` diff in `configure()`, covering global fields and per-server settings with redacted base URLs and credential IDs only).
- `src/main/java/io/jenkins/plugins/harbor/security/`
  - `HarborPermissions`: the `ExtendHarborConfiguration` permission (implied by `Jenkins.ADMINISTER`) guarding the global configure action and server form-fill endpoints.
- `src/main/java/io/jenkins/plugins/harbor/client/`
  - OkHttp-based Harbor REST client, authentication, TLS, HTTP exception handling, and response models under `client/models/`.
- `src/main/java/io/jenkins/plugins/harbor/action/`
  - `HarborWebHookAction` webhook endpoint/dispatch, `HarborScanReportAction` persisted report/JSON/SARIF/UI, `HarborBuildBadgeAction`, cached webhook events, and webhook payload models under `action/model/`.
- `src/main/java/io/jenkins/plugins/harbor/util/`
  - Shared constants, JSON parsing, and duration parsing helpers.
- `src/main/resources/io/jenkins/plugins/harbor/steps/WaitForHarborWebhookStep/`
  - Step Jelly form and inline help; directory casing must match the class name.
- `docs/`
  - `ARCHITECTURE.md`, `TESTING.md`, `DEVELOPMENT.md`.
- `src/main/resources/io/jenkins/plugins/harbor/<package>/`
  - Jelly configuration forms and inline help. Resource filenames and package paths must match their corresponding classes.
- `src/test/pipeline/`
  - Docker-based example pipeline fixture (`Jenkinsfile.groovy` and `Dockerfile`) for local end-to-end validation.
- `CLAUDE.md`
  - Thin pointer to this file; keep all agent guidance in `AGENTS.md` only.

## Build and verification

Prerequisites:

- JDK 21 or 25.
- Maven 3.x (Maven Enforcer fails fast if the configured JDK is below 21).
- Network access to `repo.jenkins-ci.org` for the Jenkins plugin parent POM and dependencies.

Common commands:

```bash
mvn clean verify
mvn test
mvn spotless:check
mvn spotless:apply
mvn hpi:run
```

- Use `mvn clean verify` before opening a pull request or finalizing a dependency/API change.
- Verify platform changes on both JDK 21 and JDK 25 (`JAVA_HOME=... mvn clean verify`).
- Run the smallest relevant test or build for iterative work; use `mvn clean verify` for final verification.
- `mvn hpi:run` starts Jenkins locally at `http://localhost:8080/jenkins/`.
- The automated test pyramid lives under `src/test/java` and runs without Docker or a real Harbor:
  - Pure unit tests under `domain/`, `service/`, `util/`, `webhook/` and `client/models/SeverityTest`: severity policy/precedence, duration parsing, image parsing/resolution, scan overview MIME fallback, report JSON/SARIF, webhook auth/validation, and Harbor payload contract fixtures under `src/test/resources/io/jenkins/plugins/harbor/contracts/`.
  - `configuration/HarborConfigurationAuditTest` and `security/HarborPermissionTest`: bounded audit trail rendering on the global config page, and enforcement of the `ExtendHarborConfiguration` permission (grant via `MockAuthorizationStrategy`, denial via `ACL.as2`).
  - `configuration/JCasCRoundTripTest`: configuration-as-code YAML round-trip against the `casc` test harness using `src/test/resources/io/jenkins/plugins/harbor/configuration/harbor-jcasc.yml`.
  - `client/HarborClientImplTest`: drives the OkHttp client against okhttp `MockWebServer` (a fake Harbor), including `addition_links` and the vulnerability additions endpoint (v1.1 + legacy v1.0). Needs a `JenkinsRule` because the client installs a Jenkins proxy selector that reads global proxy config on every request.
  - `steps/WaitForHarborWebhookStepTest`: in-process Jenkins (`JenkinsRule`) running real pipelines via `workflow-*` test dependencies; covers severity precedence/threshold abort/continue, timeout, webhook-driven pause/resume, forged/missing-secret rejection, malformed payloads, multi-resource aggregation, listener cleanup, and report action/API/JSON/SARIF/UI.
- The Docker-based end-to-end test lives in `.github/workflows/e2e.yaml` (manual `workflow_dispatch` or weekly schedule) and runs a matrix of pinned Harbor releases (`v2.13.6`, `v2.14.6`, `v2.15.5`, `v2.16.0`): each job installs Harbor with Trivy, builds `src/test/pipeline/jenkins.Dockerfile` into a Jenkins image containing the plugin under test, runs `src/test/pipeline/Jenkinsfile.groovy` (threshold failure path) and `src/test/pipeline/Jenkinsfile.success.groovy` (below-threshold success path), verifies webhook secret delivery and scan report JSON/SARIF outputs. Supporting fixtures: `src/test/pipeline/jenkins.Dockerfile`, `e2e-configure.groovy`, `Dockerfile`, `success.Dockerfile`, `success-build-info.txt`. Update the README compatibility matrix only after a successful matrix run.
- For local end-to-end validation, the idempotent `make e2e-up` bootstrap builds the image, ensures Harbor and Colima CA trust, then starts, wires, and configures Jenkins; `make e2e-down` stops the local runtime, `make e2e-run`/`make e2e-status` drive/check the sample jobs, and `make clean-env`/`make distclean` reset state. See `docs/DEVELOPMENT.md`.
- Keep new logic covered at the lowest layer that can express it: pure parsing/threshold logic as plain JUnit, HTTP behavior via MockWebServer, pipeline behavior via `JenkinsRule`. Do not rely only on the Docker pipeline fixture.
- Run a single test by class or method, for example:

```bash
mvn test -Dtest=ClassNameTest
mvn test -Dtest=ClassNameTest#methodName
```

- Tests run on JUnit 5 (Jupiter). The parent POM's `ban-junit4-imports.skip=false` enforces that
  no `junit.*` or `org.junit.*` imports are introduced (use `org.junit.jupiter.*` and
  `org.junit.jupiter.api.Assertions`; assertion messages are the last argument).
- In-process Jenkins tests use JUnit 5: annotate the class with `@WithJenkins` and accept a
  `JenkinsRule` parameter on each test method (or on `@BeforeEach`). Restart tests use
  `@RegisterExtension JenkinsSessionExtension` (the JUnit 5 counterpart of JUnit 4's
  `RestartableJenkinsRule`).
- `src/spotbugs/excludesFilter.xml` is auto-activated by the parent POM and excludes the
  localizer-generated `Messages` classes from the method-naming-convention detector.

## Commit and pull request conventions

- Follow the Jenkins plugin convention: include the issue ID in the commit message and make it speak for itself.
- Pull request titles are used for release notes — title them accurately (e.g. `fix(webhook): ...`).
- Never auto-commit or auto-push; the maintainer reviews and commits manually.

## Jenkins coding conventions

- Use the existing Jenkins plugin APIs and parent-POM versions; do not add framework replacements or pin a new library unless the change requires it.
- For Pipeline properties, use `@DataBoundConstructor`, `@DataBoundSetter`, and matching Jelly/help resources.
- When changing a Pipeline step:
  - update `WaitForHarborWebhookStep`
  - update `src/main/resources/io/jenkins/plugins/harbor/steps/WaitForHarborWebhookStep/`
  - update `src/test/pipeline/Jenkinsfile.groovy` if the example invocation or behavior changes
  - preserve backward compatibility of Groovy step arguments and serialized executions
- Keep non-blocking step logic in `StepExecution`, not in the data-bound step object.
- Use `TaskListener`/`AbortException` for user-visible build failures rather than exposing implementation-only exceptions.
- Use `Objects.requireNonNull` or explicit validation for required context objects and configuration values.
- Preserve package and public API names unless a change is explicitly approved; Jenkins plugin releases are consumed by existing jobs.

## Harbor and security guardrails

- Resolve credentials through Jenkins Credentials providers. Never put passwords or webhook secrets in source, logs, pipeline files, or the README.
- Do not log raw Harbor API bodies, credentials, authorization headers, or complete webhook payloads. Debug logging must remain opt-in.
- Treat `skipTlsVerify` as an explicitly opt-in insecure compatibility option. Do not weaken the default TLS behavior.
- Validate external URLs and webhook payload fields before dereferencing nested data or constructing URLs.
- Webhook endpoints and listener/cache behavior should remain thread-safe. The webhook event cache has a bounded lifetime and is not a durable queue.
- Webhook secret validation is implemented in `webhook/WebhookAuthenticator` and covered by `WebhookSecurityTest` and `WaitForHarborWebhookStepTest`; keep it constant-time, never log the secret, and keep the backward-compatible "no secret configured" warning behavior explicit.
- Scan reports persist only bounded domain data; do not store credentials, raw API bodies, or complete webhook payloads in `HarborScanReportAction`.

## Testing changes

- Unit-test pure parsing, severity thresholds, URL construction, and payload model behavior.
- Use Mockito/JUnit and Jenkins test fixtures for credentials, descriptors, Pipeline steps, and remoting behavior.
- Mock Harbor HTTP responses; do not depend on a real Harbor instance for unit tests.
- For pipeline/e2e validation:
  - use `mvn hpi:run`
  - configure a named Harbor server and Jenkins credentials
  - run `src/test/pipeline/Jenkinsfile.groovy` against a disposable Harbor/test image
- Add or update tests for bug fixes and new behavior. A build-only change is not sufficient evidence for security or scan-result logic.

## Dependency and maintenance changes

- Keep dependency management through the Jenkins BOM/import in `pom.xml`.
- Update the Jenkins baseline and BOM as one coordinated change, and verify against the configured Jenkins and Java versions.
- The parent POM and `-Pconsume-incrementals` Maven configuration control plugin packaging/release behavior. Do not remove `.mvn/maven.config` or `.mvn/extensions.xml` without a release impact review.
- Keep Dependabot, Jenkinsfile, and `.github/workflows/cd.yaml` changes scoped and consistent with Jenkins plugin infrastructure conventions.
- For release/CD changes, remember that Maven CD is handled through `jenkins-infra/github-reusable-workflows/.github/workflows/maven-cd.yml@v1`.

## Documentation and pull requests

- Update `README.md` for new user-facing Pipeline arguments, server settings, requirements, or examples.
- Update Jelly `help-*` HTML for every user-configurable field whose semantics change.
- Update `AGENTS.md` when build commands, source layout, test strategy, Jenkins baseline, or maintenance workflows materially change.
- In pull request descriptions, include:
  - the user-visible behavior change
  - relevant issue number
  - Maven verification commands run
  - screenshots for Jenkins UI changes
  - manual Harbor or Pipeline validation performed, where applicable
- Never report security vulnerabilities publicly in this repository. Follow Jenkins security reporting guidance.
