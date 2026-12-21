package io.jenkins.plugins.harbor.domain;

/**
 * Terminal outcome recorded in the build scan report.
 */
public enum ReportDecision {
    /** Scan passed and the pipeline continued. */
    PASSED,
    /** At least one vulnerability at or above the threshold was found, but abortPipeline was false. */
    PASSED_WITH_FINDINGS,
    /** The pipeline failed because of the severity threshold. */
    FAILED,
    /** The scan or report could not be evaluated. */
    ERROR,
    /** Waiting for the scan or webhook timed out. */
    TIMED_OUT
}
