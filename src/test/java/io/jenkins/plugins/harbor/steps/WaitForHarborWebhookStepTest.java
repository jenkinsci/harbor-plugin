package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import hudson.util.Secret;
import io.jenkins.plugins.harbor.action.HarborScanReportAction;
import io.jenkins.plugins.harbor.action.HarborWebHookAction;
import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * End-to-end pipeline tests that run a real Jenkins instance in-process (no Docker, no real Harbor):
 * the waitForHarborWebHook pipeline step talks to a MockWebServer standing in for the Harbor API,
 * and webhook events are delivered by posting to the plugin's harbor-webhook endpoint.
 */
@WithJenkins
public class WaitForHarborWebhookStepTest {

    private static final String DIGEST = "sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6";
    private static final String MIME_TYPE_V11 = "application/vnd.security.vulnerability.report; version=1.1";

    private JenkinsRule jenkins;
    private MockWebServer server;
    private int jobCounter;

    @BeforeEach
    public void setUp(JenkinsRule jenkins) throws Exception {
        this.jenkins = jenkins;
        // The webhook event cache is static JVM-wide state; clear it so cached events from a
        // previous test never leak into the next one.
        io.jenkins.plugins.harbor.action.HarborWebHookAction.getEventCache().invalidateAll();

        server = new MockWebServer();
        server.start();

        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        configureServer(null, null);

        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new UsernamePasswordCredentialsImpl(
                        CredentialsScope.GLOBAL, "harbor-creds", null, "harbor-admin", "Harbor12345"));
    }

    @AfterEach
    public void tearDown() throws IOException {
        server.shutdown();
    }

    private String pipelineScript(String severity, boolean abortPipeline) {
        return pipelineScript(severity, abortPipeline, null, null);
    }

    private String pipelineScript(String severity, boolean abortPipeline, String timeout, String fullImageName) {
        return pipelineScript(severity, abortPipeline, timeout, fullImageName, null, null);
    }

    private String pipelineScript(
            String severity,
            boolean abortPipeline,
            String timeout,
            String fullImageName,
            String pollInterval,
            String imageDigest) {
        return pipelineScript(severity, abortPipeline, timeout, fullImageName, pollInterval, imageDigest, true);
    }

    private String pipelineScript(
            String severity,
            boolean abortPipeline,
            String timeout,
            String fullImageName,
            String pollInterval,
            String imageDigest,
            boolean includeAbortPipeline) {
        StringBuilder args = new StringBuilder("server: 'test-harbor', credentialsId: 'harbor-creds', ");
        if (includeAbortPipeline) {
            args.append("abortPipeline: ").append(abortPipeline);
        }
        if (severity != null) {
            args.append(", severity: '").append(severity).append("'");
        }
        if (timeout != null) {
            args.append(", timeout: '").append(timeout).append("'");
        }
        if (fullImageName != null) {
            args.append(", fullImageName: '").append(fullImageName).append("'");
        }
        if (pollInterval != null) {
            args.append(", pollInterval: '").append(pollInterval).append("'");
        }
        if (imageDigest != null) {
            args.append(", imageDigest: '").append(imageDigest).append("'");
        }
        return "node {\n"
                + "  echo '#12 naming to registry.example.com/library/ubuntu:22.04 using cache done'\n"
                + "  echo '12345: digest: "
                + DIGEST
                + " size: 100'\n"
                + "  waitForHarborWebHook("
                + args
                + ")\n"
                + "}";
    }

    private WorkflowJob createPipelineJob(String severity, boolean abortPipeline) {
        return createPipelineJob(pipelineScript(severity, abortPipeline));
    }

    private WorkflowJob createPipelineJob(String script) {
        try {
            WorkflowJob job = jenkins.jenkins.createProject(WorkflowJob.class, "harbor-pipeline-" + (++jobCounter));
            job.setDefinition(new CpsFlowDefinition(script, false));
            return job;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private WorkflowRun runPipeline(String severity, boolean abortPipeline) throws Exception {
        return createPipelineJob(severity, abortPipeline).scheduleBuild2(0).get();
    }

    private String mimeArtifactResponse(String mimeType, String scanStatus, String severity, boolean additionLink) {
        return "{\"id\":1,\"digest\":\""
                + DIGEST
                + "\""
                + (additionLink
                        ? ",\"addition_links\":{\"vulnerabilities\":{\"href\":\"https://example.invalid/vulns\",\"absolute\":false}}"
                        : "")
                + ",\"scan_overview\":{"
                + "\""
                + mimeType
                + "\":{"
                + "\"scan_status\":\""
                + scanStatus
                + "\",\"severity\":\""
                + severity
                + "\",\"report_id\":\"report-1\",\"duration\":1234,"
                + "\"scanner\":{\"name\":\"Trivy\",\"vendor\":\"Aqua Security\",\"version\":\"v0.76.2\"},"
                + "\"summary\":{\"total\":2,\"fixable\":1,\"summary\":{\"High\":1,\"Low\":1}}}}}}";
    }

    private String findingsResponse() {
        return "{\"application/vnd.security.vulnerability.report; version=1.1\":{"
                + "\"severity\":\"High\",\"vulnerabilities\":[{\"id\":\"CVE-2024-0001\","
                + "\"package\":\"openssl\",\"version\":\"1.0\",\"fix_version\":\"1.1\","
                + "\"severity\":\"High\",\"description\":\"Example vulnerability\","
                + "\"links\":[\"https://example.com/CVE-2024-0001\"]}]}}";
    }

    private void configureServer(String webhookSecretId, Severity serverSeverity) {
        String baseUrl = server.url("/api/v2.0").toString();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        HarborServer harborServer = new HarborServer("test-harbor", baseUrl, webhookSecretId, false, false);
        if (serverSeverity != null) {
            harborServer.setSeverity(serverSeverity);
        }
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(harborServer));
        config.save();
    }

    private HarborServer serverWithWaitingSettings(String timeout, String pollInterval, Boolean abortPipeline) {
        String baseUrl = server.url("/api/v2.0").toString();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        HarborServer harborServer = new HarborServer("test-harbor", baseUrl, null, false, false);
        harborServer.setTimeout(timeout);
        harborServer.setPollInterval(pollInterval);
        harborServer.setAbortPipeline(abortPipeline);
        return harborServer;
    }

    private String artifactResponse(String scanStatus, String severity) {
        return "{\"id\":1,\"digest\":\""
                + DIGEST
                + "\",\"scan_overview\":{"
                + "\""
                + MIME_TYPE_V11
                + "\":{"
                + "\"scan_status\":\""
                + scanStatus
                + "\",\"severity\":\""
                + severity
                + "\"}}}}";
    }

    @Test
    public void scanBelowThresholdPassesThePipeline() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Success", "Low"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatusSuccess(run);
        jenkins.assertLogContains("scan completed. Severity is Low", run);
        jenkins.assertLogContains("----- Harbor Scan Summary -----", run);
        jenkins.assertLogContains("Result:           PASSED", run);
    }

    @Test
    public void scanAtOrAboveThresholdAbortsThePipeline() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Success", "High"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        jenkins.assertLogContains("----- Harbor Scan Summary -----", run);
        jenkins.assertLogContains("Result:           FAILED", run);
    }

    @Test
    public void abortPipelineFalseContinuesDespiteHighSeverity() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Success", "Critical"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", false);
        jenkins.assertBuildStatusSuccess(run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.PASSED_WITH_FINDINGS.name(), report.getDecision());
        assertTrue(report.isRisk());
    }

    @Test
    public void webhookEventResumesPausedPipeline() throws Exception {
        // Scan still running: the step must pause the pipeline and wait for the webhook.
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Running", "None"))
                .addHeader("Content-Type", "application/json"));

        WorkflowJob job = jenkins.jenkins.createProject(WorkflowJob.class, "harbor-pipeline");
        job.setDefinition(new CpsFlowDefinition(pipelineScript("High", true), false));
        java.util.concurrent.Future<WorkflowRun> runFuture = job.scheduleBuild2(0);

        // The step registered its webhook listener before calling the Harbor API, so once the
        // request arrives the POST below is guaranteed to be observed. Waiting on the build
        // future first would deadlock: the build stays paused until the webhook arrives.
        server.takeRequest();
        postWebhook(readFixture("webhook-scanning-completed.json"));

        WorkflowRun run = runFuture.get();
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
    }

    @Test
    public void cachedWebhookEventShortCircuitsTheWait() throws Exception {
        // Simulates the webhook having arrived before the step checked the scan status (e.g. the
        // scan completed while the image was being built). The step must consume the cached event
        // instead of pausing the pipeline.
        io.jenkins.plugins.harbor.action.model.WebhookEventPayload payload =
                io.jenkins.plugins.harbor.util.JsonParser.toJava(
                        readFixture("webhook-scanning-completed.json"),
                        io.jenkins.plugins.harbor.action.model.WebhookEventPayload.class);
        io.jenkins.plugins.harbor.action.HarborWebHookAction.getEventCache()
                .put(DIGEST, new io.jenkins.plugins.harbor.action.HarborWebhookEvent(payload));

        // Scan still running per the API, but the cached event wins and aborts the build.
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Running", "None"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        // Exactly one Harbor API call: no pause/resume cycle, no second poll.
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void missingWebhookSecretCredentialRejectsWebhook() throws Exception {
        configureServer("missing-secret", null);

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        WorkflowJob job = createPipelineJob("High", true);
        java.util.concurrent.Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        server.takeRequest();

        String fixture = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, null, null));
        assertEquals(
                HttpURLConnection.HTTP_UNAUTHORIZED,
                postWebhookResponseCode(fixture, "Authorization", "Bearer missing-secret"));
        // Abort the paused build and wait for it to finish so JenkinsRule teardown is clean.
        WorkflowRun running = job.getLastBuild();
        assertNotNull(running);
        assertNotNull(running.getExecutor());
        running.getExecutor().interrupt(hudson.model.Result.ABORTED);
        WorkflowRun run = runFuture.get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.ABORTED, run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void forgedWebhookIsRejectedWhenSecretConfigured() throws Exception {
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new StringCredentialsImpl(
                        CredentialsScope.GLOBAL, "webhook-secret", null, Secret.fromString("s3cr3t")));
        configureServer("webhook-secret", null);

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        WorkflowJob job = createPipelineJob("High", true);
        java.util.concurrent.Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        server.takeRequest();

        String fixture = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, null, null));
        assertEquals(
                HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, "Authorization", "Bearer wrong"));
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(fixture, "Authorization", "Bearer s3cr3t"));

        WorkflowRun run = runFuture.get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
        HarborWebHookAction action = HarborWebHookAction.get();
        assertEquals(1, action.getAcceptedRequests());
        assertEquals(1, action.getDispatchedEvents());
        assertTrue(action.getRejectedUnauthorizedRequests() >= 2);
    }

    @Test
    public void strictWebhookAuthenticationRejectsWhenNoSecretConfigured() throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setRequireWebhookSecret(true);
        config.save();

        String fixture = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, null, null));
        assertEquals(
                HttpURLConnection.HTTP_UNAUTHORIZED,
                postWebhookResponseCode(fixture, "Authorization", "Bearer anything"));
        assertEquals(2, HarborWebHookAction.get().getRejectedUnauthorizedRequests());
        assertEquals(0, HarborWebHookAction.get().getAcceptedRequests());
    }

    @Test
    public void strictWebhookAuthenticationRequiresMatchingConfiguredSecret() throws Exception {
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new StringCredentialsImpl(
                        CredentialsScope.GLOBAL, "webhook-secret", null, Secret.fromString("s3cr3t")));
        configureServer("webhook-secret", null);
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setRequireWebhookSecret(true);
        config.save();

        String fixture = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, null, null));
        assertEquals(
                HttpURLConnection.HTTP_UNAUTHORIZED, postWebhookResponseCode(fixture, "Authorization", "Bearer wrong"));
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(fixture, "Authorization", "Bearer s3cr3t"));
        assertEquals(1, HarborWebHookAction.get().getAcceptedRequests());
    }

    @Test
    public void webhookCacheIsBoundedAndRetainedForOtherBuilds() throws Exception {
        assertEquals(
                HarborWebHookAction.MAX_CACHED_EVENTS,
                HarborWebHookAction.getEventCache().policy().eviction().get().getMaximum());
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        WorkflowJob job = createPipelineJob("High", true);
        java.util.concurrent.Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        server.takeRequest();

        String fixture = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(fixture, null, null));
        WorkflowRun run = runFuture.get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        assertNotNull(
                HarborWebHookAction.getEventCache().getIfPresent(DIGEST),
                "completing one build must not remove the shared digest event for other builds");
        assertEquals(1, run.getActions(HarborScanReportAction.class).size());

        // Duplicate delivery is accepted idempotently and does not add another report or listener.
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(fixture, null, null));
        assertEquals(1, run.getActions(HarborScanReportAction.class).size());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void malformedWebhookPayloadsReturnBadRequest() throws Exception {
        assertEquals(
                HttpURLConnection.HTTP_BAD_REQUEST,
                postWebhookResponseCode(
                        "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{\"resources\":[{\"tag\":\"x\"}],"
                                + "\"repository\":{\"name\":\"r\",\"namespace\":\"n\"}}}",
                        null,
                        null));
        assertEquals(
                HttpURLConnection.HTTP_BAD_REQUEST,
                postWebhookResponseCode(
                        "{\"type\":\"SCANNING_FAILED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                                + "\"namespace\":\"n\"},\"resources\":[{\"tag\":\"x\"}]}}",
                        null,
                        null));
        assertEquals(
                HttpURLConnection.HTTP_BAD_REQUEST,
                postWebhookResponseCode(
                        "{\"type\":\"SCANNING_STOPPED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                                + "\"namespace\":\"n\"},\"resources\":[{\"tag\":\"x\"}]}}",
                        null,
                        null));
        assertEquals(HttpURLConnection.HTTP_BAD_REQUEST, postWebhookResponseCode("not-json", null, null));
        assertEquals(HttpURLConnection.HTTP_BAD_REQUEST, postWebhookResponseCode("{}", null, null));
        assertEquals(HttpURLConnection.HTTP_BAD_REQUEST, postWebhookResponseCode("", null, null));
        assertEquals(6, HarborWebHookAction.get().getRejectedMalformedRequests());
    }

    @Test
    public void legacyMimeTypeScanOverviewIsSupported() throws Exception {
        String legacyMime = "application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0";
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(mimeArtifactResponse(legacyMime, "Success", "High", false)));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
    }

    @Test
    public void lostWebhookTimesOutWithReport() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.TIMED_OUT.name(), report.getDecision());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void missingScanOverviewLogsActionableDiagnostics() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"id\":1,\"digest\":\"" + DIGEST + "\"}")
                .addHeader("Content-Type", "application/json"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"project_id\":1,\"name\":\"library\",\"metadata\":{\"auto_scan\":\"false\"}}")
                .addHeader("Content-Type", "application/json"));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        // The artifact exists but was never scanned; the log must say so and point at the fix.
        jenkins.assertLogContains("Automatic image scanning is DISABLED", run);
        jenkins.assertLogContains("/api/v2.0/projects/library/repositories/ubuntu/artifacts/", run);
        jenkins.assertLogContains("re-pushing the same digest and tag does not", run);
    }

    @Test
    public void missingScanOverviewDiagnosticsKeepPercentSignsInTheImageName() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"id\":1,\"digest\":\"" + DIGEST + "\"}")
                .addHeader("Content-Type", "application/json"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"project_id\":1,\"name\":\"library\",\"metadata\":{\"auto_scan\":\"false\"}}")
                .addHeader("Content-Type", "application/json"));

        String image = "registry.example.com/library/team%2Fubuntu:22.04";
        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", image, null, DIGEST));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        // The image name is text, not a format string, so the percent sign must not drop the message.
        jenkins.assertLogContains("Harbor returned no scan overview for artifact '" + image + "'", run);
        jenkins.assertLogContains("or use the Scan button in the Harbor UI." + System.lineSeparator(), run);
    }

    @Test
    public void globalTimeoutAndPollIntervalDefaultsApplyWhenStepOmitsThem() throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setTimeout("1s");
        config.setPollInterval("200ms");
        config.save();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Low")));

        // The script passes no timeout/pollInterval, so the global defaults must take effect.
        WorkflowJob job = createPipelineJob(pipelineScript("High", true, null, null, null, null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatusSuccess(run);
        jenkins.assertLogContains("scan completed. Severity is Low", run);
        // Polling kicked in (two artifact lookups) and the 1s global timeout did not fire first.
        assertTrue(server.getRequestCount() >= 2);
    }

    @Test
    public void stepTimeoutOverridesGlobalDefault() throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setTimeout("1h");
        config.save();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        // Step timeout of 1s must win over the 1h global default.
        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
    }

    @Test
    public void serverSettingsOverrideGlobalDefaults() throws Exception {
        // Server-level timeout/pollInterval win over the global defaults; the step script omits
        // both. (abortPipeline only governs threshold failures, not the timeout path.)
        HarborServer harborServer = serverWithWaitingSettings("1s", "200ms", false);
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(harborServer));
        config.setTimeout("1h");
        config.setPollInterval("30s");
        config.save();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "High")));

        WorkflowJob job = createPipelineJob(pipelineScript(null, true, null, null, null, null, false));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        // The server timeout of 1s fires instead of the 1h global default.
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
        jenkins.assertLogContains("Using timeout '1s' (server default)", run);
        jenkins.assertLogContains("poll interval 200ms (server default)", run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.TIMED_OUT.name(), report.getDecision());
    }

    @Test
    public void serverAbortPipelineFalseContinuesOnThresholdFailure() throws Exception {
        // Server-level abortPipeline=false continues the build on a threshold failure; the step
        // script omits abortPipeline.
        HarborServer harborServer = serverWithWaitingSettings(null, null, false);
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(harborServer));
        config.save();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Critical")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, null, null, null, null, false));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatusSuccess(run);
        jenkins.assertLogContains("abort pipeline false (server default)", run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.PASSED_WITH_FINDINGS.name(), report.getDecision());
    }

    @Test
    public void stepSettingsOverrideServerDefaults() throws Exception {
        // Step-level values win over the server-level ones.
        HarborServer harborServer = serverWithWaitingSettings("1h", "30s", true);
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(harborServer));
        config.save();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", null, null, null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
        jenkins.assertLogContains("Using timeout '1s' (pipeline step)", run);
    }

    @Test
    public void severityPrecedenceStepThenServerThenGlobal() throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.Low);
        config.save();
        configureServer(null, Severity.High);

        // Server default High wins over global Low: Medium passes.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Medium")));
        WorkflowRun serverDefaultRun = runPipeline(null, true);
        jenkins.assertBuildStatusSuccess(serverDefaultRun);
        jenkins.assertLogContains("Using acceptable severity threshold 'High' (server default)", serverDefaultRun);

        // No server default: global Low applies, so Medium fails.
        configureServer(null, null);
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Medium")));
        WorkflowRun globalDefaultRun = runPipeline(null, true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, globalDefaultRun);
        jenkins.assertLogContains("Using acceptable severity threshold 'Low' (global default)", globalDefaultRun);

        // Step severity Critical wins over server High and global Low: Medium passes.
        configureServer(null, Severity.High);
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Medium")));
        WorkflowRun stepRun = runPipeline("Critical", true);
        jenkins.assertBuildStatusSuccess(stepRun);
        jenkins.assertLogContains("Using acceptable severity threshold 'Critical' (pipeline step)", stepRun);
    }

    @Test
    public void successfulScanRecordsReadableReportAndFindings() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Success", "Low", true)));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(findingsResponse()));

        WorkflowJob job = createPipelineJob("High", true);
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatusSuccess(run);

        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals(ReportDecision.PASSED.name(), action.getDecision());
        assertEquals("Low", action.getSeverity());
        assertEquals("High", action.getThreshold());
        assertEquals("PIPELINE_STEP", action.getThresholdSource());
        assertEquals(DIGEST, action.getDigest());
        assertEquals("Trivy", action.getScannerName());
        assertEquals("v0.76.2", action.getScannerVersion());
        assertEquals(2, action.getTotal());
        assertEquals(1, action.getFixable());
        assertEquals(1, action.getFindings().size());
        assertEquals("CVE-2024-0001", action.getFindings().get(0).getId());
        assertTrue(
                action.getHarborArtifactUrl().startsWith(server.url("/harbor/").toString()));
        assertEquals(2, server.getRequestCount());

        JenkinsRule.WebClient wc = jenkins.createWebClient();
        String reportJson = wc.goTo("job/" + job.getName() + "/1/harbor-scan-report/json", "application/json")
                .getWebResponse()
                .getContentAsString();
        assertTrue(reportJson.contains("\"decision\":\"PASSED\""));
        assertTrue(reportJson.contains("CVE-2024-0001"));
        String apiJson = wc.goTo("job/" + job.getName() + "/1/harbor-scan-report/api/json", "application/json")
                .getWebResponse()
                .getContentAsString();
        assertTrue(apiJson.contains("PASSED"));
        assertTrue(apiJson.contains(DIGEST));
        String sarif = wc.goTo("job/" + job.getName() + "/1/harbor-scan-report/sarif", "application/sarif+json")
                .getWebResponse()
                .getContentAsString();
        assertTrue(sarif.contains("\"version\":\"2.1.0\""));
        assertTrue(sarif.contains("CVE-2024-0001"));
        java.net.HttpURLConnection pageConnection = (java.net.HttpURLConnection)
                new URL(jenkins.getURL(), "job/" + job.getName() + "/1/harbor-scan-report/").openConnection();
        int pageStatus = pageConnection.getResponseCode();
        String pageContentType = pageConnection.getContentType();
        String page = pageStatus == 200
                ? new String(pageConnection.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                : new String(pageConnection.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        pageConnection.disconnect();
        assertTrue(pageStatus == 200, "status=" + pageStatus + " contentType=" + pageContentType + " body=" + page);
        assertTrue(page.contains("Harbor Scan Report"));
        assertTrue(page.contains("CVE-2024-0001"));
        // the report page must be wrapped in the standard Jenkins layout, not
        // served as a bare HTML fragment
        assertTrue(
                page.contains("id=\"jenkins\""),
                "missing layout wrapper, body=" + page.substring(0, Math.min(500, page.length())));
        assertTrue(page.contains("</html>"));
        // Localized labels come from the sibling index.properties bundle.
        assertTrue(page.contains("Acceptable severity threshold"));
        assertTrue(page.contains("Severity summary"));
        assertTrue(page.contains("<th>Duration</th>"));
        assertTrue(page.contains("Total 2, fixable 1"));
        assertTrue(page.contains("Showing 1 finding(s)."));
        assertTrue(page.contains("Machine-readable:"));
        assertTrue(page.contains("JSON API"));
        assertTrue(page.contains("JSON report"));
        assertTrue(page.contains("SARIF 2.1.0"));
        assertTrue(page.contains(">PASSED<"));
        assertTrue(page.contains("High (PIPELINE_STEP)"));
        assertFalse(page.contains("vulnerabilitiesValue"));
        assertFalse(page.contains("durationUnit"));
        assertFalse(page.contains("showingFindings"));
        assertFalse(page.contains("machineReadable"));
        assertFalse(page.contains("severitySummary"));
    }

    @Test
    public void failedScanRecordsReportWithDecisionFailed() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Success", "High", false)));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals(ReportDecision.FAILED.name(), action.getDecision());
        assertEquals("High", action.getSeverity());
        assertEquals("High", action.getThreshold());
    }

    @Test
    public void scanErrorRecordsReport() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Error", "Unknown", false)));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Trivy analysis", run);
        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals(ReportDecision.ERROR.name(), action.getDecision());
        assertEquals("Error", action.getScanStatus());
    }

    @Test
    public void webhookHandlingDoesNotBlockTheHttpRequestThread() throws Exception {
        CountDownLatch findingsStarted = new CountDownLatch(1);
        CountDownLatch releaseFindings = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().endsWith("/additions/vulnerabilities")) {
                    findingsStarted.countDown();
                    try {
                        releaseFindings.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(findingsResponse())
                            .addHeader("Content-Type", "application/json");
                }
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Running", "None", true))
                        .addHeader("Content-Type", "application/json");
            }
        });

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "0", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        String fixture = readFixture("webhook-scanning-completed.json");
        long started = System.nanoTime();
        int status = postWebhookResponseCode(fixture, null, null);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        try {
            assertEquals(HttpURLConnection.HTTP_OK, status);
            assertTrue(elapsedMillis < 3000, "webhook POST blocked for " + elapsedMillis + "ms");
            assertTrue(findingsStarted.await(5, TimeUnit.SECONDS), "findings fetch should start asynchronously");
        } finally {
            releaseFindings.countDown();
        }

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.FAILED.name(), report.getDecision());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void scanningFailedWebhookFailsPausedPipelineWhenPollingDisabled() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "0", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        assertEquals(
                HttpURLConnection.HTTP_OK, postWebhookResponseCode(terminalScanWebhook("SCANNING_FAILED"), null, null));

        HarborWebhookEvent cached = HarborWebHookAction.getEventCache().getIfPresent(DIGEST);
        assertNotNull(cached);
        assertEquals(
                "SCANNING_FAILED", cached.getWebhookEventPayload().getType().getEventType());

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);

        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals("Error", report.getScanStatus());
        assertEquals(ReportDecision.ERROR.name(), report.getDecision());
        assertEquals(1, server.getRequestCount(), "polling should remain disabled");
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void scanningStoppedWebhookFailsPausedPipelineWhenPollingDisabled() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "0", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        assertEquals(
                HttpURLConnection.HTTP_OK,
                postWebhookResponseCode(terminalScanWebhook("SCANNING_STOPPED"), null, null));

        HarborWebhookEvent cached = HarborWebHookAction.getEventCache().getIfPresent(DIGEST);
        assertNotNull(cached);
        assertEquals(
                "SCANNING_STOPPED", cached.getWebhookEventPayload().getType().getEventType());

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);

        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals("Stopped", report.getScanStatus());
        assertEquals(ReportDecision.ERROR.name(), report.getDecision());
        assertEquals(1, server.getRequestCount(), "polling should remain disabled");
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void supersededWebhookEventIsDiscardedBeforeCompletion() throws Exception {
        CountDownLatch findingsStarted = new CountDownLatch(1);
        CountDownLatch releaseFindings = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().endsWith("/additions/vulnerabilities")) {
                    findingsStarted.countDown();
                    try {
                        releaseFindings.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(findingsResponse())
                            .addHeader("Content-Type", "application/json");
                }
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Running", "None", true))
                        .addHeader("Content-Type", "application/json");
            }
        });

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "0", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        String first = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(first, null, null));
        assertTrue(findingsStarted.await(5, TimeUnit.SECONDS), "first webhook should start findings fetch");

        String second = first.replace("\"severity\": \"High\"", "\"severity\": \"Low\"");
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(second, null, null));
        releaseFindings.countDown();

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatusSuccess(run);
        jenkins.assertLogContains("scan completed. Severity is Low", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void unrelatedWebhookEventDoesNotSupersedeInFlightScanEvent() throws Exception {
        CountDownLatch findingsStarted = new CountDownLatch(1);
        CountDownLatch releaseFindings = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().endsWith("/additions/vulnerabilities")) {
                    findingsStarted.countDown();
                    try {
                        releaseFindings.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(findingsResponse())
                            .addHeader("Content-Type", "application/json");
                }
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(mimeArtifactResponse(MIME_TYPE_V11, "Running", "None", true))
                        .addHeader("Content-Type", "application/json");
            }
        });

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "0", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        String scanCompleted = readFixture("webhook-scanning-completed.json");
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(scanCompleted, null, null));
        assertTrue(findingsStarted.await(5, TimeUnit.SECONDS), "scan event should start findings fetch");

        String pullArtifact =
                "{\"type\":\"PULL_ARTIFACT\",\"event_data\":{\"resources\":[{\"digest\":\"" + DIGEST + "\"}]}}";
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(pullArtifact, null, null));
        releaseFindings.countDown();

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("scan completed. Severity is High", run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void multiResourceWebhookCompletesOnceWithHighestSeverity() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        WorkflowJob job = createPipelineJob("High", true);
        java.util.concurrent.Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        server.takeRequest();

        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(multiResourceWebhook(), null, null));

        WorkflowRun run = runFuture.get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("scan completed. Severity is Critical", run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals("Critical", action.getSeverity());
    }

    @Test
    public void pollConsumesCachedWebhookEventWhenAsyncDispatchWasMissed() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(artifactResponse("Running", "None"))
                        .addHeader("Content-Type", "application/json");
            }
        });

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "10s", null, "200ms", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        waitForLog(job, "Waiting for Harbor scan result", 10_000L);

        io.jenkins.plugins.harbor.action.model.WebhookEventPayload payload =
                io.jenkins.plugins.harbor.util.JsonParser.toJava(
                        readFixture("webhook-scanning-completed.json"),
                        io.jenkins.plugins.harbor.action.model.WebhookEventPayload.class);
        HarborWebHookAction.getEventCache().put(DIGEST, new HarborWebhookEvent(payload));

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("scan completed. Severity is High", run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void pollingFallbackCompletesWhenWebhookIsLost() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "High")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "10s", null, "200ms", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("scan completed. Severity is High", run);
        assertTrue(server.getRequestCount() >= 2);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.FAILED.name(), report.getDecision());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void pollingCanBeDisabled() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "1s", null, "0", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
        assertEquals(1, server.getRequestCount());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void slowPollsDoNotBlockOtherBuildsWhileWorkerCapacityRemains() throws Exception {
        jenkins.jenkins.setNumExecutors(4);
        // Two slow polls use 2 of the default 8 poll workers, leaving capacity for the fast build.
        // Full saturation behavior is covered by PollSchedulerTest.
        CountDownLatch slowPollsStarted = new CountDownLatch(2);
        CountDownLatch releaseSlowPolls = new CountDownLatch(1);
        AtomicBoolean finishSlowPolls = new AtomicBoolean();
        ConcurrentHashMap<String, AtomicInteger> requestCounts = new ConcurrentHashMap<>();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String repository =
                        path.contains("/slow-a/") ? "slow-a" : path.contains("/slow-b/") ? "slow-b" : "fast";
                int count = requestCounts
                        .computeIfAbsent(repository, key -> new AtomicInteger())
                        .incrementAndGet();
                if ("fast".equals(repository)) {
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(artifactResponse(count == 1 ? "Running" : "Success", count == 1 ? "None" : "Low"))
                            .addHeader("Content-Type", "application/json");
                }
                if (count == 1) {
                    return new MockResponse()
                            .setResponseCode(200)
                            .setBody(artifactResponse("Running", "None"))
                            .addHeader("Content-Type", "application/json");
                }
                slowPollsStarted.countDown();
                try {
                    releaseSlowPolls.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                boolean finished = finishSlowPolls.get();
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(artifactResponse(finished ? "Success" : "Running", finished ? "Low" : "None"))
                        .addHeader("Content-Type", "application/json");
            }
        });

        WorkflowJob slowAJob = createPipelineJob(
                pipelineScript("High", true, "20s", "registry.example.com/library/slow-a:1", "100ms", DIGEST));
        WorkflowJob slowBJob = createPipelineJob(
                pipelineScript("High", true, "20s", "registry.example.com/library/slow-b:1", "100ms", DIGEST));
        WorkflowJob fastJob = createPipelineJob(
                pipelineScript("High", true, "3s", "registry.example.com/library/fast:1", "100ms", DIGEST));
        Future<WorkflowRun> slowARun = slowAJob.scheduleBuild2(0);
        Future<WorkflowRun> slowBRun = slowBJob.scheduleBuild2(0);
        try {
            assertTrue(slowPollsStarted.await(10, TimeUnit.SECONDS), "slow poll requests should be in flight");
            WorkflowRun fastRun = fastJob.scheduleBuild2(0).get(10, TimeUnit.SECONDS);
            jenkins.assertBuildStatusSuccess(fastRun);
            jenkins.assertLogContains("scan completed. Severity is Low", fastRun);
        } finally {
            finishSlowPolls.set(true);
            releaseSlowPolls.countDown();
            slowARun.get(15, TimeUnit.SECONDS);
            slowBRun.get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    public void timeoutDuringPollRetryBackoffRecordsTimeout() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(
                new MockResponse().setResponseCode(503).setBody("unavailable").setBodyDelay(1, TimeUnit.SECONDS));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "600ms", null, "100ms", null));
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Transient Harbor API failure", run);
        jenkins.assertLogContains("Timed out waiting for Harbor scan result", run);
        HarborScanReportAction report = run.getAction(HarborScanReportAction.class);
        assertNotNull(report);
        assertEquals(ReportDecision.TIMED_OUT.name(), report.getDecision());
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
    }

    @Test
    public void webhookCompletionDuringPollBackoffCancelsPendingPolling() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "100ms", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        waitForLog(job, "Transient Harbor API failure", 10_000L);
        assertEquals(
                HttpURLConnection.HTTP_OK,
                postWebhookResponseCode(readFixture("webhook-scanning-completed.json"), null, null));

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Harbor scan failed the security policy", run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
        int requestCount = server.getRequestCount();
        Thread.sleep(800L);
        assertEquals(requestCount, server.getRequestCount(), "no poll should be sent after webhook completion");
    }

    @Test
    public void abortDuringPollRetryBackoffStopsPollingAndRemovesListener() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));

        WorkflowJob job = createPipelineJob(pipelineScript("High", true, "15s", null, "100ms", null));
        Future<WorkflowRun> runFuture = job.scheduleBuild2(0);
        waitForLog(job, "Transient Harbor API failure", 10_000L);
        WorkflowRun running = job.getLastBuild();
        assertNotNull(running);
        assertNotNull(running.getExecutor());
        running.getExecutor().interrupt(hudson.model.Result.ABORTED);

        WorkflowRun run = runFuture.get(15, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.ABORTED, run);
        assertEquals(0, HarborWebHookAction.get().getListenerCount());
        int requestCount = server.getRequestCount();
        Thread.sleep(800L);
        assertEquals(requestCount, server.getRequestCount(), "no poll should be sent after build abort");
    }

    @Test
    public void transientHarborFailureIsRetried() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Low")));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatusSuccess(run);
        jenkins.assertLogContains("Transient Harbor API failure", run);
        jenkins.assertLogContains("scan completed. Severity is Low", run);
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void nonRetryableClientErrorFailsFast() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404).setBody("not found"));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("HTTP 404", run);
        assertEquals(1, server.getRequestCount());
        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals(ReportDecision.ERROR.name(), action.getDecision());
    }

    @Test
    public void explicitImageDigestSkipsDockerInspect() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Success", "Low")));
        String script = "node {\n"
                + "  waitForHarborWebHook(server: 'test-harbor', credentialsId: 'harbor-creds', "
                + "fullImageName: 'registry.example.com/library/ubuntu:22.04', imageDigest: '" + DIGEST
                + "', severity: 'High', abortPipeline: true)\n"
                + "}";
        WorkflowJob job = createPipelineJob(script);
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatusSuccess(run);
        String path = server.takeRequest().getPath();
        assertTrue(path.contains(DIGEST.replace(":", "%3A")), "path=" + path);
    }

    @Test
    public void malformedExplicitDigestFailsWithClearMessage() throws Exception {
        String script = "node {\n"
                + "  waitForHarborWebHook(server: 'test-harbor', credentialsId: 'harbor-creds', "
                + "fullImageName: 'registry.example.com/library/ubuntu:22.04', imageDigest: 'sha256:abc', "
                + "severity: 'High', abortPipeline: true)\n"
                + "}";
        WorkflowJob job = createPipelineJob(script);
        WorkflowRun run = job.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Invalid image digest", run);
        assertEquals(0, server.getRequestCount());
        HarborScanReportAction action = run.getAction(HarborScanReportAction.class);
        assertNotNull(action);
        assertEquals(ReportDecision.ERROR.name(), action.getDecision());
    }

    @Test
    public void listenerRegistrationIsIdempotentAndRemovalWorks() {
        HarborWebHookAction action = HarborWebHookAction.get();
        int before = action.getListenerCount();
        java.util.function.Consumer<io.jenkins.plugins.harbor.action.HarborWebhookEvent> listener = event -> {};
        action.addListener(listener);
        action.addListener(listener);
        assertEquals(before + 1, action.getListenerCount());
        action.removeListener(listener);
        assertEquals(before, action.getListenerCount());
    }

    private static void waitForLog(WorkflowJob job, String expected, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            WorkflowRun run = job.getLastBuild();
            if (run != null && JenkinsRule.getLog(run).contains(expected)) {
                return;
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("Timed out waiting for log message: " + expected);
    }

    private void postWebhook(String json) throws IOException {
        assertEquals(HttpURLConnection.HTTP_OK, postWebhookResponseCode(json, null, null));
    }

    private int postWebhookResponseCode(String json, String headerName, String headerValue) throws IOException {
        URL url = new URL(jenkins.getURL(), "harbor-webhook/");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        if (headerName != null) {
            connection.setRequestProperty(headerName, headerValue);
        }
        try (OutputStream out = connection.getOutputStream()) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int status = connection.getResponseCode();
        connection.disconnect();
        return status;
    }

    private static String terminalScanWebhook(String eventType) {
        return "{\"type\":\"" + eventType
                + "\",\"event_data\":{\"repository\":{\"name\":\"ubuntu\",\"namespace\":\"library\"},"
                + "\"resources\":[{\"digest\":\"" + DIGEST + "\",\"tag\":\"22.04\"}]}}";
    }

    private static String multiResourceWebhook() {
        return "{\"type\":\"SCANNING_COMPLETED\",\"operator\":\"admin\","
                + "\"event_data\":{\"repository\":{\"name\":\"ubuntu\",\"namespace\":\"library\"},"
                + "\"resources\":[{\"digest\":\"" + DIGEST + "\",\"tag\":\"22.04\","
                + "\"scan_overview\":{\"application/vnd.security.vulnerability.report; version=1.1\":{"
                + "\"scan_status\":\"Success\",\"severity\":\"High\"}}},"
                + "{\"digest\":\"" + DIGEST + "\",\"tag\":\"latest\","
                + "\"scan_overview\":{\"application/vnd.security.vulnerability.report; version=1.1\":{"
                + "\"scan_status\":\"Success\",\"severity\":\"Critical\"}}}]}}";
    }

    private static String readFixture(String name) {
        try (java.io.InputStream in =
                        WaitForHarborWebhookStepTest.class.getResourceAsStream("/io/jenkins/plugins/harbor/" + name);
                java.util.Scanner scanner =
                        new java.util.Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            assertTrue(scanner.hasNext(), "fixture not found: " + name);
            return scanner.next();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read fixture " + name, e);
        }
    }
}
