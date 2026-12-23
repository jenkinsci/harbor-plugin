package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import hudson.model.Result;
import io.jenkins.plugins.harbor.action.HarborScanReportAction;
import io.jenkins.plugins.harbor.action.HarborWebHookAction;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension;

/**
 * Verifies that a paused {@code waitForHarborWebHook} step survives a Jenkins controller restart.
 */
public class WaitForHarborWebhookRestartTest {
    private static final String DIGEST = "sha256:a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6";
    private static final String MIME_TYPE_V11 = "application/vnd.security.vulnerability.report; version=1.1";

    @RegisterExtension
    private final JenkinsSessionExtension story = new JenkinsSessionExtension();

    private MockWebServer server;

    @Test
    public void pausedStepResumesViaWebhookAfterControllerRestart() throws Throwable {
        server = new MockWebServer();
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String script = pipelineScript("10s", "0");
        story.then(r -> {
            setup(r);
            server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
            server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
            WorkflowJob job = createJob(r, "restart-webhook", script);
            job.scheduleBuild2(0);
            assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
            waitForLog(job, "Waiting for Harbor scan result", 15_000);
            Thread.sleep(250);
        });
        story.then(r -> {
            WorkflowJob job = r.jenkins.getItemByFullName("restart-webhook", WorkflowJob.class);
            assertNotNull(job);
            WorkflowRun run = job.getLastBuild();
            assertNotNull(run);
            assertTrue(run.isBuilding(), "build should still be paused after restart");
            assertEquals(HttpURLConnection.HTTP_OK, postWebhook(r, readFixture("webhook-scanning-completed.json")));
            WorkflowRun completed = waitForCompletion(job, 30_000);
            r.assertBuildStatus(Result.FAILURE, completed);
            r.assertLogContains("Harbor scan failed the security policy", completed);
            HarborScanReportAction report = completed.getAction(HarborScanReportAction.class);
            assertNotNull(report);
            assertEquals(ReportDecision.FAILED.name(), report.getDecision());
            assertEquals(0, HarborWebHookAction.get().getListenerCount());
            server.shutdown();
        });
    }

    @Test
    public void pausedStepTimesOutAfterControllerRestart() throws Throwable {
        server = new MockWebServer();
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String script = pipelineScript("4s", "0");
        story.then(r -> {
            setup(r);
            server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
            server.enqueue(new MockResponse().setResponseCode(200).setBody(artifactResponse("Running", "None")));
            WorkflowJob job = createJob(r, "restart-timeout", script);
            job.scheduleBuild2(0);
            assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
            waitForLog(job, "Waiting for Harbor scan result", 15_000);
            Thread.sleep(250);
        });
        story.then(r -> {
            WorkflowJob job = r.jenkins.getItemByFullName("restart-timeout", WorkflowJob.class);
            assertNotNull(job);
            WorkflowRun completed = waitForCompletion(job, 30_000);
            r.assertBuildStatus(Result.FAILURE, completed);
            r.assertLogContains("Timed out waiting for Harbor scan result", completed);
            HarborScanReportAction report = completed.getAction(HarborScanReportAction.class);
            assertNotNull(report);
            assertEquals(ReportDecision.TIMED_OUT.name(), report.getDecision());
            assertEquals(0, HarborWebHookAction.get().getListenerCount());
            server.shutdown();
        });
    }

    @Test
    public void pausedStepResumesPollingAfterControllerRestart() throws Throwable {
        server = new MockWebServer();
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        AtomicBoolean scanComplete = new AtomicBoolean();
        AtomicInteger responses = new AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                responses.incrementAndGet();
                boolean done = scanComplete.get();
                return new MockResponse()
                        .setResponseCode(200)
                        .setBody(artifactResponse(done ? "Success" : "Running", done ? "Low" : "None"))
                        .addHeader("Content-Type", "application/json");
            }
        });
        String script = pipelineScript("20s", "200ms");
        story.then(r -> {
            setup(r);
            WorkflowJob job = createJob(r, "restart-poll", script);
            job.scheduleBuild2(0);
            assertNotNull(server.takeRequest(10, TimeUnit.SECONDS));
            waitForLog(job, "Waiting for Harbor scan result", 15_000);
            Thread.sleep(250);
        });
        story.then(r -> {
            WorkflowJob job = r.jenkins.getItemByFullName("restart-poll", WorkflowJob.class);
            assertNotNull(job);
            WorkflowRun run = job.getLastBuild();
            assertNotNull(run);
            assertTrue(run.isBuilding(), "build should still be paused after restart");
            // Wait for a Harbor request after restart (the immediate resume check returns
            // Running), then let the next scheduled poll complete the scan.
            int before = responses.get();
            long deadline = System.currentTimeMillis() + 15_000;
            while (responses.get() == before && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
            assertTrue(responses.get() > before, "resumed execution should check Harbor after restart");
            Thread.sleep(100);
            scanComplete.set(true);
            WorkflowRun completed = waitForCompletion(job, 30_000);
            r.assertBuildStatus(Result.SUCCESS, completed);
            r.assertLogContains("scan completed. Severity is Low", completed);
            HarborScanReportAction report = completed.getAction(HarborScanReportAction.class);
            assertNotNull(report);
            assertEquals(ReportDecision.PASSED.name(), report.getDecision());
            assertEquals(0, HarborWebHookAction.get().getListenerCount());
            server.shutdown();
        });
    }

    private void setup(JenkinsRule r) throws Exception {
        HarborWebHookAction.getEventCache().invalidateAll();
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new UsernamePasswordCredentialsImpl(
                        CredentialsScope.GLOBAL, "harbor-creds", null, "harbor-admin", "Harbor12345"));
        SystemCredentialsProvider.getInstance().save();

        String baseUrl = server.url("/api/v2.0").toString();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        HarborServer harborServer = new HarborServer("test-harbor", baseUrl, null, false, false);
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        config.setServers(Collections.singletonList(harborServer));
        config.save();
    }

    private WorkflowJob createJob(JenkinsRule r, String name, String script) throws Exception {
        WorkflowJob job = r.jenkins.createProject(WorkflowJob.class, name);
        job.setDefinition(new CpsFlowDefinition(script, false));
        return job;
    }

    private String pipelineScript(String timeout, String pollInterval) {
        return "node {\n"
                + "  echo '#12 naming to registry.example.com/library/ubuntu:22.04 using cache done'\n"
                + "  echo '12345: digest: "
                + DIGEST
                + " size: 100'\n"
                + "  waitForHarborWebHook(server: 'test-harbor', credentialsId: 'harbor-creds', "
                + "severity: 'High', abortPipeline: true, timeout: '"
                + timeout
                + "', pollInterval: '"
                + pollInterval
                + "')\n"
                + "}";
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

    private static void waitForLog(WorkflowJob job, String expected, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            WorkflowRun run = job.getLastBuild();
            if (run != null && JenkinsRule.getLog(run).contains(expected)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for log message: " + expected);
    }

    private static WorkflowRun waitForCompletion(WorkflowJob job, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        WorkflowRun run = job.getLastBuild();
        assertNotNull(run);
        while (run.isBuilding() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertTrue(!run.isBuilding(), "build did not complete in time");
        return run;
    }

    private static int postWebhook(JenkinsRule r, String json) throws IOException {
        URL url = new URL(r.getURL(), "harbor-webhook/");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = connection.getOutputStream()) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int status = connection.getResponseCode();
        connection.disconnect();
        return status;
    }

    private static String readFixture(String name) {
        try (java.io.InputStream in = WaitForHarborWebhookRestartTest.class.getResourceAsStream(
                        "/io/jenkins/plugins/harbor/" + name);
                java.util.Scanner scanner =
                        new java.util.Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            assertTrue(scanner.hasNext(), "fixture not found: " + name);
            return scanner.next();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read fixture " + name, e);
        }
    }
}
