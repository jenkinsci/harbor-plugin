package io.jenkins.plugins.harbor.steps;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.AbortException;
import hudson.EnvVars;
import hudson.Launcher;
import hudson.model.Run;
import hudson.model.TaskListener;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.action.HarborBuildBadgeAction;
import io.jenkins.plugins.harbor.action.HarborWebHookAction;
import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.EventType;
import io.jenkins.plugins.harbor.action.model.Resource;
import io.jenkins.plugins.harbor.client.HarborRequestException;
import io.jenkins.plugins.harbor.client.models.NativeReportSummary;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.domain.ReportDecision;
import io.jenkins.plugins.harbor.domain.ScanOutcome;
import io.jenkins.plugins.harbor.domain.ScanReport;
import io.jenkins.plugins.harbor.domain.ScanStatus;
import io.jenkins.plugins.harbor.domain.ThresholdSource;
import io.jenkins.plugins.harbor.domain.VulnerabilitySummary;
import io.jenkins.plugins.harbor.domain.WaitingPolicy;
import io.jenkins.plugins.harbor.service.HarborApiRetry;
import io.jenkins.plugins.harbor.service.HarborScanService;
import io.jenkins.plugins.harbor.service.HarborUrlBuilder;
import io.jenkins.plugins.harbor.service.ImageResolver;
import io.jenkins.plugins.harbor.service.PollScheduler;
import io.jenkins.plugins.harbor.service.ScanDecisionAggregator;
import io.jenkins.plugins.harbor.service.ScanOverviewResolver;
import io.jenkins.plugins.harbor.service.ScanReportFactory;
import io.jenkins.plugins.harbor.service.ScanReportRecorder;
import io.jenkins.plugins.harbor.service.ScanSummaryFormatter;
import io.jenkins.plugins.harbor.service.SeverityPolicy;
import io.jenkins.plugins.harbor.service.TimeoutScheduler;
import io.jenkins.plugins.harbor.service.WaitingPolicyResolver;
import io.jenkins.plugins.harbor.service.WebhookEventExecutor;
import io.jenkins.plugins.harbor.service.WebhookEventValidator;
import io.jenkins.plugins.harbor.util.DurationParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.jenkinsci.plugins.workflow.support.actions.PauseAction;

/**
 * CPS orchestration for {@code waitForHarborWebHook}. Delegates image resolution, Harbor API
 * access, policy evaluation, and report construction to pure services and keeps only serializable
 * state in fields.
 */
public class WaitForHarborWebhookExecution extends StepExecution implements Consumer<HarborWebhookEvent> {
    private static final long serialVersionUID = 1L;
    private static final Logger logger = Logger.getLogger(WaitForHarborWebhookExecution.class.getName());
    private static final long WEBHOOK_RETRY_DELAY_MILLIS = 250L;

    private final WaitForHarborWebhookStep waitForHarborWebhookStep;
    private ExecutableImage image;
    private String serverName;
    private String serverBaseUrl;
    private Severity effectiveThreshold;
    private ThresholdSource thresholdSource;
    private WaitingPolicy waitingPolicy;
    private long scanStartedAt;
    private long deadlineEpochMillis;
    private long pollIntervalMillis;
    private boolean completed;
    private boolean paused;
    private boolean waiting;
    private boolean vulnerabilityAdditionAvailable;
    private boolean missingScanOverviewLogged;
    private transient ScheduledFuture<?> timeoutFuture;
    private transient PollScheduler.Handle pollFuture;
    private transient ScheduledFuture<?> webhookRetryFuture;
    private transient HarborWebhookEvent pendingWebhookRetry;
    private transient volatile boolean stopped;

    public WaitForHarborWebhookExecution(StepContext context, WaitForHarborWebhookStep waitForHarborWebhookStep) {
        super(context);
        this.waitForHarborWebhookStep = waitForHarborWebhookStep;
    }

    @Override
    public boolean start() throws Exception {
        registerListener();
        try {
            initialize();
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            complete(
                    null,
                    new AbortException("Failed to initialize Harbor scan step: " + describe(e)),
                    buildReport(
                            null,
                            new HarborScanService.FindingResult(Collections.emptyList(), false),
                            ReportDecision.ERROR,
                            true,
                            describe(e)));
            return true;
        }
        scheduleTimeout();
        try {
            if (checkScanStatus()) {
                return true;
            }
        } catch (RuntimeException e) {
            complete(
                    null,
                    new AbortException("Harbor scan failed: " + describe(e)),
                    buildReport(
                            null,
                            new HarborScanService.FindingResult(Collections.emptyList(), false),
                            ReportDecision.ERROR,
                            true,
                            describe(e)));
            return true;
        }

        if (isCompleted()) {
            return true;
        }
        HarborWebhookEvent cached = cachedWebhookEvent();
        if (cached != null && handleWebhookEvent(cached)) {
            return true;
        }
        writeLog(
                "Waiting for Harbor scan result for '%s' (timeout %s, poll interval %s)%n",
                image.getImageName(),
                waitingPolicy.getTimeout(),
                pollIntervalMillis > 0 ? waitingPolicy.getPollInterval() : "disabled");
        synchronized (this) {
            if (completed || stopped) {
                return true;
            }
            requireContext(FlowNode.class).addAction(new PauseAction("Harbor Scanner analysis"));
            paused = true;
            waiting = true;
        }
        schedulePoll();
        // A webhook event may have arrived before waiting became true; accept() leaves it in the
        // cache for the step to consume. Check once more after publishing the waiting state.
        cached = cachedWebhookEvent();
        if (cached != null && handleWebhookEvent(cached)) {
            return true;
        }
        return isCompleted();
    }

    private void initialize() throws Exception {
        Run<?, ?> run = requireContext(Run.class);
        Launcher launcher = requireContext(Launcher.class);
        EnvVars env = requireContext(EnvVars.class);
        image = new ImageResolver()
                .resolve(
                        waitForHarborWebhookStep.getFullImageName(),
                        waitForHarborWebhookStep.getImageDigest(),
                        run,
                        launcher,
                        env);

        HarborServer server =
                HarborPluginGlobalConfiguration.getHarborServerByName(waitForHarborWebhookStep.getServer());
        serverName = server.getName();
        serverBaseUrl = server.getBaseUrl();
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        SeverityPolicy.ResolvedThreshold resolved = SeverityPolicy.resolve(
                waitForHarborWebhookStep.getSeverity(),
                server.getSeverity(),
                config == null ? null : config.getSeverity());
        effectiveThreshold = resolved.getThreshold();
        thresholdSource = resolved.getSource();
        waitingPolicy = WaitingPolicyResolver.resolve(
                waitForHarborWebhookStep.getTimeout(),
                server.getTimeout(),
                config == null ? null : config.getTimeout(),
                waitForHarborWebhookStep.getPollInterval(),
                server.getPollInterval(),
                config == null ? null : config.getPollInterval(),
                waitForHarborWebhookStep.getAbortPipeline(),
                server.getAbortPipeline());
        scanStartedAt = System.currentTimeMillis();
        deadlineEpochMillis = scanStartedAt + parseTimeoutMillis();
        pollIntervalMillis = DurationParser.parsePollIntervalMillis(waitingPolicy.getPollInterval());

        writeLog(
                "Using acceptable severity threshold '%s' (%s)%n",
                effectiveThreshold.getSeverity(), thresholdSource.getDisplayName());
        writeLog(
                "Using timeout '%s' (%s), poll interval %s (%s), abort pipeline %s (%s)%n",
                waitingPolicy.getTimeout(),
                waitingPolicy.getTimeoutSource().getDisplayName(),
                pollIntervalMillis > 0 ? waitingPolicy.getPollInterval() : "disabled",
                waitingPolicy.getPollIntervalSource().getDisplayName(),
                waitingPolicy.isAbortPipeline(),
                waitingPolicy.getAbortPipelineSource().getDisplayName());
        String artifactUrl = HarborUrlBuilder.artifactUrl(serverBaseUrl, image);
        if (!artifactUrl.isEmpty()) {
            run.addOrReplaceAction(new HarborBuildBadgeAction(artifactUrl));
        }
    }

    private boolean checkScanStatus() {
        synchronized (this) {
            if (completed) {
                return true;
            }
        }
        writeLog(
                "Checking scan status of Harbor artifact '%s' on server '%s'%n",
                image.getImageName(), image.getRegistry());
        HarborServer server = HarborPluginGlobalConfiguration.getHarborServerByName(serverName);
        StandardUsernamePasswordCredentials credentials = getCredentials();
        ScanOutcome outcome;
        try {
            outcome = fetchScanOutcomeWithRetry(server, credentials);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (isCompleted()) {
                return true;
            }
            String message = "Failed to query Harbor scan status for '" + image.getImageName() + "': " + describe(e);
            complete(
                    null,
                    new AbortException(message),
                    buildReport(
                            null,
                            new HarborScanService.FindingResult(Collections.emptyList(), false),
                            ReportDecision.ERROR,
                            true,
                            message));
            return true;
        }
        if (isCompleted()) {
            return true;
        }
        if (outcome == null) {
            logMissingScanOverview(server, credentials);
            return false;
        }
        vulnerabilityAdditionAvailable = outcome.isVulnerabilityAdditionAvailable();
        return evaluateOutcome(outcome);
    }

    /**
     * Emits actionable diagnostics when Harbor reports no scan overview for the artifact: the
     * project's auto-scan setting (best effort), the Harbor UI artifact URL, and how to trigger a
     * scan manually. Logged once per execution to avoid flooding the log while polling.
     */
    private void logMissingScanOverview(HarborServer server, StandardUsernamePasswordCredentials credentials) {
        if (missingScanOverviewLogged) {
            return;
        }
        missingScanOverviewLogged = true;
        StringBuilder message = new StringBuilder();
        message.append("Harbor returned no scan overview for artifact '")
                .append(image.getImageName())
                .append("' (project '")
                .append(image.getProject())
                .append("').");
        Boolean autoScan = new HarborScanService().fetchProjectAutoScan(server, credentials, image.getProject());
        if (autoScan == null) {
            message.append(" Could not read the project auto-scan setting.");
        } else if (!autoScan) {
            message.append(" Automatic image scanning is DISABLED for project '")
                    .append(image.getProject())
                    .append("' in Harbor. Enable it in the Harbor project configuration.");
        } else {
            message.append(" The project has automatic scanning enabled, but this artifact has not been scanned.");
        }
        String artifactUrl = HarborUrlBuilder.artifactUrl(server.getBaseUrl(), image);
        if (!artifactUrl.isEmpty()) {
            message.append(" View it in Harbor: ").append(artifactUrl);
        }
        message.append(" If the image was pushed by an earlier build, re-pushing the same digest and tag does not ")
                .append("trigger a new scan; trigger one manually with POST ")
                .append("/api/v2.0/projects/")
                .append(image.getProject())
                .append("/repositories/")
                .append(image.getRepository())
                .append("/artifacts/")
                .append(image.getImageDigest())
                .append("/scan or use the Scan button in the Harbor UI.");
        writeLog("%s%n", message.toString());
    }

    private ScanOutcome fetchScanOutcomeWithRetry(HarborServer server, StandardUsernamePasswordCredentials credentials)
            throws Exception {
        Exception lastFailure = null;
        for (int attempt = 1; attempt <= HarborApiRetry.DEFAULT_MAX_ATTEMPTS; attempt++) {
            if (isCompleted()) {
                return null;
            }
            try {
                return new HarborScanService().fetchScanOutcome(server, credentials, image);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    throw e;
                }
                lastFailure = e;
                if (!HarborApiRetry.isRetryable(e) || attempt >= HarborApiRetry.DEFAULT_MAX_ATTEMPTS || isCompleted()) {
                    throw e;
                }
                long remaining = deadlineEpochMillis - System.currentTimeMillis();
                if (remaining <= 0) {
                    throw e;
                }
                long delay = Math.min(
                        HarborApiRetry.delayMillis(attempt, HarborApiRetry.DEFAULT_BASE_DELAY_MILLIS), remaining);
                writeLog(
                        "Transient Harbor API failure for '%s' (%s); retrying in %dms (attempt %d/%d)%n",
                        image.getImageName(), describe(e), delay, attempt + 1, HarborApiRetry.DEFAULT_MAX_ATTEMPTS);
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
            }
        }
        throw lastFailure == null ? new HarborException("Harbor API request failed") : lastFailure;
    }

    private boolean evaluateOutcome(ScanOutcome outcome) {
        return evaluateOutcome(outcome, null);
    }

    private boolean evaluateOutcome(ScanOutcome outcome, HarborWebhookEvent sourceEvent) {
        synchronized (this) {
            if (completed) {
                return true;
            }
        }
        writeLog(
                "Harbor artifact '%s' scan result is '%s'%n",
                image.getImageName(), outcome.getScanStatus().getDisplayValue());
        if (outcome.getScanStatus().isPending()) {
            return false;
        }
        if (outcome.getScanStatus().isFailure()) {
            if (sourceEvent != null && !isCurrentWebhookEvent(sourceEvent)) {
                logger.fine("Discarding superseded Harbor webhook event for " + image.getImageName());
                return false;
            }
            String message = "Trivy analysis '" + image.getImageName() + "' failed: "
                    + outcome.getScanStatus().getDisplayValue();
            return complete(
                    sourceEvent,
                    null,
                    new AbortException(message),
                    buildReport(
                            outcome,
                            new HarborScanService.FindingResult(Collections.emptyList(), false),
                            ReportDecision.ERROR,
                            true,
                            message));
        }

        Severity severity = outcome.getSeverity() == null ? Severity.Unknown : outcome.getSeverity();
        writeLog("Harbor artifact '%s' scan completed. Severity is %s%n", image.getImageName(), severity.getSeverity());
        boolean risk = SeverityPolicy.isRisk(severity, effectiveThreshold);
        ReportDecision decision = SeverityPolicy.decide(severity, effectiveThreshold, waitingPolicy.isAbortPipeline());
        HarborScanService.FindingResult findings = fetchFindings();
        if (sourceEvent != null && !isCurrentWebhookEvent(sourceEvent)) {
            logger.fine("Discarding superseded Harbor webhook event for " + image.getImageName());
            return false;
        }
        ScanReport report = buildReport(outcome, findings, decision, risk, null);
        writeLog("%s%n", ScanSummaryFormatter.consoleSummary(report));
        if (decision == ReportDecision.FAILED) {
            return complete(sourceEvent, null, new AbortException(ScanSummaryFormatter.failureMessage(report)), report);
        }
        return complete(sourceEvent, severity, null, report);
    }

    private HarborScanService.FindingResult fetchFindings() {
        if (!vulnerabilityAdditionAvailable) {
            return new HarborScanService.FindingResult(Collections.emptyList(), false);
        }
        try {
            HarborServer server = HarborPluginGlobalConfiguration.getHarborServerByName(serverName);
            return new HarborScanService()
                    .fetchFindings(server, getCredentials(), image, HarborScanService.MAX_STORED_FINDINGS);
        } catch (Exception e) {
            logger.log(Level.FINE, "Unable to fetch Harbor vulnerability details for " + image.getImageName(), e);
            return new HarborScanService.FindingResult(Collections.emptyList(), false);
        }
    }

    private ScanReport buildReport(
            ScanOutcome outcome,
            HarborScanService.FindingResult findings,
            ReportDecision decision,
            boolean risk,
            String message) {
        boolean abort = waitingPolicy == null ? true : waitingPolicy.isAbortPipeline();
        return ScanReportFactory.create(
                serverName,
                serverBaseUrl,
                image,
                outcome,
                outcome == null ? ScanStatus.UNKNOWN : outcome.getScanStatus(),
                scanStartedAt,
                System.currentTimeMillis(),
                effectiveThreshold,
                thresholdSource,
                abort,
                risk,
                decision,
                HarborUrlBuilder.artifactUrl(serverBaseUrl, image),
                findings,
                message);
    }

    private void complete(Object successValue, Throwable failure, ScanReport report) {
        complete(null, successValue, failure, report);
    }

    /**
     * Atomically verifies that a webhook-sourced completion is still backed by the latest cached
     * event before switching the execution to completed. Cache updates and this transition share
     * {@link HarborWebHookAction#getEventCacheLock()} so a newer event cannot slip between the
     * check and completion. Lock order is {@code EVENT_CACHE_LOCK} then {@code this} (matching
     * {@link #isCurrentWebhookEventLocked}).
     *
     * @return {@code false} when the source event was superseded and nothing was completed
     */
    private boolean complete(
            HarborWebhookEvent sourceEvent, Object successValue, Throwable failure, ScanReport report) {
        synchronized (HarborWebHookAction.getEventCacheLock()) {
            synchronized (this) {
                if (completed || stopped) {
                    return true;
                }
                if (sourceEvent != null && !isCurrentWebhookEventLocked(sourceEvent)) {
                    logger.fine("Discarding superseded Harbor webhook event for "
                            + (image == null ? "<unknown>" : image.getImageName()));
                    return false;
                }
                completed = true;
                waiting = false;
            }
        }
        cancelTimeout();
        cancelPoll();
        cancelWebhookRetry();
        HarborWebHookAction action = HarborWebHookAction.get();
        if (action != null) {
            action.removeListener(this);
        }
        endPauseIfNeeded();
        recordReport(report);
        if (failure != null) {
            getContext().onFailure(failure);
        } else {
            getContext().onSuccess(successValue);
        }
        return true;
    }

    private void recordReport(ScanReport report) {
        try {
            Run<?, ?> run = getContext().get(Run.class);
            ScanReportRecorder.record(run, report);
        } catch (Exception e) {
            logger.log(Level.FINE, "Unable to attach Harbor scan report to build", e);
        }
    }

    private void endPauseIfNeeded() {
        synchronized (this) {
            if (!paused) {
                return;
            }
            paused = false;
        }
        try {
            FlowNode node = getContext().get(FlowNode.class);
            if (node != null) {
                PauseAction.endCurrentPause(node);
            }
        } catch (Exception e) {
            logger.log(Level.FINE, "Unable to end Harbor scan pause action", e);
        }
    }

    private HarborWebhookEvent cachedWebhookEvent() {
        if (image == null) {
            return null;
        }
        HarborWebHookAction action = HarborWebHookAction.get();
        return action == null ? null : action.getWebhookEventForDigest(image.getImageDigest());
    }

    private boolean isCurrentWebhookEvent(HarborWebhookEvent event) {
        if (event == null || image == null) {
            return false;
        }
        synchronized (HarborWebHookAction.getEventCacheLock()) {
            return isCurrentWebhookEventLocked(event);
        }
    }

    private boolean isCurrentWebhookEventLocked(HarborWebhookEvent event) {
        if (event == null || image == null) {
            return false;
        }
        HarborWebhookEvent cached = cachedWebhookEvent();
        if (cached != null) {
            return cached == event;
        }
        // Fallback when the cache entry was evicted or expired while the event was in flight:
        // treat the event as current unless a newer rejected event is still waiting for retry.
        synchronized (this) {
            return pendingWebhookRetry == null || pendingWebhookRetry == event;
        }
    }

    private boolean handleWebhookEvent(HarborWebhookEvent event) {
        if (event == null || image == null) {
            return false;
        }
        if (!isCurrentWebhookEvent(event)) {
            logger.fine("Ignoring superseded Harbor webhook event for " + event.getImageName());
            return false;
        }
        if (!validateWebhook(event)) {
            return false;
        }
        EventType eventType = event.getWebhookEventPayload().getType();
        if (eventType == null || !eventType.isTerminalScanEvent()) {
            logger.fine("Ignoring Harbor webhook event type " + eventType);
            return false;
        }
        List<Resource> matchingResources = event.getResourcesForDigest(image.getImageDigest());
        if (matchingResources.isEmpty()) {
            logger.fine("Ignoring Harbor webhook event for a different digest");
            return false;
        }

        // Failed and stopped scans are terminal outcomes in their own right. Harbor may not
        // include a scan_overview for these events, so do not require one to fail the Pipeline.
        if (eventType == EventType.SCANNING_FAILED || eventType == EventType.SCANNING_STOPPED) {
            ScanStatus status = eventType == EventType.SCANNING_FAILED ? ScanStatus.ERROR : ScanStatus.STOPPED;
            ScanOutcome outcome =
                    new ScanOutcome(status, null, VulnerabilitySummary.empty(), null, null, null, null, 0L, null, null);
            return evaluateOutcome(outcome, event);
        }

        List<ScanOutcome> outcomes = new ArrayList<>();
        for (Resource resource : matchingResources) {
            NativeReportSummary summary = ScanOverviewResolver.select(resource.getScanOverview());
            if (summary == null) {
                String message = "The harbor webhook payload exception, Unable to get scan overview.";
                return complete(
                        event,
                        null,
                        new AbortException(message),
                        buildReport(
                                null,
                                new HarborScanService.FindingResult(Collections.emptyList(), false),
                                ReportDecision.ERROR,
                                true,
                                message));
            }
            outcomes.add(ScanOverviewResolver.toOutcome(summary));
        }

        ScanOutcome selected = ScanDecisionAggregator.select(outcomes);
        if (selected == null) {
            // Still pending: keep the listener and timeout in place without ending the pause.
            return false;
        }
        return evaluateOutcome(selected, event);
    }

    private void registerListener() {
        HarborWebHookAction action = HarborWebHookAction.get();
        if (action != null) {
            action.addListener(this);
        }
    }

    private boolean validateWebhook(HarborWebhookEvent harborWebhookEvent) {
        String error = WebhookEventValidator.validationError(
                harborWebhookEvent, image == null ? null : image.getImageDigest());
        if (error != null) {
            logger.fine("Rejected invalid Harbor webhook event: " + error);
            return false;
        }
        return true;
    }

    private void scheduleTimeout() {
        cancelTimeout();
        if (isCompleted()) {
            return;
        }
        if (deadlineEpochMillis <= 0) {
            deadlineEpochMillis = System.currentTimeMillis() + parseTimeoutMillis();
        }
        long delay = Math.max(0L, deadlineEpochMillis - System.currentTimeMillis());
        timeoutFuture = TimeoutScheduler.schedule(this::onTimeout, delay);
    }

    private long parseTimeoutMillis() {
        String timeout = waitingPolicy == null ? null : waitingPolicy.getTimeout();
        return DurationParser.parseMillisOrDefault(timeout);
    }

    private void cancelTimeout() {
        ScheduledFuture<?> future = timeoutFuture;
        if (future != null) {
            future.cancel(false);
            timeoutFuture = null;
        }
    }

    private void schedulePoll() {
        cancelPoll();
        if (pollIntervalMillis <= 0 || isCompleted()) {
            return;
        }
        synchronized (this) {
            if (completed || stopped || !waiting) {
                return;
            }
        }
        pollFuture = PollScheduler.schedule(this::onPoll, pollIntervalMillis);
    }

    private void cancelPoll() {
        PollScheduler.Handle future = pollFuture;
        if (future != null) {
            future.cancel();
            pollFuture = null;
        }
    }

    private void cancelWebhookRetry() {
        synchronized (this) {
            ScheduledFuture<?> future = webhookRetryFuture;
            if (future != null) {
                future.cancel(false);
                webhookRetryFuture = null;
            }
            pendingWebhookRetry = null;
        }
    }

    private void onPoll() {
        if (isCompleted()) {
            return;
        }
        synchronized (this) {
            if (completed || !waiting) {
                return;
            }
        }
        boolean done;
        try {
            done = checkScanStatus();
        } catch (RuntimeException e) {
            logger.log(
                    Level.FINE,
                    "Harbor scan poll failed for " + (image == null ? "<unknown>" : image.getImageName()),
                    e);
            done = false;
        }
        if (!done && !isCompleted()) {
            // A webhook event may have been cached while async dispatch was saturated or missed.
            HarborWebhookEvent cached = cachedWebhookEvent();
            if (cached != null) {
                try {
                    done = handleWebhookEvent(cached);
                } catch (RuntimeException e) {
                    logger.log(
                            Level.FINE,
                            "Harbor cached webhook handling failed for "
                                    + (image == null ? "<unknown>" : image.getImageName()),
                            e);
                }
            }
        }
        if (done || isCompleted()) {
            return;
        }
        try {
            synchronized (this) {
                if (!completed && !stopped && waiting) {
                    schedulePoll();
                }
            }
        } catch (RuntimeException e) {
            String message = "Failed to schedule Harbor scan poll: " + describe(e);
            logger.log(Level.WARNING, message, e);
            complete(
                    null,
                    new AbortException(message),
                    buildReport(
                            null,
                            new HarborScanService.FindingResult(Collections.emptyList(), false),
                            ReportDecision.ERROR,
                            true,
                            message));
        }
    }

    private void onTimeout() {
        if (isCompleted()) {
            return;
        }
        String message = String.format(
                "Timed out waiting for Harbor scan result for image '%s' after %s",
                image == null ? "<unknown>" : image.getImageName(),
                waitingPolicy == null ? "the configured timeout" : waitingPolicy.getTimeout());
        complete(
                null,
                new AbortException(message),
                buildReport(
                        null,
                        new HarborScanService.FindingResult(Collections.emptyList(), false),
                        ReportDecision.TIMED_OUT,
                        true,
                        message));
    }

    private StandardUsernamePasswordCredentials getCredentials() {
        String credentialsId = waitForHarborWebhookStep.getCredentialsId();
        if (credentialsId == null || credentialsId.trim().isEmpty()) {
            return null;
        }
        try {
            Run<?, ?> run = getContext().get(Run.class);
            if (run == null) {
                return null;
            }
            return CredentialsProvider.findCredentialById(
                    credentialsId, StandardUsernamePasswordCredentials.class, run, Collections.emptyList());
        } catch (Exception e) {
            logger.log(Level.FINE, "Unable to resolve Harbor credentials", e);
            return null;
        }
    }

    private static String describe(Throwable throwable) {
        if (throwable == null) {
            return "unknown error";
        }
        if (throwable instanceof HarborRequestException) {
            return "Harbor API request failed with HTTP " + ((HarborRequestException) throwable).getHttpCode();
        }
        if (throwable instanceof HarborException) {
            return throwable.getMessage() == null ? throwable.getClass().getSimpleName() : throwable.getMessage();
        }
        String message = throwable.getMessage();
        return message == null || message.isEmpty() ? throwable.getClass().getSimpleName() : message;
    }

    @Override
    public void stop(@NonNull Throwable cause) throws Exception {
        synchronized (this) {
            stopped = true;
            waiting = false;
        }
        cancelTimeout();
        cancelPoll();
        cancelWebhookRetry();
        endPauseIfNeeded();
        HarborWebHookAction action = HarborWebHookAction.get();
        if (action != null) {
            action.removeListener(this);
        }
        super.stop(cause);
    }

    @Override
    public void onResume() {
        try {
            if (isCompleted()) {
                super.onResume();
                return;
            }
            registerListener();
            scheduleTimeout();
            boolean resumeNeeded;
            synchronized (this) {
                resumeNeeded = !completed;
                if (resumeNeeded) {
                    paused = true;
                    waiting = true;
                }
            }
            if (resumeNeeded && !checkScanStatus() && !isCompleted()) {
                HarborWebhookEvent cached = cachedWebhookEvent();
                if (cached != null) {
                    handleWebhookEvent(cached);
                }
                if (!isCompleted()) {
                    schedulePoll();
                }
            }
            super.onResume();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to restore Harbor webhook step", e);
        }
    }

    @Override
    public void accept(HarborWebhookEvent harborWebhookEvent) {
        if (harborWebhookEvent == null || image == null || isCompleted()) {
            return;
        }
        if (harborWebhookEvent.getResourcesForDigest(image.getImageDigest()).isEmpty()) {
            logger.fine("Ignoring Harbor webhook event for a different image digest");
            return;
        }
        EventType eventType = harborWebhookEvent.getWebhookEventPayload() == null
                ? null
                : harborWebhookEvent.getWebhookEventPayload().getType();
        if (eventType == null || !eventType.isTerminalScanEvent()) {
            logger.fine("Ignoring Harbor webhook event type " + eventType);
            return;
        }
        if (!validateWebhook(harborWebhookEvent)) {
            return;
        }
        synchronized (this) {
            if (completed || stopped || !waiting) {
                // start()/onResume() is still checking Harbor and will consume the cached event,
                // or the execution has already finished.
                return;
            }
        }
        if (WebhookEventExecutor.execute(() -> handleWebhookEventAsync(harborWebhookEvent))) {
            logger.info("Handling Harbor webhook event " + eventType + " for " + harborWebhookEvent.getImageName());
        } else {
            logger.fine("Deferring Harbor webhook event handling until the executor has capacity for "
                    + harborWebhookEvent.getImageName());
            scheduleWebhookRetry(harborWebhookEvent);
        }
    }

    private void scheduleWebhookRetry(HarborWebhookEvent event) {
        synchronized (this) {
            if (completed || stopped || !waiting) {
                return;
            }
            // Always keep the latest rejected event so a newer terminal webhook is not masked by
            // an older one while the executor is saturated.
            pendingWebhookRetry = event;
            scheduleWebhookRetryLocked();
        }
    }

    private void scheduleWebhookRetryLocked() {
        if (webhookRetryFuture != null && !webhookRetryFuture.isDone()) {
            return;
        }
        webhookRetryFuture = TimeoutScheduler.schedule(this::retryPendingWebhook, WEBHOOK_RETRY_DELAY_MILLIS);
    }

    private void retryPendingWebhook() {
        HarborWebhookEvent event;
        synchronized (this) {
            webhookRetryFuture = null;
            if (completed || stopped || !waiting) {
                return;
            }
            event = pendingWebhookRetry;
            if (event == null) {
                return;
            }
        }
        if (WebhookEventExecutor.execute(() -> handleWebhookEventAsync(event))) {
            synchronized (this) {
                if (pendingWebhookRetry == event) {
                    pendingWebhookRetry = null;
                }
            }
        } else {
            synchronized (this) {
                if (completed || stopped || !waiting) {
                    return;
                }
                // Do not overwrite a newer event that arrived while this submission was attempted;
                // pendingWebhookRetry already holds the latest rejected event.
                scheduleWebhookRetryLocked();
            }
        }
    }

    private void handleWebhookEventAsync(HarborWebhookEvent event) {
        try {
            if (isCompleted()) {
                return;
            }
            synchronized (this) {
                if (completed || stopped || !waiting) {
                    return;
                }
            }
            handleWebhookEvent(event);
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Failed to handle Harbor webhook event asynchronously", e);
        }
    }

    private synchronized boolean isCompleted() {
        return completed || stopped;
    }

    private void writeLog(String msg, Object... args) {
        try {
            TaskListener listener = getContext().get(TaskListener.class);
            if (listener != null) {
                listener.getLogger().printf(msg, args);
            }
        } catch (Exception e) {
            logger.log(Level.FINE, "Unable to write Harbor step log", e);
        }
    }

    private <T> T requireContext(Class<T> contextClass) {
        try {
            T value = getContext().get(contextClass);
            if (value == null) {
                throw new IllegalStateException(
                        String.format("Could not get %s from the Jenkins context", contextClass.getName()));
            }
            return value;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read Jenkins context " + contextClass.getName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted reading Jenkins context " + contextClass.getName(), e);
        }
    }
}
