# Harbor Plugin

[![Jenkins Plugin](https://img.shields.io/jenkins/plugin/v/harbor?label=plugin%20version)](https://plugins.jenkins.io/harbor/)
[![Jenkins Plugin Installs](https://img.shields.io/jenkins/plugin/i/harbor?color=blue)](https://plugins.jenkins.io/harbor/)
[![Build Status](https://ci.jenkins.io/buildStatus/icon?job=Plugins%2Fharbor-plugin%2Fmaster)](https://ci.jenkins.io/job/Plugins/job/harbor-plugin/job/master/)
[![Jenkins](https://img.shields.io/badge/Jenkins-2.580.3%2B-blue)](https://www.jenkins.io/)
[![License](https://img.shields.io/github/license/jenkinsci/harbor-plugin)](LICENSE.md)

The Harbor Plugin integrates Jenkins Pipelines with [Harbor](https://goharbor.io/) image
vulnerability scanning. It waits for Harbor to finish scanning a pushed container image, applies
an acceptable severity threshold, fails (or continues) the build, and records a structured scan
report on the build.

## How it works

1. Your Pipeline builds and pushes a container image to Harbor.
2. `waitForHarborWebHook` resolves the image reference and waits for Harbor to finish scanning,
   using a webhook, a cached scan result, or polling (bounded by `timeout`).
3. The plugin compares the scan result with the configured severity threshold and fails or
   continues the build accordingly.
4. The scan summary is printed to the console and a structured report is attached to the build
   (build page, JSON, and SARIF).

![Harbor Scan Report attached to a Jenkins build](docs/scan-report.png)

*Example Harbor Scan Report attached to a build (sample scan data): decision, severity summary,
findings, and machine-readable JSON/SARIF links.*

For the internal architecture and the detailed workflow diagram, see
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Features

- Wait for Harbor scan results through a Harbor project webhook, a cached scan result, or a
  configurable polling fallback while paused.
- Authenticate Harbor webhook deliveries with a Jenkins Secret text credential.
- Retry transient Harbor API failures (HTTP 429/5xx, IO/timeouts) with bounded backoff.
- Configurable acceptable severity threshold at the global, Harbor server, and Pipeline step
  levels, with a clear precedence order.
- Bounded wait timeout so a missing scan or misconfigured webhook cannot hang a build forever.
- Support for Harbor v1.1 and legacy v1.0 vulnerability report MIME types.
- Persisted build report (`HarborScanReportAction`) with a build page, Jenkins remote API,
  stable JSON export, and SARIF 2.1.0 export.
- Automatic image name/digest extraction from Docker BuildKit console output, explicit
  `fullImageName` resolution through `docker inspect`, or an explicit `imageDigest` that skips
  `docker inspect`.

## Requirements

- Jenkins **2.580.3 or later** (per the [Jenkins Java support policy](https://www.jenkins.io/doc/book/platform-information/support-policy-java/), Java 21 is supported until September 2027 and Java 17 ended with the final LTS 2.541.3). Controllers still on Java 17 should follow the [Java 21 upgrade guide](https://www.jenkins.io/doc/book/platform-information/upgrade-java-to-21/) first.
- Java 21 or 25 to build the plugin.
- A Harbor **2.x** server reachable from the Jenkins controller, with Harbor's vulnerability
  scanner (for example Trivy) enabled for the project.
- Jenkins Credentials Plugin and Plain Credentials Plugin (installed automatically as plugin
  dependencies).

## Harbor compatibility

Harbor 1.x is **not supported**. The plugin uses the Harbor `/api/v2.0` REST API and expects
`scan_overview` to be returned when artifacts are requested with `with_scan_overview=true`.

The following versions are verified by the E2E workflow (`.github/workflows/e2e.yaml`,
runnable manually or on the weekly schedule) on 2026-12-21, including webhook secret auth,
failure/success paths, and JSON/SARIF report assertions.

| Harbor version | Status | Notes |
| --- | --- | --- |
| `v2.13.6` – `v2.16.0` | Tested | E2E matrix covers `v2.13.6`, `v2.14.6`, `v2.15.5`, `v2.16.0` |
| `v2.0` – `v2.12.x` | Expected | Legacy v1.0 report/webhook payloads covered by contract fixtures; not E2E tested |
| `v1.x` | Unsupported | No `/api/v2.0` API |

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
  findings. The endpoint returns a single report (Harbor does not expose pagination for this
  addition); responses are capped at 10 MiB to bound controller memory and stored findings are
  truncated to 200 with `findingsTruncated`.
- Projects must enable automatic scanning (or trigger scans manually) and configure a Harbor
  webhook policy for all terminal scan events (`SCANNING_COMPLETED`, `SCANNING_FAILED`, and
  `SCANNING_STOPPED`) if the pipeline should wait for a webhook. Failed and stopped events
  represent terminal scan outcomes; completed events carry the result used for severity evaluation.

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
| **Default timeout** | `1h` | Global default maximum wait time for a scan result, used when the Pipeline step does not set `timeout`. |
| **Default poll interval** | `30s` | Global default polling interval while waiting, used when the Pipeline step does not set `pollInterval`. Set to `0` to disable polling globally. |
| **Default acceptable severity** | `High` | Global threshold applied when neither the Pipeline step nor the Harbor server overrides it. |
| **Require webhook secret** | `false` | When enabled, webhook deliveries are rejected with `401` unless a matching Webhook Secret is configured on a Harbor server and presented. Enable in production after configuring webhook secrets. |
| **Harbor Servers** | empty | One or more named Harbor server records. |

Each Harbor server record has the following fields:

| Field | Required | Default | Description |
| --- | --- | --- | --- |
| **Name** | yes | — | Unique name used by the `server` argument of `waitForHarborWebHook`. |
| **Base URL** | yes | — | Harbor API base URL including `/api/v2.0`, for example `https://harbor.example.com/api/v2.0`. |
| **Webhook Secret** | no | — | Secret text credential used to verify Harbor webhook deliveries to Jenkins. See [Webhook setup](#webhook-setup). |
| **Default acceptable severity** | no | use global | Optional per-server threshold override. |
| **Timeout** | no | use global | Optional per-server maximum wait time for a scan result. |
| **Poll Interval** | no | use global | Optional per-server polling interval while a build is paused waiting for a scan. |
| **Abort Pipeline** | no | `true` | The form offers built-in default, abort, and continue. The default aborts at the threshold. A step-level `abortPipeline` argument overrides this setting. |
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

### Permissions

Managing the Harbor global configuration (global severity, timeout, poll interval, webhook-secret
requirement, and the Harbor server list) requires the **Extend Harbor Configuration** permission
(`io.jenkins.plugins.harbor.security.HarborPermissions/ExtendHarborConfiguration`). The permission
is implied by `Overall/Administer`, so administrators are unaffected. With a matrix or role-based
authorization strategy you can grant it to a dedicated group so that Harbor server records can be
managed without Overall/Administer.

### Configuration change history

The global configuration page keeps a bounded audit trail (newest first, most recent 100 entries)
of security-relevant changes: global severity, timeout, poll interval, require-webhook-secret, and
per-server base URL, webhook secret credential ID, TLS verification and debug logging policy,
severity threshold, timeout, poll interval, abort policy, and added/removed/renamed Harbor server
records. Each entry records the timestamp, the acting user, and a summary of the change. Base URL
credentials and query/fragment data are redacted, and webhook secret values are never recorded (only
the credential ID). The trail is persisted as part of the Jenkins global configuration, so it
survives controller restarts, but it may be reset if the configuration data is removed, recreated,
or restored from a backup/snapshot. For centralized or durable auditing beyond the plugin
configuration, use Jenkins' [audit trail](https://plugins.jenkins.io/audit_trail/) ecosystem or
Configuration as Code (below).

### Configuration as Code (JCasC)

The plugin publishes `@Symbol("harbor")`, so all settings can be managed declaratively:

```yaml
unclassified:
  harbor:
    severity: High
    timeout: 1h
    pollInterval: 30s
    requireWebhookSecret: true
    servers:
      - name: Harbor Example
        baseUrl: https://harbor.example.com/api/v2.0
        webhookSecretId: harbor_webhook_secret
        # severity: HIGH            # optional per-server threshold override
        # timeout: 30m             # optional per-server wait bound
        # pollInterval: 15s        # optional per-server poll interval
        # abortPipeline: true      # optional per-server abort policy
        # skipTlsVerify: false     # opt-in insecure TLS compatibility
        # debugLogging: false       # logs request line and status only
```

Field names match the form fields on the global configuration page; see
`src/test/resources/io/jenkins/plugins/harbor/configuration/harbor-jcasc.yml` for a tested
round-trip fixture.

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
| `imageDigest` | no | — | Optional explicit digest in the form `sha256:<64 hex characters>`. When set, the plugin skips `docker inspect` and queries Harbor with this digest. |
| `severity` | no | server/global | Acceptable severity threshold: `Critical`, `High`, `Medium`, `Low`, or `Negligible`. When omitted, the Harbor server default and then the global default are used. The form offers the configured default plus an explicit severity; `severity` remains the canonical Pipeline argument. Do not also supply the form property `severityChoice`, since the last setter applied wins. |
| `timeout` | no | server, then global (`1h`) | Maximum time to wait for the scan/webhook. Accepts values such as `30s`, `5m`, `1h`, `1h30m`, `1d`; a bare number is interpreted as minutes. Omitting the argument falls back to the Harbor server record, then the global default. |
| `pollInterval` | no | server, then global (`30s`) | How often to re-query Harbor for scan status while paused waiting for a scan or webhook. Accepts the same duration formats as `timeout`. Omitting the argument falls back to the Harbor server record, then the global default; set to `0` to disable polling for this step. |
| `abortPipeline` | no | server, then `true` | When `true`, the build fails with an `AbortException` if the highest severity is at or above the threshold. When `false`, the build continues and the report records `PASSED_WITH_FINDINGS`. Omitting the argument falls back to the Harbor server record, then `true`. The form offers server default, abort, and continue. The Boolean `abortPipeline` remains the canonical Pipeline argument. Do not also supply the form property `abortPipelineChoice`, since the last setter applied wins. |

If the build console does not contain usable Docker push output and `fullImageName` is omitted,
supply `fullImageName` explicitly (the step will run `docker inspect` against it to resolve the
digest) or provide `imageDigest`. The build fails with a clear message if the image reference or
digest cannot be resolved.

A build that waits for a scan logs the step progress, a console summary, and the final decision, for example:

```text
Checking scan status of Harbor artifact 'harbor.example.com/beijing/alpine-test:1' on server 'Harbor Example'
Using acceptable severity threshold 'Medium' (pipeline step)
Harbor artifact 'harbor.example.com/beijing/alpine-test:1' scan completed. Severity is Critical
----- Harbor Scan Summary -----
Image:           harbor.example.com/beijing/alpine-test:1 (sha256:...)
Scanner:         Trivy v0.76.2
Overall severity: Critical
Vulnerabilities:  12 total, 5 fixable - Critical: 3, High: 4, Medium: 5, Low: 0, Negligible: 0, Unknown: 0
Threshold:        Medium (pipeline step)
Result:           FAILED - pipeline aborted: vulnerabilities at or above the acceptable severity threshold
Harbor:           https://harbor.example.com/harbor/projects/beijing/repositories/alpine-test
-----------------------------
Harbor scan failed the security policy for 'harbor.example.com/beijing/alpine-test:1': found 3 Critical, 4 High at or above the acceptable severity threshold - acceptable severity threshold: Medium (pipeline step). Fix the image vulnerabilities or adjust the acceptable severity threshold (pipeline step, Harbor server, or global configuration). Details: https://harbor.example.com/harbor/projects/beijing/repositories/alpine-test
```

## Webhook setup

The step first checks the Harbor API for an existing scan result. Transient Harbor API failures
(HTTP 429/5xx and IO/timeouts) are retried with bounded backoff before failing the build. If the
scan is still pending the pipeline pauses and waits for Harbor to deliver a
terminal scan webhook (`SCANNING_COMPLETED`, `SCANNING_FAILED`, or `SCANNING_STOPPED`) to Jenkins.
While paused, the step also re-queries Harbor every
`pollInterval` (default `30s`) so a lost or misconfigured webhook does not hang the build until
`timeout`. A blank `pollInterval` inherits the Harbor server setting, then the
global default; set it explicitly to `0` to disable polling.

1. In Harbor, open the project → **Webhooks** → **New Webhook**.
2. Choose the **HTTP** endpoint type.
3. Set the endpoint URL to:

   ```text
   http://<jenkins-url>/harbor-webhook/
   ```

   Keep the trailing slash. If Harbor strips the trailing slash, add a query string such as
   `http://<jenkins-url>/harbor-webhook/?harbor=1` so the POST target keeps the slash.
4. Subscribe to all three terminal scan events: `SCANNING_COMPLETED`, `SCANNING_FAILED`, and
   `SCANNING_STOPPED` (Default payload format).
5. Set the **Auth Header** to `Bearer <secret>` where `<secret>` is the value of the Jenkins
   Secret text credential selected as **Webhook Secret** on the Harbor server configuration.

Webhook authentication is recommended but optional: enable it for Internet-facing or shared Jenkins
installations once each Harbor server has a Webhook Secret credential configured. Deployments on
trusted enterprise networks may choose to leave it disabled, after assessing deployment exposure.

The plugin accepts the shared secret in either the `Authorization` header (with or without a
`Bearer ` prefix) or the `X-Harbor-Webhook-Token` header. Secrets are compared using
constant-time hashing and are never logged.

### Webhook authentication behavior

- If **no** Harbor server has a **Webhook Secret** configured and **Require webhook secret** is
  disabled (the default for backward compatibility), webhook requests are accepted without
  authentication and a one-time warning is logged.
- If **Require webhook secret** is enabled, requests are rejected with HTTP `401` until at least
  one Harbor server configures a Webhook Secret credential; the configuration form refuses to
  save that combination.
- As soon as **at least one** Harbor server configures a **Webhook Secret**, every webhook
  delivery must present a secret matching one of the configured credentials; otherwise the
  endpoint returns HTTP `401`.
- If a configured secret credential cannot be resolved, requests are rejected until the credential
  is fixed.
- Requests are rate limited per remote host (600 requests/minute by default); exceeding the limit
  returns HTTP `429`. The limiter tracks up to 4,096 source keys. When capacity is reached,
  expired entries are removed first, followed by the least recently used entry if necessary,
  without resetting other sources' counters.
  When Jenkins is behind a reverse proxy, requests may share the proxy's remote address and
  therefore the same rate-limit bucket. The limiter uses the remote host reported by the
  servlet request and does not independently interpret forwarded IP headers.
- Malformed or incomplete payloads return HTTP `400`; payloads larger than 1 MiB return HTTP
  `413`. Valid deliveries return HTTP `200`.
- One webhook endpoint serves all jobs. Events are cached for up to two hours by image digest,
  bounded to 10,000 entries, and invalidated once a terminal scan report is recorded. Multiple
  resources in a single event are aggregated before the build decision is made.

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
| `.../harbor-scan-report/sarif` | SARIF 2.1.0 report consumable by GitHub code scanning, DefectDojo, Warnings NG analysis-model, and other SARIF tools. The generated document is validated against the official SARIF 2.1.0 schema in tests. |

The JSON report includes server, image reference and digest, scanner name/vendor/version, scan
status and report ID, timestamps and duration, overall severity, vulnerability totals/counts by
severity, fixable count, effective threshold and source, decision, Harbor artifact URL, bounded
findings (up to 200, with `findingsTruncated`), and a message when applicable. Decisions are
`PASSED`, `PASSED_WITH_FINDINGS`, `FAILED`, `ERROR`, and `TIMED_OUT`.

Reports never contain credentials, authorization headers, or raw Harbor API response bodies.

The `@ExportedBean` action, JSON endpoint, and SARIF document are the supported downstream
contracts. Optional native Checks API (`checks-api`) and Warnings NG integrations are intentionally
not hard dependencies; see [Architecture](docs/ARCHITECTURE.md#optional-downstream-integrations)
for the integration decision.

## Security notes

- **Webhook secret validation** is implemented and covered by unit and `JenkinsRule` pipeline
  tests. Enable **Require webhook secret** in production; leaving it disabled with no secret is
  supported only for backward compatibility and logs a warning.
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
| Build stays paused and fails with `Timed out waiting for Harbor scan result` | Scanning is disabled for the project, the webhook policy is missing or points to the wrong URL, the webhook request was rejected, or polling is disabled (`pollInterval` is explicitly `0`) and the webhook never arrived. When Harbor has no scan overview for the artifact the build log now explains why (project auto-scan setting, artifact URL, and the manual scan trigger API); re-pushing an unchanged digest/tag does not trigger a new Harbor scan. Check the Harbor project webhook delivery log and the Jenkins system log; increase `timeout` if scans are slow. |
| Harbor webhook deliveries receive `401` | A webhook secret is configured on a Harbor server record, but the request token is missing or does not match a configured Secret text credential. Verify the Harbor target **Auth Header** and the credential selected as **Webhook Secret**. |
| Harbor webhook deliveries receive `400` | The payload is not a valid terminal scan event (`SCANNING_COMPLETED`, `SCANNING_FAILED`, or `SCANNING_STOPPED`) or is missing the repository/resources/digest fields. Verify the Harbor webhook payload format is **Default**. |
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
