# Contributing

Thank you for your interest in contributing to the Harbor Plugin!

**Never report security vulnerabilities in public GitHub issues, Jira issues, or chat channels.**
Follow the [Jenkins security reporting instructions](https://www.jenkins.io/security/#reporting-vulnerabilities)
instead.

## Getting started

- Read the [Jenkins plugin contribution guide](https://www.jenkins.io/doc/developer/contributing/)
  for the general workflow (fork, branch, pull request, review).
- Read [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) for local setup with `mvn hpi:run`.
- Read [docs/TESTING.md](docs/TESTING.md) for the test pyramid and how to run each layer.
- Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) before changing Pipeline orchestration or the
  Harbor client.

## Development workflow

Prerequisites: JDK 17, Maven 3.x, network access to `repo.jenkins-ci.org`.

```bash
mvn test                     # unit, MockWebServer, JenkinsRule, contract fixtures
mvn clean verify             # full verification (tests + Spotless + packaging)
mvn spotless:apply           # format code
mvn spotless:check           # verify formatting
mvn hpi:run                  # local Jenkins at http://localhost:8080/jenkins/
```

Only the manual E2E workflow needs Docker and a real Harbor release:

```bash
gh workflow run e2e.yaml
```

Before opening a pull request:

- Add or update tests at the lowest layer that can express the behavior. A build-only change is
  not sufficient evidence for security or scan-result logic.
- Run `mvn clean verify` and `mvn spotless:check`.
- Update `README.md`, inline Jelly `help-*.html`, `docs/`, and `src/test/pipeline/` when
  user-visible arguments, settings, or behavior change.
- Preserve backward compatibility of Pipeline arguments, serialized configuration, and build
  action class names.

## Commit and pull request conventions

- Use Conventional Commit style with the issue ID when one exists:
  `[TICKET-ID] <type>(<scope>): <description>`, for example
  `[HARBOR-12] fix(webhook): validate configured webhook secret`.
- Pull request titles are used for release notes. Make them descriptive, for example
  `feat(report): expose SARIF scan report endpoint`.
- Open an issue for larger changes or design discussions before implementing.
- Keep pull requests scoped to one change where practical.
- Do not commit generated build output (`target/`) or local IDE files.

### Pull request checklist

The pull request template under `.github/pull_request_template.md` asks for:

- user-visible behavior change and linked issue,
- Maven verification commands run,
- screenshots for Jenkins UI changes,
- manual Harbor/Pipeline validation performed, if applicable,
- security impact (webhook authentication, credential handling, TLS, logging).

## Coding guidelines

- Follow the existing Jenkins plugin APIs and parent-POM dependency management; do not pin new
  libraries unless the change requires it.
- Keep `WaitForHarborWebhookExecution` serializable for Pipeline CPS. Do not store HTTP clients,
  credentials, listeners, or other runtime objects in non-transient fields.
- Use `TaskListener`/`AbortException` for user-visible Pipeline failures.
- Keep pure logic in `service/` or `domain/` with plain JUnit tests; mock Harbor HTTP responses with
  `MockWebServer`.
- Never log raw Harbor API bodies, credentials, authorization headers, webhook payloads, or secrets.
  Debug logging is opt-in and HTTP BASIC-level only.
- Treat `skipTlsVerify` as an explicitly opt-in insecure compatibility option.
- Validate webhook payload fields before dereferencing nested data, and keep the webhook endpoint
  bounded, thread-safe, and non-blocking.

## License

By contributing, you agree that your contributions are licensed under the repository's
[MIT License](LICENSE.md).
