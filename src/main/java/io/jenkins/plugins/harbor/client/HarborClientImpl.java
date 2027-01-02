package io.jenkins.plugins.harbor.client;

import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.damnhandy.uri.template.UriTemplate;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.client.models.Artifact;
import io.jenkins.plugins.harbor.client.models.Repository;
import io.jenkins.plugins.harbor.client.models.VulnerabilityReport;
import io.jenkins.plugins.harbor.util.HarborConstants;
import io.jenkins.plugins.harbor.util.JsonParser;
import io.jenkins.plugins.okhttp.api.JenkinsOkHttpClient;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.logging.HttpLoggingInterceptor;

public class HarborClientImpl implements HarborClient {
    public static final int DEFAULT_MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    /**
     * Shared base client so per-request clients reuse one connection pool and dispatcher while
     * still deriving their own timeouts, TLS settings, authentication, and logging configuration.
     */
    private static final OkHttpClient SHARED_BASE_CLIENT =
            JenkinsOkHttpClient.newClientBuilder(new OkHttpClient()).build();

    private static final HostnameVerifier TRUST_ALL_HOSTNAME_VERIFIER = (hostname, session) -> true;
    private static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 30;
    private static final int DEFAULT_READ_TIMEOUT_SECONDS = 30;
    private static final int DEFAULT_WRITE_TIMEOUT_SECONDS = 30;
    // Bounds the total request time: readTimeout applies per socket read, so a
    // slow-drip response could otherwise hold a poll worker indefinitely.
    private static final int DEFAULT_CALL_TIMEOUT_SECONDS = 90;
    private static final String API_PING_PATH = "/ping";
    private static final String API_LIST_ALL_REPOSITORIES_PATH = "/repositories";
    private static final String API_LIST_ARTIFACTS_PATH =
            "/projects/{project_name}/repositories/{repository_name}/artifacts";
    private static final String API_GET_ARTIFACT_PATH =
            "/projects/{project_name}/repositories/{repository_name}/artifacts/{reference}";
    private static final String API_GET_PROJECT_PATH = "/projects/{project_name}";
    private static final String API_GET_VULNERABILITY_ADDITION_PATH =
            "/projects/{project_name}/repositories/{repository_name}/artifacts/{reference}/additions/vulnerabilities";
    private static volatile TrustAllTls trustAllTls;
    private final String baseUrl;
    private final OkHttpClient httpClient;
    private final long maxResponseBytes;

    public HarborClientImpl(
            String baseUrl,
            StandardUsernamePasswordCredentials credentials,
            boolean isSkipTlsVerify,
            boolean debugLogging)
            throws NoSuchAlgorithmException, KeyManagementException {
        this(baseUrl, credentials, isSkipTlsVerify, debugLogging, DEFAULT_MAX_RESPONSE_BYTES);
    }

    public HarborClientImpl(
            String baseUrl,
            StandardUsernamePasswordCredentials credentials,
            boolean isSkipTlsVerify,
            boolean debugLogging,
            long maxResponseBytes)
            throws NoSuchAlgorithmException, KeyManagementException {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be greater than zero");
        }
        String normalized = baseUrl == null ? "" : baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        this.baseUrl = normalized;
        this.maxResponseBytes = maxResponseBytes;

        OkHttpClient.Builder httpClientBuilder = SHARED_BASE_CLIENT.newBuilder();
        addTimeout(httpClientBuilder);
        skipTlsVerify(httpClientBuilder, isSkipTlsVerify);
        addAuthenticator(httpClientBuilder, credentials);
        enableDebugLogging(httpClientBuilder, debugLogging);
        this.httpClient = httpClientBuilder.build();
    }

    private OkHttpClient.Builder addTimeout(OkHttpClient.Builder httpClient) {
        httpClient.connectTimeout(DEFAULT_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        httpClient.readTimeout(DEFAULT_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        httpClient.writeTimeout(DEFAULT_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        httpClient.callTimeout(DEFAULT_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        httpClient.retryOnConnectionFailure(true);
        return httpClient;
    }

    private OkHttpClient.Builder skipTlsVerify(OkHttpClient.Builder httpClient, boolean isSkipTlsVerify)
            throws NoSuchAlgorithmException, KeyManagementException {
        if (isSkipTlsVerify) {
            TrustAllTls tls = trustAllTls();
            httpClient.sslSocketFactory(tls.socketFactory, tls.trustManager);
            httpClient.hostnameVerifier(TRUST_ALL_HOSTNAME_VERIFIER);
        }

        return httpClient;
    }

    @SuppressWarnings("lgtm[jenkins/unsafe-calls]")
    private static TrustAllTls trustAllTls() throws NoSuchAlgorithmException, KeyManagementException {
        TrustAllTls tls = trustAllTls;
        if (tls != null) {
            return tls;
        }
        synchronized (HarborClientImpl.class) {
            tls = trustAllTls;
            if (tls == null) {
                SSLContext sslContext = SSLContext.getInstance("TLS");
                X509TrustManager trustManager = new TrustAllX509TrustManager();
                sslContext.init(null, new TrustManager[] {trustManager}, new SecureRandom());
                tls = new TrustAllTls(sslContext.getSocketFactory(), trustManager);
                trustAllTls = tls;
            }
        }
        return tls;
    }

    private static final class TrustAllTls {
        private final SSLSocketFactory socketFactory;
        private final X509TrustManager trustManager;

        private TrustAllTls(SSLSocketFactory socketFactory, X509TrustManager trustManager) {
            this.socketFactory = socketFactory;
            this.trustManager = trustManager;
        }
    }

    private OkHttpClient.Builder addAuthenticator(
            OkHttpClient.Builder httpClientBuilder, StandardUsernamePasswordCredentials credentials) {
        if (credentials != null) {
            HarborInterceptor harborInterceptor = new HarborInterceptor(credentials);
            httpClientBuilder.addInterceptor(harborInterceptor);
        }

        return httpClientBuilder;
    }

    private OkHttpClient.Builder enableDebugLogging(OkHttpClient.Builder httpClient, boolean debugLogging) {
        if (debugLogging) {
            // BASIC only logs request line and response status; never log Authorization headers
            // or request/response bodies (which contain vulnerability details and credentials).
            HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor();
            loggingInterceptor.setLevel(HttpLoggingInterceptor.Level.BASIC);
            httpClient.addInterceptor(loggingInterceptor);
        }

        return httpClient;
    }

    private String getXAcceptVulnerabilities() {
        return String.format(
                "%s, %s",
                HarborConstants.HarborVulnerabilityReportV11MimeType, HarborConstants.HarborVulnReportv1MimeType);
    }

    @Override
    public VulnerabilityReport getVulnerabilitiesAddition(String projectName, String repositoryName, String reference)
            throws IOException {
        HttpUrl apiUrl = addQueryParameter(
                UriTemplate.fromTemplate(baseUrl + API_GET_VULNERABILITY_ADDITION_PATH)
                        .set("project_name", projectName)
                        .set("repository_name", encodeRepositoryName(repositoryName))
                        .set("reference", reference),
                null);
        String body = httpGet(apiUrl);
        Map<String, VulnerabilityReport> reports;
        try {
            reports = JsonParser.toJava(body, new TypeReference<Map<String, VulnerabilityReport>>() {});
        } catch (JsonProcessingException e) {
            throw new HarborException("Unable to parse Harbor vulnerability report.", e);
        }
        if (reports == null || reports.isEmpty()) {
            return null;
        }
        VulnerabilityReport report = reports.get(HarborConstants.HarborVulnerabilityReportV11MimeType);
        if (report != null) {
            return report;
        }
        report = reports.get(HarborConstants.HarborVulnReportv1MimeType);
        if (report != null) {
            return report;
        }
        for (Map.Entry<String, VulnerabilityReport> entry : new TreeMap<>(reports).entrySet()) {
            if (entry.getValue() != null) {
                return entry.getValue();
            }
        }
        return null;
    }

    @Override
    public String getPing() throws IOException {
        UriTemplate template = UriTemplate.fromTemplate(baseUrl + API_PING_PATH);
        HttpUrl apiUrl = HttpUrl.parse(template.expand());
        if (apiUrl != null) {
            return httpGet(apiUrl);
        }

        throw new HarborException(String.format("httpUrl is null, UriTemplate is %s.", template.expand()));
    }

    @Override
    public Repository[] listAllRepositories() throws IOException {
        HttpUrl apiUrl = addQueryParameter(
                UriTemplate.fromTemplate(baseUrl + API_LIST_ALL_REPOSITORIES_PATH), new HashMap<String, String>());
        return JsonParser.toJava(httpGet(apiUrl), Repository[].class);
    }

    @Override
    public Artifact[] listArtifacts(
            String projectName, String repositoryName, @Nullable Map<String, String> extraParams)
            throws HarborException, IOException {
        HttpUrl apiUrl = addQueryParameter(
                UriTemplate.fromTemplate(baseUrl + API_LIST_ARTIFACTS_PATH)
                        .set("project_name", projectName)
                        .set("repository_name", encodeRepositoryName(repositoryName)),
                extraParams);
        return JsonParser.toJava(httpGet(apiUrl), Artifact[].class);
    }

    @Override
    public Artifact getArtifact(
            String projectName, String repositoryName, String reference, @Nullable Map<String, String> extraParams)
            throws IOException {
        HttpUrl apiUrl = addQueryParameter(
                UriTemplate.fromTemplate(baseUrl + API_GET_ARTIFACT_PATH)
                        .set("project_name", projectName)
                        .set("repository_name", encodeRepositoryName(repositoryName))
                        .set("reference", reference),
                extraParams);
        return JsonParser.toJava(httpGet(apiUrl), Artifact.class);
    }

    @Override
    public Boolean getProjectAutoScan(String projectName) throws IOException {
        HttpUrl apiUrl = HttpUrl.parse(UriTemplate.fromTemplate(baseUrl + API_GET_PROJECT_PATH)
                .set("project_name", projectName)
                .expand());
        if (apiUrl == null) {
            throw new HarborException("The apiUrl is null in getProjectAutoScan method");
        }
        Map<String, Object> project =
                JsonParser.toJava(httpGet(apiUrl, true), new TypeReference<Map<String, Object>>() {});
        Object metadata = project == null ? null : project.get("metadata");
        if (!(metadata instanceof Map)) {
            return null;
        }
        Object autoScan = ((Map<?, ?>) metadata).get("auto_scan");
        if (autoScan == null) {
            return null;
        }
        String value = String.valueOf(autoScan).trim();
        if ("true".equalsIgnoreCase(value)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(value)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * Harbor API v2.0 requires repository names containing {@code /} to be URL-encoded twice.
     * {@link UriTemplate} encodes variables once during expansion, so pre-encode one level here.
     */
    private static String encodeRepositoryName(String repositoryName) {
        return URLEncoder.encode(repositoryName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private HttpUrl addQueryParameter(UriTemplate template, @Nullable Map<String, String> extraParams) {
        HttpUrl httpUrl = HttpUrl.parse(template.expand());
        if (httpUrl != null) {
            HttpUrl.Builder httpBuilder = httpUrl.newBuilder();
            if (extraParams != null) {
                for (Map.Entry<String, String> param : extraParams.entrySet()) {
                    httpBuilder.addQueryParameter(param.getKey(), param.getValue());
                }
            }
            return httpBuilder.build();
        } else {
            throw new HarborException(String.format("httpUrl is null, UriTemplate is %s.", template.expand()));
        }
    }

    private String httpGet(HttpUrl httpUrl) throws IOException {
        return httpGet(httpUrl, false);
    }

    private String httpGet(HttpUrl httpUrl, boolean projectName) throws IOException {
        Request request = new Request.Builder()
                .url(httpUrl.url())
                .header("X-Accept-Vulnerabilities", getXAcceptVulnerabilities())
                .build();
        if (projectName) {
            request = request.newBuilder().header("X-Is-Resource-Name", "true").build();
        }
        try (Response response = httpClient.newCall(request).execute()) {
            if (response.isSuccessful()) {
                return readBoundedBody(httpUrl, response.body());
            }
            // Do not read or include the raw response body in exceptions: it may contain
            // details that should not end up in build logs or persisted reports.
            String message = response.message() == null ? "" : response.message();
            throw new HarborRequestException(
                    response.code(),
                    String.format(
                            "The server(%s) api response failed with HTTP %d %s.", httpUrl, response.code(), message));
        }
    }

    private String readBoundedBody(HttpUrl httpUrl, ResponseBody responseBody) throws IOException {
        if (responseBody == null) {
            return "";
        }
        long contentLength = responseBody.contentLength();
        if (contentLength > maxResponseBytes) {
            throw oversizedResponse(httpUrl);
        }
        Charset charset = StandardCharsets.UTF_8;
        okhttp3.MediaType contentType = responseBody.contentType();
        if (contentType != null) {
            Charset declared = contentType.charset(StandardCharsets.UTF_8);
            if (declared != null) {
                charset = declared;
            }
        }
        int initialCapacity = contentLength > 0 && contentLength <= Integer.MAX_VALUE ? (int) contentLength : 8192;
        ByteArrayOutputStream output = new ByteArrayOutputStream(initialCapacity);
        byte[] buffer = new byte[8192];
        long total = 0;
        try (InputStream input = responseBody.byteStream()) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxResponseBytes) {
                    throw oversizedResponse(httpUrl);
                }
                output.write(buffer, 0, read);
            }
        }
        return new String(output.toByteArray(), charset);
    }

    private HarborException oversizedResponse(HttpUrl httpUrl) {
        return new HarborException(String.format(
                "The Harbor API response from %s exceeds the maximum allowed size of %d bytes.",
                httpUrl, maxResponseBytes));
    }

    private static final class TrustAllX509TrustManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // explicitly opt-in insecure compatibility mode
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // explicitly opt-in insecure compatibility mode
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
