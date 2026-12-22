package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import java.util.Collections;

/**
 * Pure builder for persisted {@link ScanReport} instances, keeping report construction out of the
 * CPS orchestration class.
 */
public final class ScanReportFactory {
    private ScanReportFactory() {}

    public static ScanReport create(
            String serverName,
            String serverBaseUrl,
            ExecutableImage image,
            ScanOutcome outcome,
            ScanStatus scanStatus,
            long startedAt,
            long endedAt,
            Severity threshold,
            ThresholdSource thresholdSource,
            boolean abortPipeline,
            boolean risk,
            ReportDecision decision,
            String artifactUrl,
            HarborScanService.FindingResult findings,
            String message) {
        ScanReport.Builder builder = ScanReport.builder()
                .server(serverName, serverBaseUrl)
                .image(image)
                .outcome(outcome)
                .scanStatus(scanStatus)
                .startedAt(startedAt)
                .endedAt(endedAt)
                .policy(threshold, thresholdSource, abortPipeline, risk)
                .decision(decision)
                .harborArtifactUrl(artifactUrl)
                .findings(
                        findings == null ? Collections.emptyList() : findings.getFindings(),
                        findings != null && findings.isTruncated())
                .message(message);
        return builder.build();
    }
}
