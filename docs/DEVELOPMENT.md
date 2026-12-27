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

## Jelly localization

Jelly views use sibling resource bundles. For
`src/main/resources/io/jenkins/plugins/harbor/configuration/HarborServer/config.jelly`, add the
default English bundle `config.properties` beside it and locale variants such as
`config_fr.properties` or `config_zh_CN.properties` using Jenkins' locale suffix convention.

- Use symbolic camelCase keys such as `defaultWaitingBehavior` or `vulnerabilities`; do not use
  English text as the key. Every key referenced by the view must exist in the default English
  bundle.
- Locale bundles need to override only translated keys. Missing keys fall back to the default
  English bundle; do not add placeholder entries with empty values.
- Keep existing English meaning, URLs, Pipeline arguments, JSON/SARIF/API field names, enum
  values, credential IDs, and technical tokens (`Bearer`, `X-Harbor-Webhook-Token`, `sha256`)
  unchanged. Only translate user-visible labels and prose.
- Parameterized messages use Jenkins `MessageFormat` placeholders such as `{0}` and `{1}` with
  Jelly syntax `${%key(arg)}`. In properties files, double literal single quotes (`''`) so
  `MessageFormat` renders one apostrophe.
- Message values may contain simple HTML formatting such as `<code>`, `<em>`, or links. Keep the
  markup balanced, escape literal `<` and `>` as `&lt;`/`&gt;` in property values, and avoid
  splitting a sentence across multiple keys so spacing and grammar remain translatable.
- Help HTML is a separate resource type: default files stay `help-<field>.html`, localized
  variants use `help-<field>_<locale>.html`, and English remains the fallback. Java-side UI
  strings (display names, `ListBoxModel` options, `FormValidation` messages) are out of scope for
  the Jelly localization bundles and should be handled in a separate change.

Verify localization with `mvn test -Dtest=JellyLocalizationTest,WaitForHarborWebhookStepTest`,
then run `mvn spotless:apply` and `mvn clean verify`. To check a locale manually, run
`mvn hpi:run` and request the page with an `Accept-Language` header or configure the user's
language in Jenkins.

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
3. In Harbor, create a project with auto-scan enabled and a webhook policy that subscribes to
   `SCANNING_COMPLETED`, `SCANNING_FAILED`, and `SCANNING_STOPPED`, pointing to
   `http://<jenkins-host>/harbor-webhook/` with Auth Header `Bearer <secret>`.
4. Run `src/test/pipeline/Jenkinsfile.groovy` (failure path with `nginx:1.14` and threshold
   `Medium`) or `src/test/pipeline/Jenkinsfile.success.groovy` (success path with a `scratch`
   image and threshold `High`) as a Pipeline job. These fixtures expect:
   - registry host `harbor.example.com`,
   - credential ID `harbor_credentials`,
   - Harbor server name `Harbor Example`.

## Local E2E environment (Makefile)

For a repeatable local Harbor + Jenkins environment, use the Makefile targets. The bootstrap is
idempotent and safe to rerun after `make clean-env` or `make distclean`:

```bash
make e2e-up       # one command: build HPI/image, ensure Harbor + CA trust, start Jenkins, wire, configure
make e2e-down     # stop the local E2E runtime (Harbor + Jenkins; keeps data and images)
make e2e-run      # trigger the e2e and e2e-success sample pipelines
make e2e-status   # show the last build result for both jobs
make e2e-reset    # stop/remove Harbor and e2e Jenkins state
make distclean    # remove build output, images, network, and Harbor containers/volumes (keeps ~/harbor installer)
```

`make e2e-up` runs the steps in dependency order:

1. Build the plugin HPI and the `harbor-e2e-jenkins` Docker image.
2. Ensure Harbor is installed and running, with the self-signed certificate in
   `$(HARBOR_HOME)/harbor.crt` synced to Colima's
   `/etc/docker/certs.d/harbor.example.com/ca.crt` and `/usr/local/share/ca-certificates/harbor.crt`
   (followed by `update-ca-certificates`). If the certificate changes, the target restarts the
   Colima Docker daemon automatically and restores Harbor; the certificate is preserved across
   reinstalls.
3. Create the `harbor-e2e` network, start a fresh Jenkins container, and attach Harbor's nginx and
   Jenkins to the networks used for registry DNS and webhook delivery.
4. Create the Harbor project/webhook and configure Jenkins credentials, server, and jobs.

`harbor-install` skips downloading/extracting/reinstalling when the requested Harbor version is
already installed and preserves existing certificates and data. `jenkins-build` is only required
after plugin code changes; `e2e-up` runs it for you.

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
