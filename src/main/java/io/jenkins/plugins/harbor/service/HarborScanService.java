package io.jenkins.plugins.harbor.service;

import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.harbor.client.HarborClientImpl;
import io.jenkins.plugins.harbor.client.models.Artifact;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.VulnerabilityItem;
import io.jenkins.plugins.harbor.client.models.VulnerabilityReport;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.VulnerabilityFinding;
import java.io.IOException;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Harbor API operations used by the Pipeline step, mapping wire models to the plugin domain model.
 */
public class HarborScanService {
    public static final int MAX_STORED_FINDINGS = 200;
    private static final int MAX_TEXT_LENGTH = 2000;

    public HarborClientImpl newClient(HarborServer server, StandardUsernamePasswordCredentials credentials)
            throws NoSuchAlgorithmException, KeyManagementException {
        return new HarborClientImpl(
                server.getBaseUrl(), credentials, server.isSkipTlsVerify(), server.isDebugLogging());
    }

    /**
     * @return the scan outcome, or {@code null} when Harbor returned no scan overview
     */
    public ScanOutcome fetchScanOutcome(
            HarborServer server, StandardUsernamePasswordCredentials credentials, ExecutableImage image)
            throws IOException, NoSuchAlgorithmException, KeyManagementException {
        HarborClientImpl client = newClient(server, credentials);
        Map<String, String> extraParams = new LinkedHashMap<>();
        extraParams.put("with_scan_overview", "true");
        extraParams.put("page_size", "15");
        extraParams.put("page", "1");
        Artifact artifact =
                client.getArtifact(image.getProject(), image.getRepository(), image.getImageDigest(), extraParams);
        if (artifact == null) {
            return null;
        }
        NativeReportSummary summary = ScanOverviewResolver.select(artifact.getScanOverview());
        ScanOutcome outcome = ScanOverviewResolver.toOutcome(summary);
        if (outcome != null) {
            outcome.setVulnerabilityAdditionAvailable(artifact.getAdditionLinks() != null
                    && artifact.getAdditionLinks().containsKey("vulnerabilities"));
        }
        return outcome;
    }

    /**
     * Best-effort diagnostics query: the project's {@code auto_scan} metadata value.
     *
     * @return {@code true}/{@code false} when Harbor reports the setting, {@code null} when the
     *     query fails or the setting is absent; never throws
     */
    @Nullable
    public Boolean fetchProjectAutoScan(
            HarborServer server, StandardUsernamePasswordCredentials credentials, String projectName) {
        try {
            return newClient(server, credentials).getProjectAutoScan(projectName);
        } catch (Exception e) {
            return null;
        }
    }

    public FindingResult fetchFindings(
            HarborServer server,
            StandardUsernamePasswordCredentials credentials,
            ExecutableImage image,
            int maxFindings)
            throws IOException, NoSuchAlgorithmException, KeyManagementException {
        HarborClientImpl client = newClient(server, credentials);
        VulnerabilityReport report =
                client.getVulnerabilitiesAddition(image.getProject(), image.getRepository(), image.getImageDigest());
        if (report == null || report.getVulnerabilities() == null) {
            return new FindingResult(Collections.emptyList(), false);
        }
        int limit = Math.max(0, maxFindings);
        List<VulnerabilityFinding> findings = new ArrayList<>();
        boolean truncated = false;
        List<VulnerabilityItem> items = report.getVulnerabilities();
        for (int i = 0; i < items.size(); i++) {
            if (findings.size() >= limit) {
                truncated = true;
                break;
            }
            VulnerabilityItem item = items.get(i);
            if (item == null) {
                continue;
            }
            findings.add(new VulnerabilityFinding(
                    item.getId(),
                    item.getPackageName(),
                    item.getVersion(),
                    item.getFixVersion(),
                    item.getSeverity(),
                    abbreviate(item.getDescription()),
                    item.getLinks()));
        }
        return new FindingResult(findings, truncated);
    }

    private static String abbreviate(String value) {
        if (value == null || value.length() <= MAX_TEXT_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_TEXT_LENGTH) + "...";
    }

    public static final class FindingResult {
        private final List<VulnerabilityFinding> findings;
        private final boolean truncated;

        public FindingResult(List<VulnerabilityFinding> findings, boolean truncated) {
            this.findings = findings == null ? Collections.emptyList() : findings;
            this.truncated = truncated;
        }

        public List<VulnerabilityFinding> getFindings() {
            return findings;
        }

        public boolean isTruncated() {
            return truncated;
        }
    }
}
