# Development

## Prerequisites

- JDK 21 or 25 (the Maven Enforcer rule fails fast below JDK 21; per the [Jenkins Java support
  policy](https://www.jenkins.io/doc/book/platform-information/support-policy-java/), Java 17 ended
  with the final LTS 2.541.3).
- Maven 3.x (the Maven wrapper is not bundled; use a system Maven).
- Network access to `repo.jenkins-ci.org` for the Jenkins plugin parent POM, BOM, and dependencies.
- Docker (optional, only for the E2E workflow or a local Harbor).

## Build and run Jenkins locally

```bash
mvn clean verify
mvn hpi:run
```

`mvn hpi:run` starts a disposable Jenkins at <http://localhost:8080/jenkins/> with the plugin
installed and hot-reloaded from `target/classes`. Stop it with Ctrl-C. The development Jenkins
stores its home under `target/jenkins-home` (wiped on clean builds).

Code formatting is enforced by Spotless:

```bash
mvn spotless:apply
mvn spotless:check
```

## IDE setup

Import the project as a Maven project in IntelliJ IDEA or Eclipse. Use JDK 21 and enable
annotation processing if prompted. The Jenkins plugin parent POM configures the local Jenkins
dependency repository (`~/.m2/repository`) so `JenkinsRule` can locate the Jenkins war.

## Local configuration for manual testing

1. Create credentials in Jenkins:
   - `harbor_credentials` — Username with password (Harbor robot account or `admin`).
   - `harbor_webhook_secret` — Secret text (shared webhook secret).
2. Open `Manage Jenkins` → `System` → `Harbor`:
   - Set **Default acceptable severity** (default `High`).
   - Add a Harbor server:
     - Name: `Harbor Example`
     - Base URL: `https://<harbor-host>/api/v2.0`
     - Webhook Secret: `harbor_webhook_secret`
     - Default acceptable severity: optional override
     - Disable Https Certificate Check: only for self-signed certificates in a test lab
3. In Harbor, create a project with auto-scan enabled and a webhook policy for
   `SCANNING_COMPLETED` pointing to `http://<jenkins-host>/harbor-webhook/` with Auth Header
   `Bearer <secret>`.
4. Run `src/test/pipeline/Jenkinsfile.groovy` (failure path with `nginx:1.14` and threshold
   `Medium`) or `src/test/pipeline/Jenkinsfile.success.groovy` (success path with a `scratch`
   image and threshold `High`) as a Pipeline job. These fixtures expect:
   - registry host `harbor.example.com`,
   - credential ID `harbor_credentials`,
   - Harbor server name `Harbor Example`.

## Disposable Harbor with Docker

A quick local Harbor for pipeline testing:

```bash
curl -sSL -o harbor.tgz \
  "https://github.com/goharbor/harbor/releases/download/v2.15.5/harbor-offline-installer-v2.15.5.tgz"
tar xzf harbor.tgz && cd harbor
cp harbor.yml.tmpl harbor.yml
# edit hostname, https certificate/key (use a self-signed cert for hostname harbor.example.com)
./install.sh --with-trivy
```

The E2E workflow (`.github/workflows/e2e.yaml`, manual or weekly scheduled) automates this
setup, including Docker network/DNS wiring, webhook policy creation, and report assertions. See
[docs/TESTING.md](TESTING.md#e2e-workflow).

## Releasing

Understanding of the release process is handled by the Jenkins infrastructure CD workflow
(`.github/workflows/cd.yaml`), which calls `jenkins-infra/github-reusable-workflows` Maven CD.
Maintainers trigger the release; contributors should:

- Keep `pom.xml` dependency versions managed through the Jenkins BOM/parent POM.
- Keep `README.md` and inline help in sync with user-visible changes.
- Title pull requests accurately because PR titles are used for release notes.
- Never commit or push automatically; maintainers review and release manually.
