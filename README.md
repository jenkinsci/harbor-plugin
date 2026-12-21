# Harbor Plugin

[![Jenkins Plugin](https://img.shields.io/jenkins/plugin/v/harbor?label=plugin%20version)](https://plugins.jenkins.io/harbor/)
[![Jenkins Plugin Installs](https://img.shields.io/jenkins/plugin/i/harbor?color=blue)](https://plugins.jenkins.io/harbor/)
[![Jenkins](https://img.shields.io/badge/Jenkins-2.479.3%2B-blue)](https://www.jenkins.io/)
[![License](https://img.shields.io/github/license/jenkinsci/harbor-plugin)](LICENSE.md)

The Harbor Plugin integrates Jenkins Pipelines with [Harbor](https://goharbor.io/) image
vulnerability scanning. It waits for Harbor to finish scanning a pushed container image, applies
an acceptable severity threshold, fails (or continues) the build, and records a structured scan
report on the build.

## Features

- Wait for Harbor scan results either through a Harbor project webhook or a cached scan result.
- Authenticate Harbor webhook deliveries with a Jenkins Secret text credential.
- Configurable acceptable severity threshold at the global, Harbor server, and Pipeline step
  levels, with a clear precedence order.
- Bounded wait timeout so a missing scan or misconfigured webhook cannot hang a build forever.
- Support for Harbor v1.1 and legacy v1.0 vulnerability report MIME types.
- Persisted build report (`HarborScanReportAction`) with a build page, Jenkins remote API,
  stable JSON export, and SARIF 2.1.0 export.
- Automatic image name/digest extraction from Docker BuildKit console output, or explicit
  `fullImageName` resolution through `docker inspect`.

## Requirements

- Jenkins **2.479.3 or later**.
- Java 17 (required by the Jenkins baseline).
- A Harbor **2.x** server reachable from the Jenkins controller, with Harbor's vulnerability
  scanner (for example Trivy) enabled for the project.
- Jenkins Credentials Plugin and Plain Credentials Plugin (installed automatically as plugin
  dependencies).

## Harbor compatibility

Harbor 1.x is **not supported**. The plugin uses the Harbor `/api/v2.0` REST API and expects
`scan_overview` to be returned when artifacts are requested with `with_scan_overview=true`.

The matrix below was last verified on 2026-12-21 by the manual E2E workflow
(`.github/workflows/e2e.yaml`), including webhook secret authentication, failure/success paths,
and JSON/SARIF report assertions.

| Harbor version | Harbor API | Scan report MIME type | Scanner | Plugin version | Status | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| `v2.16.0` | `/api/v2.0` | v1.1 (legacy v1.0 fallback) | Trivy | master / next release | Tested | Verified by the manual E2E workflow: webhook secret auth, failure/success paths, and JSON/SARIF report assertions. |
| `v2.15.5` | `/api/v2.0` | `application/vnd.security.vulnerability.report; version=1.1` | Trivy | master / next release | Tested | Verified by the manual E2E workflow: webhook secret auth, failure/success paths, and JSON/SARIF report assertions. |
| `v2.14.6` | `/api/v2.0` | v1.1 (legacy v1.0 fallback) | Trivy | master / next release | Tested | Verified by the manual E2E workflow: webhook secret auth, failure/success paths, and JSON/SARIF report assertions. |
| `v2.13.6` | `/api/v2.0` | v1.1 (legacy v1.0 fallback) | Trivy | master / next release | Tested | Verified by the manual E2E workflow: webhook secret auth, failure/success paths, and JSON/SARIF report assertions. |
| `v2.0` – `v2.12.x` | `/api/v2.0` | v1.0 (legacy) / v1.1 | Trivy or compatible | master / next release | Expected | Legacy v1.0 artifact, vulnerability, and webhook payloads are covered by contract fixtures; not E2E tested. |
| `v1.x` | v1 API | N/A | N/A | any | Unsupported | Harbor 1.x does not provide the v2.0 API used by this plugin. |

### API assumptions

- The configured **Base URL** must include `/api/v2.0`, for example
  `https://harbor.example.com/api/v2.0`.
- Artifact lookup sends `with_scan_overview=true` and reads the vulnerability report summary from
  the `scan_overview` map. Both
  `application/vnd.security.vulnerability.report; version=1.1` and
  `application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0` are supported; v1.1 is
  preferred when both are present.
- Vulnerability details are fetched from the artifact `additions/vulnerabilities` endpoint with
  `X-Accept-Vulnerabilities` advertising both MIME types. Harbor versions that do not expose an
  `addition_links.vulnerabilities` link still produce a summary report without individual
  findings.
- Projects must enable automatic scanning (or trigger scans manually) and configure a Harbor
  webhook policy for `SCANNING_COMPLETED` events if the pipeline should wait for a webhook.

## Installation

1. Install **Harbor** from the Jenkins Plugin Manager (`Manage Jenkins` → `Plugins` → `Available
   plugins`) or download the latest `.hpi` from the
   [plugin page](https://plugins.jenkins.io/harbor/) and upload it under `Advanced settings`.
2. Restart Jenkins if prompted.
3. Configure a Harbor server in `Manage Jenkins` → `System` → `Harbor`.

## Configuration

### Credentials

Create the following credentials under `Manage Jenkins` → `Credentials`:

| Credential type | Suggested ID | Used for |
| --- | --- | --- |
| Username with password | `harbor_credentials` | Harbor REST API authentication. A Harbor robot account with read access to the project is recommended. |
| Secret text | `harbor_webhook_secret` | Shared secret configured on the Harbor project webhook target (optional, strongly recommended). |

### Global configuration

On `Manage Jenkins` → `System` → `Harbor` you can set:

| Field | Default | Description |
| --- | --- | --- |
| **Default acceptable severity** | `High` | Global threshold applied when neither the Pipeline step nor the Harbor server overrides it. |
| **Harbor Servers** | empty | One or more named Harbor server records. |

![Global Harbor configuration](docs/images/add-harbor-server.png)

Each Harbor server record has the following fields:

| Field | Required | Default | Description |
| --- | --- | --- | --- |
| **Name** | yes | — | Unique name used by the `server` argument of `waitForHarborWebHook`. |
| **Base URL** | yes | — | Harbor API base URL including `/api/v2.0`, for example `https://harbor.example.com/api/v2.0`. |
| **Webhook Secret** | no | — | Secret text credential used to verify Harbor webhook deliveries to Jenkins. See [Webhook setup](#webhook-setup). |
| **Default acceptable severity** | no | use global | Optional per-server threshold override. |
| **Disable Https Certificate Check** | no | `false` | Opt-in insecure compatibility option: disables TLS certificate and hostname verification for Harbor API requests. Do not enable in production. |
| **Debug Logging** | no | `false` | Logs only the HTTP request line and response status. Authorization headers and response bodies are never logged. |

### Acceptable severity policy

The effective threshold is resolved in this order:

1. Pipeline step `severity`
2. Harbor server **Default acceptable severity**
3. Global **Default acceptable severity** (defaults to `High`)

Severity ordering is `None` < `Negligible` < `Low` < `Medium` < `High` < `Critical`. A scan is
considered a risk when its highest severity is **at or above** the effective threshold.

Special cases:

- `None` (no vulnerabilities found) always passes.
- `Unknown` fails safe and is treated as a risk.
- A threshold of `None` or `Unknown` treats every real finding as a risk.
- Unfixed vulnerabilities are evaluated by severity like any other vulnerability.
- When `abortPipeline` is `false`, a risky scan does not fail the build; the build report records
  `PASSED_WITH_FINDINGS`.

The effective threshold and its source (`pipeline step`, `server default`, or `global default`)
are written to the build log and included in the scan report.

## Pipeline usage

Use the Pipeline Snippet Generator (`Pipeline Syntax` → `Snippet Generator` → `waitForHarborWebHook`)
to generate the step. The historical step name and capitalization
`waitForHarborWebHook` are kept for backward compatibility.

```groovy
node {
    sh '''
        docker build -t harbor.example.com/beijing/hello-world:latest .
        docker push harbor.example.com/beijing/hello-world:latest
    '''

    waitForHarborWebHook(
        server: 'Harbor Example',
        credentialsId: 'harbor_credentials',
        fullImageName: 'harbor.example.com/beijing/hello-world:latest',
        severity: 'High',
        timeout: '30m',
        abortPipeline: true
    )
}
```

### Step reference

| Parameter | Required | Default | Description |
| --- | --- | --- | --- |
| `server` | yes | — | Name of a Harbor server configured in global settings. |
| `credentialsId` | yes | — | Jenkins Username with password credential used for Harbor API requests. |
| `fullImageName` | no | auto-detect | Full image reference pushed to Harbor, for example `harbor.example.com/team/repo:tag`. Supports registry ports, nested repository paths, and digest references. When omitted, the plugin extracts the image name and digest from recent Docker BuildKit push output in the build console. |
| `severity` | no | server/global | Acceptable severity threshold: `Critical`, `High`, `Medium`, `Low`, or `Negligible`. When omitted, the Harbor server default and then the global default are used. |
| `timeout` | no | `1h` | Maximum time to wait for the scan/webhook. Accepts values such as `30s`, `5m`, `1h`, `1h30m`, `1d`; a bare number is interpreted as minutes. |
| `abortPipeline` | no | `true` | When `true`, the build fails with an `AbortException` if the highest severity is at or above the threshold. When `false`, the build continues and the report records `PASSED_WITH_FINDINGS`. |

If the build console does not contain usable Docker push output and `fullImageName` is omitted,
supply `fullImageName` explicitly (the step will run `docker inspect` against it to resolve the
digest). The build fails with a clear message if the image reference or digest cannot be resolved.

## Webhook setup

The step first checks the Harbor API for an existing scan result. If the scan is still pending it
pauses the pipeline and waits for Harbor to deliver a `SCANNING_COMPLETED` webhook to Jenkins.

1. In Harbor, open the project → **Webhooks** → **New Webhook**.
2. Choose the **HTTP** endpoint type.
3. Set the endpoint URL to:

   ```text
   http://<jenkins-url>/harbor-webhook/
   ```

   Keep the trailing slash. If Harbor strips the trailing slash, add a query string such as
   `http://<jenkins-url>/harbor-webhook/?harbor=1` so the POST target keeps the slash.
4. Select the `SCANNING_COMPLETED` event (Default payload format).
5. Set the **Auth Header** to `Bearer <secret>` where `<secret>` is the value of the Jenkins
   Secret text credential selected as **Webhook Secret** on the Harbor server configuration.

The plugin accepts the shared secret in either the `Authorization` header (with or without a
`Bearer ` prefix) or the `X-Harbor-Webhook-Token` header. Secrets are compared using
constant-time hashing and are never logged.

### Webhook authentication behavior

- If **no** Harbor server has a **Webhook Secret** configured, webhook requests are accepted
  without authentication for backward compatibility and a one-time warning is logged.
- As soon as **at least one** Harbor server configures a **Webhook Secret**, every webhook
  delivery must present a secret matching one of the configured credentials; otherwise the
  endpoint returns HTTP `401`.
- If a configured secret credential cannot be resolved, requests are rejected until the credential
  is fixed.
- Malformed or incomplete payloads return HTTP `400`; payloads larger than 1 MiB return HTTP
  `413`. Valid deliveries return HTTP `200`.
- One webhook endpoint serves all jobs. Events are cached for up to two hours by image digest and
  multiple resources in a single event are aggregated before the build decision is made.

Configure the same webhook secret on every Harbor server that notifies this Jenkins instance, or
remove unused server records with secrets.

## Scan reports

Every terminal outcome (pass, threshold failure, scan error, or timeout) attaches a
`HarborScanReportAction` to the build. It is available in three forms:

| Location | Description |
| --- | --- |
| Build page → **Harbor Scan Report** | Human-readable summary, severity counts, findings, and a link to the Harbor artifact. |
| `.../harbor-scan-report/api/json` | Jenkins remote API export of the action (`@ExportedBean`). |
| `.../harbor-scan-report/json` | Stable JSON report document with full metadata and stored findings. |
| `.../harbor-scan-report/sarif` | SARIF 2.1.0 report consumable by GitHub code scanning, DefectDojo, and other SARIF tools. |

The JSON report includes server, image reference and digest, scanner name/vendor/version, scan
status and report ID, timestamps and duration, overall severity, vulnerability totals/counts by
severity, fixable count, effective threshold and source, decision, Harbor artifact URL, bounded
findings (up to 200, with `findingsTruncated`), and a message when applicable. Decisions are
`PASSED`, `PASSED_WITH_FINDINGS`, `FAILED`, `ERROR`, and `TIMED_OUT`.

Reports never contain credentials, authorization headers, or raw Harbor API response bodies.

## Security notes

- **Webhook secret validation** is implemented and covered by unit and `JenkinsRule` pipeline
  tests. Leaving the secret empty is supported only for backward compatibility and logs a warning.
- **`skipTlsVerify`** / **Disable Https Certificate Check** is an explicitly opt-in insecure
  compatibility option. Prefer importing the Harbor CA certificate into the Jenkins controller
  trust store instead.
- **Debug logging** uses HTTP BASIC-level logging only. Harbor API bodies, authorization headers,
  webhook payloads, and configured secrets are not written to logs.
- Harbor credentials should be least-privilege robot accounts with read access to the relevant
  projects.
- Never report security vulnerabilities in public issues. Follow the
  [Jenkins security reporting process](https://www.jenkins.io/security/#reporting-vulnerabilities).

## Troubleshooting

| Symptom | Likely cause / fix |
| --- | --- |
| Build stays paused and fails with `Timed out waiting for Harbor scan result` | Scanning is disabled for the project, the webhook policy is missing or points to the wrong URL, or the webhook request was rejected. Check the Harbor project webhook delivery log and the Jenkins system log; increase `timeout` if scans are slow. |
| Harbor webhook deliveries receive `401` | A webhook secret is configured on a Harbor server record, but the request token is missing or does not match a configured Secret text credential. Verify the Harbor target **Auth Header** and the credential selected as **Webhook Secret**. |
| Harbor webhook deliveries receive `400` | The payload is not a valid Harbor `SCANNING_COMPLETED` event or is missing the repository/resources/digest fields. Verify the Harbor webhook payload format is **Default**. |
| Harbor webhook deliveries receive `413` | The payload exceeded the 1 MiB limit. |
| `Cannot resolve image name or digest` | Provide `fullImageName` explicitly or ensure the build console contains Docker BuildKit naming/digest output. |
| HTTP 404 from Harbor API | The Harbor **Base URL** is missing `/api/v2.0`, or the credential cannot read the project/repository. |
| TLS handshake errors with a private CA | Import the Harbor CA certificate into the Jenkins trust store. Use **Disable Https Certificate Check** only as a temporary opt-in workaround. |
| Scan summary has no findings list | The Harbor version or artifact does not expose `addition_links.vulnerabilities`, or the additions endpoint returned an error. The summary still reports totals and the decision. |

## Development and documentation

- [Architecture](docs/ARCHITECTURE.md) — layers, data flow, CPS/serialization constraints.
- [Testing](docs/TESTING.md) — unit, MockWebServer, `JenkinsRule`, contract fixtures, and E2E matrix.
- [Development](docs/DEVELOPMENT.md) — local Jenkins, IDE, Harbor setup, and release process.
- [Contributing](CONTRIBUTING.md) — build, formatting, issue and PR conventions.
- [Roadmap](ROADMAP.md) — architecture review and milestone history.

## Contributing

Contributions are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) for build/test commands and
pull request expectations. PR titles are used for release notes, so use a descriptive
Conventional Commit style title such as `fix(webhook): validate configured webhook secret`.

## License

Licensed under MIT, see [LICENSE.md](LICENSE.md).

## Acknowledgments

- [Harbor](https://goharbor.io/) for the open-source artifact registry and vulnerability scanning.
- [Jenkins SonarQube Plugin](https://github.com/jenkinsci/sonarqube-plugin) for inspiration on
  plugin structure and Jenkins conventions.
