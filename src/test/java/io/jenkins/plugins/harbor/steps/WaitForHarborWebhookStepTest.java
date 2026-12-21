package io.jenkins.plugins.harbor.steps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.jvnet.hudson.test.JenkinsRule;

/**
 * End-to-end pipeline tests that run a real Jenkins instance in-process (no Docker, no real Harbor):
 * the waitForHarborWebHook pipeline step talks to a MockWebServer standing in for the Harbor API,
 * and webhook events are delivered by posting to the plugin's harbor-webhook endpoint.
 */
public class WaitForHarborWebhookStepTest {

    private static final String DIGEST = "sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6";
    private static final String MIME_TYPE_V11 = "application/vnd.security.vulnerability.report; version=1.1";

    @Rule
    public JenkinsRule jenkins = new JenkinsRule();

    private MockWebServer server;

    @Before
    public void setUp() throws Exception {
        // The webhook event cache is static JVM-wide state; clear it so cached events from a
        // previous test never leak into the next one.
        io.jenkins.plugins.harbor.action.HarborWebHookAction.getEventCache().invalidateAll();

        server = new MockWebServer();
        server.start();

        String baseUrl = server.url("/api/v2.0").toString();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(new HarborServer("test-harbor", baseUrl, null, false, false)));
        config.save();

        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new UsernamePasswordCredentialsImpl(
                        CredentialsScope.GLOBAL, "harbor-creds", null, "harbor-admin", "Harbor12345"));
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    private String pipelineScript(String severity, boolean abortPipeline) {
        return "node {\n"
                + "  echo '#12 naming to registry.example.com/library/ubuntu:22.04 using cache done'\n"
                + "  echo '12345: digest: "
                + DIGEST
                + " size: 100'\n"
                + "  waitForHarborWebHook(server: 'test-harbor', credentialsId: 'harbor-creds',"
                + " severity: '"
                + severity
                + "', abortPipeline: "
                + abortPipeline
                + ")\n"
                + "}";
    }

    private WorkflowRun runPipeline(String severity, boolean abortPipeline) throws Exception {
        WorkflowJob job = jenkins.jenkins.createProject(WorkflowJob.class, "harbor-pipeline");
        job.setDefinition(new CpsFlowDefinition(pipelineScript(severity, abortPipeline), false));
        return job.scheduleBuild2(0).get();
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
    }

    @Test
    public void scanAtOrAboveThresholdAbortsThePipeline() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Success", "High"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", true);
        jenkins.assertBuildStatus(hudson.model.Result.FAILURE, run);
        jenkins.assertLogContains("Pipeline aborted due to severity failure: High", run);
    }

    @Test
    public void abortPipelineFalseContinuesDespiteHighSeverity() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(artifactResponse("Success", "Critical"))
                .addHeader("Content-Type", "application/json"));

        WorkflowRun run = runPipeline("High", false);
        jenkins.assertBuildStatusSuccess(run);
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
        jenkins.assertLogContains("Pipeline aborted due to severity failure: High", run);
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
        jenkins.assertLogContains("Pipeline aborted due to severity failure: High", run);
        // Exactly one Harbor API call: no pause/resume cycle, no second poll.
        assertEquals(1, server.getRequestCount());
    }

    private void postWebhook(String json) throws IOException {
        URL url = new URL(jenkins.getURL(), "harbor-webhook/");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = connection.getOutputStream()) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(HttpURLConnection.HTTP_OK, connection.getResponseCode());
        connection.disconnect();
    }

    private static String readFixture(String name) {
        try (java.io.InputStream in =
                        WaitForHarborWebhookStepTest.class.getResourceAsStream("/io/jenkins/plugins/harbor/" + name);
                java.util.Scanner scanner =
                        new java.util.Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            assertTrue("fixture not found: " + name, scanner.hasNext());
            return scanner.next();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read fixture " + name, e);
        }
    }
}
