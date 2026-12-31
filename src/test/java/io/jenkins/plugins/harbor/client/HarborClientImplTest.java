package io.jenkins.plugins.harbor.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.action.model.VulnerabilityScanStatus;
import io.jenkins.plugins.harbor.client.models.Artifact;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.Repository;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.client.models.VulnerabilityReport;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.service.HarborScanService;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Exercises HarborClientImpl against a local fake Harbor (MockWebServer): URL construction, query
 * parameters, authentication headers, error handling, and response parsing — no real Harbor
 * required. A JenkinsRule instance is needed because the okhttp client installs a Jenkins proxy
 * selector that reads the global proxy configuration on every request.
 */
@WithJenkins
public class HarborClientImplTest {

    private static final String ARTIFACT_JSON = "{\"id\":1,\"digest\":\"sha256:a1b2c3\","
            + "\"scan_overview\":{\"application/vnd.security.vulnerability.report; version=1.1\":"
            + "{\"scan_status\":\"Success\",\"severity\":\"High\",\"summary\":{\"total\":3,\"fixable\":1}}}}";

    private static final String REPOSITORIES_JSON =
            "[{\"name\":\"ubuntu\",\"namespace\":\"library\"},{\"name\":\"alpine\",\"namespace\":\"library\"}]";

    private MockWebServer server;

    @BeforeEach
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    public void tearDown() throws IOException {
        server.shutdown();
    }

    private String baseUrl() {
        String url = server.url("/api/v2.0").toString();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private HarborClientImpl client(boolean withCredentials) throws Exception {
        return new HarborClientImpl(
                baseUrl(),
                withCredentials
                        ? new UsernamePasswordCredentialsImpl(
                                CredentialsScope.GLOBAL, "harbor-creds", null, "harbor-admin", "Harbor12345")
                        : null,
                false,
                false);
    }

    @Test
    public void numericProjectNamesAreSentAsNames(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setBody("{\"metadata\":{\"auto_scan\":\"true\"}}"));
        assertEquals(Boolean.TRUE, client(false).getProjectAutoScan("123"));
        RecordedRequest request = server.takeRequest();
        assertEquals("/api/v2.0/projects/123", request.getPath());
        assertEquals("true", request.getHeader("X-Is-Resource-Name"));
    }

    @Test
    public void rejectsOversizedResponseByContentLengthAndSizeLimitIsConfigurable(JenkinsRule jenkins)
            throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(ARTIFACT_JSON)
                .addHeader("Content-Type", "application/json"));
        HarborClientImpl client = new HarborClientImpl(baseUrl(), null, false, false, 16);
        HarborException exception = assertThrows(
                HarborException.class, () -> client.getArtifact("library", "ubuntu", "sha256:a1b2c3", null));
        assertTrue(exception.getMessage().contains("exceeds the maximum allowed size of 16 bytes"));
    }

    @Test
    public void rejectsOversizedChunkedResponseWhileStreaming(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setChunkedBody(ARTIFACT_JSON, 8)
                .addHeader("Content-Type", "application/json"));
        HarborClientImpl client = new HarborClientImpl(baseUrl(), null, false, false, 16);
        assertThrows(HarborException.class, () -> client.getArtifact("library", "ubuntu", "sha256:a1b2c3", null));
    }

    @Test
    public void acceptsResponseAtSizeLimit(JenkinsRule jenkins) throws Exception {
        byte[] body = ARTIFACT_JSON.getBytes(StandardCharsets.UTF_8);
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(ARTIFACT_JSON)
                .addHeader("Content-Type", "application/json"));
        HarborClientImpl client = new HarborClientImpl(baseUrl(), null, false, false, body.length);
        Artifact artifact = client.getArtifact("library", "ubuntu", "sha256:a1b2c3", null);
        assertEquals("sha256:a1b2c3", artifact.getDigest());
    }

    @Test
    public void scanOutcomeRequestsOnlyArtifactOverview(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(ARTIFACT_JSON)
                .addHeader("Content-Type", "application/json"));
        HarborServer harbor = new HarborServer("test", baseUrl(), null, false, false);
        ExecutableImage image = ExecutableImage.parse("registry.example.com/library/ubuntu", "sha256:a1b2c3");
        assertTrue(new HarborScanService().fetchScanOutcome(harbor, null, image) != null);
        String query = server.takeRequest().getPath().split("\\?", 2)[1];
        assertEquals("with_scan_overview=true", query);
    }

    @Test
    public void getArtifactBuildsUrlQueryAndHeaders(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(ARTIFACT_JSON)
                .addHeader("Content-Type", "application/json"));

        Map<String, String> extraParams = new HashMap<>();
        extraParams.put("with_scan_overview", "true");
        extraParams.put("page_size", "15");
        extraParams.put("page", "1");

        Artifact artifact = client(false).getArtifact("library", "ubuntu", "sha256:a1b2c3", extraParams);

        assertEquals("sha256:a1b2c3", artifact.getDigest());
        NativeReportSummary summary =
                artifact.getScanOverview().get("application/vnd.security.vulnerability.report; version=1.1");
        assertEquals(VulnerabilityScanStatus.SUCCESS, summary.getScanStatus());
        assertEquals(Severity.High, summary.getSeverity());
        assertEquals(3, summary.getSummary().getTotal());

        RecordedRequest request = server.takeRequest();
        // UriTemplate percent-encodes the colon in the digest reference; Harbor decodes it server-side.
        assertEquals(
                "/api/v2.0/projects/library/repositories/ubuntu/artifacts/sha256%3Aa1b2c3",
                request.getPath().split("\\?")[0]);
        String query = request.getPath().split("\\?", 2)[1];
        assertTrue(query.contains("with_scan_overview=true"));
        assertTrue(query.contains("page_size=15"));
        assertTrue(query.contains("page=1"));
        assertTrue(request.getHeader("X-Accept-Vulnerabilities")
                .contains("application/vnd.security.vulnerability.report; version=1.1"));
        assertNull(request.getHeader("Authorization"));
    }

    @Test
    public void getArtifactSendsBasicAuthWhenCredentialsProvided(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(ARTIFACT_JSON)
                .addHeader("Content-Type", "application/json"));

        client(true).getArtifact("library", "ubuntu", "sha256:a1b2c3", null);

        RecordedRequest request = server.takeRequest();
        String expected = "Basic "
                + Base64.getEncoder().encodeToString("harbor-admin:Harbor12345".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, request.getHeader("Authorization"));
    }

    @Test
    public void getProjectAutoScanReadsMetadataAndToleratesMissingValues(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"project_id\":1,\"name\":\"beijing\","
                        + "\"metadata\":{\"public\":\"true\",\"auto_scan\":\"true\"}}")
                .addHeader("Content-Type", "application/json"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"project_id\":2,\"name\":\"library\",\"metadata\":{\"public\":\"true\"}}")
                .addHeader("Content-Type", "application/json"));

        assertEquals(Boolean.TRUE, client(false).getProjectAutoScan("beijing"));
        assertEquals("/api/v2.0/projects/beijing", server.takeRequest().getPath());
        assertNull(client(false).getProjectAutoScan("library"));
        server.takeRequest();
    }

    @Test
    public void listAllRepositoriesParsesArray(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody(REPOSITORIES_JSON)
                .addHeader("Content-Type", "application/json"));

        Repository[] repositories = client(false).listAllRepositories();
        assertArrayEquals(
                new String[] {"ubuntu", "alpine"}, new String[] {repositories[0].getName(), repositories[1].getName()});
        assertEquals("/api/v2.0/repositories", server.takeRequest().getPath());
    }

    @Test
    public void nonSuccessResponseThrowsHarborRequestException(JenkinsRule jenkins) throws Exception {
        server.enqueue(
                new MockResponse().setResponseCode(404).setBody("{\"errors\":[{\"message\":\"artifact not found\"}]}"));

        HarborRequestException exception = assertThrows(
                HarborRequestException.class,
                () -> client(false).getArtifact("library", "ubuntu", "sha256:missing", null));
        assertEquals(404, exception.getHttpCode());
        assertTrue(exception.getMessage().contains("404"));
        assertFalse(exception.getMessage().contains("artifact not found"));
    }

    @Test
    public void getArtifactParsesAdditionLinksAndLegacyMimeOverview(JenkinsRule jenkins) throws Exception {
        String body = "{\"id\":1,\"digest\":\"sha256:a1b2c3\","
                + "\"addition_links\":{\"vulnerabilities\":{\"href\":\"/api/v2.0/projects/library/"
                + "repositories/ubuntu/artifacts/sha256:a1b2c3/additions/vulnerabilities\","
                + "\"absolute\":false}},"
                + "\"scan_overview\":{\"application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0\":"
                + "{\"scan_status\":\"Success\",\"severity\":\"Low\"}}}";
        server.enqueue(new MockResponse().setResponseCode(200).setBody(body));

        Artifact artifact = client(false).getArtifact("library", "ubuntu", "sha256:a1b2c3", null);
        assertTrue(artifact.getAdditionLinks().containsKey("vulnerabilities"));
        NativeReportSummary summary =
                artifact.getScanOverview().get("application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0");
        assertEquals(Severity.Low, summary.getSeverity());
    }

    @Test
    public void getVulnerabilitiesAdditionRequestsAndParsesPreferredReport(JenkinsRule jenkins) throws Exception {
        String report = "{\"application/vnd.security.vulnerability.report; version=1.1\":{"
                + "\"severity\":\"High\",\"scanner\":{\"name\":\"Trivy\",\"vendor\":\"Aqua\","
                + "\"version\":\"v0.76.2\"},\"vulnerabilities\":[{\"id\":\"CVE-2024-0001\","
                + "\"package\":\"openssl\",\"version\":\"1.0\",\"fix_version\":\"1.1\","
                + "\"severity\":\"High\",\"description\":\"test\","
                + "\"links\":[\"https://example.com/CVE-2024-0001\"]}]}}";
        server.enqueue(new MockResponse().setResponseCode(200).setBody(report));

        VulnerabilityReport parsed = client(false).getVulnerabilitiesAddition("library", "ubuntu", "sha256:a1b2c3");

        assertEquals(Severity.High, parsed.getSeverity());
        assertEquals("Trivy", parsed.getScanner().getName());
        assertEquals(1, parsed.getVulnerabilities().size());
        assertEquals("CVE-2024-0001", parsed.getVulnerabilities().get(0).getId());
        assertEquals("openssl", parsed.getVulnerabilities().get(0).getPackageName());
        assertEquals("1.1", parsed.getVulnerabilities().get(0).getFixVersion());

        RecordedRequest request = server.takeRequest();
        assertEquals(
                "/api/v2.0/projects/library/repositories/ubuntu/artifacts/sha256%3Aa1b2c3/additions/vulnerabilities",
                request.getPath());
        assertTrue(request.getHeader("X-Accept-Vulnerabilities").contains("version=1.1"));
    }

    @Test
    public void getVulnerabilitiesAdditionFallsBackToLegacyMime(JenkinsRule jenkins) throws Exception {
        String report = "{\"application/vnd.scanner.adapter.vuln.report.harbor+json; version=1.0\":{"
                + "\"severity\":\"Low\",\"vulnerabilities\":[]}}";
        server.enqueue(new MockResponse().setResponseCode(200).setBody(report));

        VulnerabilityReport parsed = client(false).getVulnerabilitiesAddition("library", "ubuntu", "sha256:a1b2c3");
        assertEquals(Severity.Low, parsed.getSeverity());
        assertTrue(parsed.getVulnerabilities().isEmpty());
    }

    @Test
    public void getVulnerabilitiesAdditionRejectsInvalidJson(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("not json"));
        assertThrows(
                io.jenkins.plugins.harbor.HarborException.class,
                () -> client(false).getVulnerabilitiesAddition("library", "ubuntu", "sha256:a1b2c3"));
    }

    @Test
    public void getArtifactDoubleEncodesNestedRepositoryName(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(ARTIFACT_JSON));

        client(false).getArtifact("myproject", "my/nested/image", "sha256:a1b2c3", null);

        RecordedRequest request = server.takeRequest();
        assertEquals(
                "/api/v2.0/projects/myproject/repositories/my%252Fnested%252Fimage/artifacts/sha256%3Aa1b2c3",
                request.getPath());
    }

    @Test
    public void listArtifactsDoubleEncodesNestedRepositoryName(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("[]"));

        client(false).listArtifacts("myproject", "my/nested/image", null);

        RecordedRequest request = server.takeRequest();
        assertEquals("/api/v2.0/projects/myproject/repositories/my%252Fnested%252Fimage/artifacts", request.getPath());
    }

    @Test
    public void getVulnerabilitiesAdditionDoubleEncodesNestedRepositoryName(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));

        client(false).getVulnerabilitiesAddition("myproject", "my/nested/image", "sha256:a1b2c3");

        RecordedRequest request = server.takeRequest();
        assertEquals(
                "/api/v2.0/projects/myproject/repositories/my%252Fnested%252Fimage/artifacts/sha256%3Aa1b2c3/additions/vulnerabilities",
                request.getPath());
    }

    @Test
    public void pingReturnsResponseBody(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("Pong"));

        assertEquals("Pong", client(false).getPing());
        assertEquals("/api/v2.0/ping", server.takeRequest().getPath());
    }

    @Test
    public void separateClientInstancesReuseSharedConnectionPool(JenkinsRule jenkins) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("Pong"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("Pong"));

        assertEquals("Pong", client(false).getPing());
        assertEquals("Pong", client(false).getPing());

        RecordedRequest first = server.takeRequest();
        RecordedRequest second = server.takeRequest();
        assertEquals(0, first.getSequenceNumber());
        assertTrue(
                second.getSequenceNumber() > 0,
                "separate HarborClientImpl instances should reuse the shared keep-alive connection");
    }

    @Test
    public void skipTlsVerifyClientsShareTrustAllTlsSettings(JenkinsRule jenkins) throws Exception {
        OkHttpClient first = okHttpClient(new HarborClientImpl(baseUrl(), null, true, false));
        OkHttpClient second = okHttpClient(new HarborClientImpl(baseUrl(), null, true, false));

        assertSame(first.sslSocketFactory(), second.sslSocketFactory());
        assertSame(first.hostnameVerifier(), second.hostnameVerifier());
    }

    @Test
    public void clientBoundsTotalRequestTimeWithCallTimeout(JenkinsRule jenkins) throws Exception {
        // readTimeout alone does not bound a slow-drip response; callTimeout must be set
        // so a stuck Harbor cannot hold a poll worker indefinitely (see #109).
        OkHttpClient client = okHttpClient(new HarborClientImpl(baseUrl(), null, false, false));
        assertTrue(client.callTimeoutMillis() > 0, "callTimeout should be configured");
        assertTrue(
                client.callTimeoutMillis() >= client.readTimeoutMillis(),
                "callTimeout should be at least the read timeout");
    }

    private static OkHttpClient okHttpClient(HarborClientImpl client) throws Exception {
        Field field = HarborClientImpl.class.getDeclaredField("httpClient");
        field.setAccessible(true);
        return (OkHttpClient) field.get(client);
    }
}
