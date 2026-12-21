# AGENTS.md

## Repository overview

- Jenkins pipeline plugin for integrating Jenkins builds with Harbor vulnerability scanning.
- Maven plugin (`hpi` packaging), Java 17, Jenkins baseline `2.479.1`.
- Pipeline entry point: `waitForHarborWebHook`.
- Primary behavior: resolve a container image and digest, poll Harbor or consume a webhook event, then fail or continue the build based on the configured severity threshold.

## Source layout

- `src/main/java/io/jenkins/plugins/harbor/steps/`
  - `WaitForHarborWebhookStep`: Pipeline step, data-bound properties, credential/server/severity form models.
  - `WaitForHarborWebhookExecution`: CPS execution, image extraction, Harbor API checks, and build result handling.
  - Keep classes passed through Pipeline CPS serializable and avoid storing Jenkins/XStream-unsafe runtime objects in execution state.
- `src/main/java/io/jenkins/plugins/harbor/configuration/`
  - Global Jenkins configuration and named Harbor server records.
- `src/main/java/io/jenkins/plugins/harbor/client/`
  - OkHttp-based Harbor REST client, authentication, TLS, HTTP exception handling, and response models under `client/models/`.
- `src/main/java/io/jenkins/plugins/harbor/action/`
  - Webhook endpoint, cached webhook events, build badge action, and webhook payload models under `action/model/`.
- `src/main/java/io/jenkins/plugins/harbor/util/`
  - Shared constants and JSON parsing helpers.
- `src/main/resources/io/jenkins/plugins/harbor/<package>/`
  - Jelly configuration forms and inline help. Resource filenames and package paths must match their corresponding classes.
- `src/test/pipeline/`
  - Docker-based example pipeline fixture (`Jenkinsfile.groovy` and `Dockerfile`) for local end-to-end validation.
- `CLAUDE.md`
  - Thin pointer to this file; keep all agent guidance in `AGENTS.md` only.

## Build and verification

Prerequisites:

- JDK 17.
- Maven 3.x.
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
- Run the smallest relevant test or build for iterative work; use `mvn clean verify` for final verification.
- `mvn hpi:run` starts Jenkins locally at `http://localhost:8080/jenkins/`.
- The automated test pyramid lives under `src/test/java` and runs without Docker or a real Harbor:
  - Pure unit tests (`client/models/SeverityTest`, `steps/ImageTest`, `util/WebhookPayloadParsingTest`): enum ordering, image-name parsing, and deserialization of a real Harbor webhook payload fixture under `src/test/resources/io/jenkins/plugins/harbor/`.
  - `client/HarborClientImplTest`: drives the OkHttp client against okhttp `MockWebServer` (a fake Harbor). Needs a `JenkinsRule` because the client installs a Jenkins proxy selector that reads global proxy config on every request.
  - `steps/WaitForHarborWebhookStepTest`: in-process Jenkins (`JenkinsRule`) running real pipelines via `workflow-*` test dependencies; covers severity threshold abort/continue and webhook-driven pause/resume by POSTing to the `harbor-webhook` endpoint.
- The Docker-based end-to-end test lives in `.github/workflows/e2e.yaml` (manual `workflow_dispatch` only): it installs a pinned real Harbor on the runner, builds `src/test/pipeline/jenkins.Dockerfile` into a Jenkins image containing the plugin under test, runs `src/test/pipeline/Jenkinsfile.groovy` against Harbor, and asserts the scan result travels back through the webhook into the build. Supporting fixture files: `src/test/pipeline/jenkins.Dockerfile` (Jenkins image) and `src/test/pipeline/e2e-configure.groovy` (credentials/Harbor server/pipeline job setup via scriptText).
- Keep new logic covered at the lowest layer that can express it: pure parsing/threshold logic as plain JUnit, HTTP behavior via MockWebServer, pipeline behavior via `JenkinsRule`. Do not rely only on the Docker pipeline fixture.
- Run a single test by class or method, for example:

```bash
mvn test -Dtest=ClassNameTest
mvn test -Dtest=ClassNameTest#methodName
```

## Commit and pull request conventions

- Follow the Jenkins plugin convention: include the issue ID in the commit message and make it speak for itself.
- Pull request titles are used for release notes — title them accurately (e.g. `fix(webhook): ...`).
- Never auto-commit or auto-push; the maintainer reviews and commits manually.

## Jenkins coding conventions

- Use the existing Jenkins plugin APIs and parent-POM versions; do not add framework replacements or pin a new library unless the change requires it.
- For Pipeline properties, use `@DataBoundConstructor`, `@DataBoundSetter`, and matching Jelly/help resources.
- When changing a Pipeline step:
  - update `WaitForHarborWebhookStep`
  - update `src/main/resources/io/jenkins/plugins/harbor/steps/WaitForHarborWebHookStep/`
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
- Any webhook signature/secret validation must verify the configured secret without comparing secrets via timing-unsafe operations or logging the secret.
- The repository README currently notes that webhook secret validation is not implemented. Do not represent secret validation as completed without a tested implementation.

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
