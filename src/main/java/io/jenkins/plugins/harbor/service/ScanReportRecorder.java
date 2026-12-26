package io.jenkins.plugins.harbor.service;

import hudson.model.Run;
import io.jenkins.plugins.harbor.action.HarborScanReportAction;
import io.jenkins.plugins.harbor.domain.ScanReport;

/**
 * Attaches a persisted scan report action to a Jenkins build.
 */
public final class ScanReportRecorder {
    private ScanReportRecorder() {}

    public static void record(Run<?, ?> run, ScanReport report) {
        if (run == null || report == null) {
            return;
        }
        run.addOrReplaceAction(new HarborScanReportAction(report));
    }
}
