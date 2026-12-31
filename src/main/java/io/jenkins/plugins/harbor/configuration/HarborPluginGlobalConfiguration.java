package io.jenkins.plugins.harbor.configuration;

import hudson.Extension;
import hudson.Util;
import hudson.security.AccessDeniedException3;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ConfigurationChange;
import io.jenkins.plugins.harbor.security.HarborPermissions;
import io.jenkins.plugins.harbor.service.HarborUrlBuilder;
import io.jenkins.plugins.harbor.util.DurationParser;
import java.io.Serializable;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Logger;
import jenkins.model.GlobalConfiguration;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest;

@Extension
@Symbol("harbor")
public class HarborPluginGlobalConfiguration extends GlobalConfiguration implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Logger logger = Logger.getLogger(HarborPluginGlobalConfiguration.class.getName());
    private static final int MAX_CONFIGURATION_CHANGES = 100;

    // Volatile so concurrent readers (webhook authentication, running pipelines)
    // observe configuration updates promptly; configure() additionally serializes
    // writes and rolls the raw state back when validation fails.
    private volatile List<HarborServer> servers;
    private volatile Severity severity = Severity.High;
    private volatile boolean requireWebhookSecret = false;
    private volatile String timeout = DurationParser.DEFAULT_TIMEOUT;
    private volatile String pollInterval = DurationParser.DEFAULT_POLL_INTERVAL;
    private List<ConfigurationChange> configurationChanges;

    public HarborPluginGlobalConfiguration() {
        load();
    }

    public static HarborPluginGlobalConfiguration get() {
        return GlobalConfiguration.all().get(HarborPluginGlobalConfiguration.class);
    }

    public static HarborServer getHarborServerByName(String name) {
        if (Util.fixEmptyAndTrim(name) == null) {
            throw new HarborException("The Harbor Server Name Is Invalid: server name is empty");
        }
        HarborPluginGlobalConfiguration config = get();
        if (config == null) {
            throw new HarborException("The Harbor plugin global configuration is unavailable");
        }
        String trimmed = name.trim();
        return config.getServers().stream()
                .filter(harborServer ->
                        harborServer != null && Objects.equals(trimmed, Util.fixEmptyAndTrim(harborServer.getName())))
                .findFirst()
                .orElseThrow(() -> new HarborException("The Harbor Server Name Is Invalid: " + name));
    }

    /**
     * @return configured Harbor servers, never {@code null}
     */
    public List<HarborServer> getServers() {
        if (servers == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(servers);
    }

    public void setServers(List<HarborServer> servers) {
        this.servers = servers == null ? new ArrayList<>() : new ArrayList<>(servers);
    }

    /**
     * Global acceptable severity threshold used when neither the Pipeline step nor the Harbor server
     * overrides it. Defaults to {@link Severity#High}.
     */
    public Severity getSeverity() {
        return severity == null ? Severity.High : severity;
    }

    public void setSeverity(Severity severity) {
        this.severity = severity == null ? Severity.High : severity;
    }

    /**
     * When {@code true}, Harbor webhook deliveries are rejected unless a matching webhook secret is
     * configured and presented. Defaults to {@code false} for backward compatibility with
     * installations that have not configured a webhook secret yet.
     */
    public boolean isRequireWebhookSecret() {
        return requireWebhookSecret;
    }

    public void setRequireWebhookSecret(boolean requireWebhookSecret) {
        this.requireWebhookSecret = requireWebhookSecret;
    }

    /**
     * Global default maximum wait time for a scan result, used when the Pipeline step does not set
     * {@code timeout}. Defaults to {@code 1h}.
     */
    public String getTimeout() {
        return timeout == null || timeout.trim().isEmpty() ? DurationParser.DEFAULT_TIMEOUT : timeout;
    }

    public void setTimeout(String timeout) {
        this.timeout = timeout;
    }

    /**
     * Global default polling interval while a step waits for a scan result, used when the Pipeline
     * step does not set {@code pollInterval}. Defaults to {@code 30s}.
     */
    public String getPollInterval() {
        return pollInterval == null || pollInterval.trim().isEmpty()
                ? DurationParser.DEFAULT_POLL_INTERVAL
                : pollInterval;
    }

    public void setPollInterval(String pollInterval) {
        this.pollInterval = pollInterval;
    }

    /**
     * Bounded audit trail of recent global configuration changes, newest first. Persisted with the
     * configuration so changes are attributable; capped to the most recent
     * {@value #MAX_CONFIGURATION_CHANGES} entries.
     *
     * @return recent configuration changes, never {@code null}
     */
    public synchronized List<ConfigurationChange> getConfigurationChanges() {
        if (configurationChanges == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(configurationChanges));
    }

    @Override
    public synchronized boolean configure(StaplerRequest req, JSONObject json) throws FormException {
        if (!HarborPermissions.canConfigure()) {
            throw new AccessDeniedException3(Jenkins.get().getAuthentication2(), HarborPermissions.CONFIGURE);
        }
        ConfigurationSnapshot before = ConfigurationSnapshot.of(this);
        RawState rollback = RawState.capture(this);
        try {
            req.bindJSON(this, json);
            validateServers();
            validateWebhookConfiguration();
            validateDurations();
        } catch (FormException | RuntimeException e) {
            // Never leave invalid configuration in memory: a failed save must not make the
            // in-memory singleton diverge from the persisted configuration.
            rollback.restore(this);
            throw e;
        }
        recordConfigurationChange(before);
        save();
        return true;
    }

    /**
     * Raw field values captured before {@code bindJSON} so a failed {@link #configure} can restore
     * the previously valid configuration instead of leaving invalid state in memory. Package-private
     * for tests.
     */
    static final class RawState {
        private final List<HarborServer> servers;
        private final Severity severity;
        private final boolean requireWebhookSecret;
        private final String timeout;
        private final String pollInterval;

        private RawState(
                List<HarborServer> servers,
                Severity severity,
                boolean requireWebhookSecret,
                String timeout,
                String pollInterval) {
            this.servers = servers;
            this.severity = severity;
            this.requireWebhookSecret = requireWebhookSecret;
            this.timeout = timeout;
            this.pollInterval = pollInterval;
        }

        static RawState capture(HarborPluginGlobalConfiguration config) {
            List<HarborServer> servers = new ArrayList<>();
            for (HarborServer server : config.getServers()) {
                // Deep copy: a failed bindJSON may mutate the existing server objects
                // in place, so the rollback snapshot must not share them.
                servers.add(server == null ? null : new HarborServer(server));
            }
            return new RawState(
                    servers, config.severity, config.requireWebhookSecret, config.timeout, config.pollInterval);
        }

        void restore(HarborPluginGlobalConfiguration config) {
            config.servers = servers;
            config.severity = severity;
            config.requireWebhookSecret = requireWebhookSecret;
            config.timeout = timeout;
            config.pollInterval = pollInterval;
        }
    }

    /**
     * Appends an audit entry describing the security-relevant differences between {@code before} and
     * the current configuration. Package-private for tests.
     */
    synchronized void recordConfigurationChange(ConfigurationSnapshot before) {
        List<String> changes = before.diffFrom(this);
        if (changes.isEmpty()) {
            return;
        }
        String actor = currentActor();
        String description = String.join("; ", changes);
        logger.info("Harbor configuration changed by " + actor + ": " + description);
        List<ConfigurationChange> recorded =
                configurationChanges == null ? new ArrayList<>() : new ArrayList<>(configurationChanges);
        recorded.add(0, new ConfigurationChange(System.currentTimeMillis(), actor, description));
        while (recorded.size() > MAX_CONFIGURATION_CHANGES) {
            recorded.remove(recorded.size() - 1);
        }
        configurationChanges = recorded;
    }

    private static String currentActor() {
        hudson.model.User user = hudson.model.User.current();
        String id = user == null ? null : user.getId();
        return id == null || id.trim().isEmpty() ? "unknown" : id;
    }

    /**
     * Immutable snapshot of the security-relevant global and per-server settings, used to build the
     * audit trail. Base URLs are redacted before being written to the audit description, and webhook
     * secrets are represented only by their credential ID.
     */
    static final class ConfigurationSnapshot {
        private final boolean requireWebhookSecret;
        private final Severity severity;
        private final String timeout;
        private final String pollInterval;
        private final Map<String, ServerSnapshot> servers;

        private ConfigurationSnapshot(
                boolean requireWebhookSecret,
                Severity severity,
                String timeout,
                String pollInterval,
                Map<String, ServerSnapshot> servers) {
            this.requireWebhookSecret = requireWebhookSecret;
            this.severity = severity;
            this.timeout = timeout;
            this.pollInterval = pollInterval;
            this.servers = servers;
        }

        static ConfigurationSnapshot of(HarborPluginGlobalConfiguration config) {
            return new ConfigurationSnapshot(
                    config.isRequireWebhookSecret(),
                    config.getSeverity(),
                    config.getTimeout(),
                    config.getPollInterval(),
                    serverSnapshots(config));
        }

        List<String> diffFrom(HarborPluginGlobalConfiguration current) {
            List<String> changes = new ArrayList<>();
            if (requireWebhookSecret != current.isRequireWebhookSecret()) {
                changes.add(
                        "requireWebhookSecret: " + requireWebhookSecret + " -> " + current.isRequireWebhookSecret());
            }
            if (severity != current.getSeverity()) {
                changes.add("severity: " + severity + " -> " + current.getSeverity());
            }
            appendIfChanged(changes, "timeout", timeout, current.getTimeout());
            appendIfChanged(changes, "pollInterval", pollInterval, current.getPollInterval());
            appendServerChanges(changes, servers, serverSnapshots(current));
            return changes;
        }

        private static Map<String, ServerSnapshot> serverSnapshots(HarborPluginGlobalConfiguration config) {
            Map<String, ServerSnapshot> snapshots = new TreeMap<>();
            for (HarborServer server : config.getServers()) {
                if (server != null) {
                    String name = server.getName() == null ? "" : server.getName();
                    snapshots.put(name, ServerSnapshot.of(server));
                }
            }
            return snapshots;
        }

        private static void appendServerChanges(
                List<String> changes, Map<String, ServerSnapshot> before, Map<String, ServerSnapshot> after) {
            Set<String> names = new TreeSet<>();
            names.addAll(before.keySet());
            names.addAll(after.keySet());
            for (String name : names) {
                ServerSnapshot previous = before.get(name);
                ServerSnapshot current = after.get(name);
                String label = "server " + (name.trim().isEmpty() ? "(unnamed)" : name) + ": ";
                if (previous == null) {
                    changes.add(label + "added");
                } else if (current == null) {
                    changes.add(label + "removed");
                } else {
                    List<String> serverChanges = previous.diffFrom(current);
                    if (!serverChanges.isEmpty()) {
                        changes.add(label + String.join("; ", serverChanges));
                    }
                }
            }
        }

        private static void appendIfChanged(List<String> changes, String field, Object before, Object after) {
            if (!Objects.equals(before, after)) {
                changes.add(field + ": " + display(before) + " -> " + display(after));
            }
        }

        private static String display(Object value) {
            return value == null ? "(unset)" : value.toString();
        }

        private static String normalize(String value) {
            if (value == null) {
                return null;
            }
            String trimmed = value.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }

        private static String redactUrl(String value) {
            if (value == null) {
                return null;
            }
            try {
                URI uri = new URI(value);
                if (uri.getScheme() == null || uri.getRawAuthority() == null) {
                    return "<redacted-url>";
                }
                String authority = uri.getRawAuthority();
                int at = authority.lastIndexOf('@');
                if (at >= 0) {
                    authority = "<redacted>@" + authority.substring(at + 1);
                }
                StringBuilder redacted = new StringBuilder();
                redacted.append(uri.getScheme()).append("://").append(authority);
                if (uri.getRawPath() != null) {
                    redacted.append(uri.getRawPath());
                }
                if (uri.getRawQuery() != null) {
                    redacted.append("?<redacted>");
                }
                if (uri.getRawFragment() != null) {
                    redacted.append("#<redacted>");
                }
                return redacted.toString();
            } catch (URISyntaxException e) {
                return "<redacted-url>";
            }
        }

        private static final class ServerSnapshot {
            private final String baseUrl;
            private final String webhookSecretId;
            private final boolean skipTlsVerify;
            private final boolean debugLogging;
            private final Severity severity;
            private final String timeout;
            private final String pollInterval;
            private final Boolean abortPipeline;

            private ServerSnapshot(
                    String baseUrl,
                    String webhookSecretId,
                    boolean skipTlsVerify,
                    boolean debugLogging,
                    Severity severity,
                    String timeout,
                    String pollInterval,
                    Boolean abortPipeline) {
                this.baseUrl = baseUrl;
                this.webhookSecretId = webhookSecretId;
                this.skipTlsVerify = skipTlsVerify;
                this.debugLogging = debugLogging;
                this.severity = severity;
                this.timeout = timeout;
                this.pollInterval = pollInterval;
                this.abortPipeline = abortPipeline;
            }

            static ServerSnapshot of(HarborServer server) {
                return new ServerSnapshot(
                        normalize(server.getBaseUrl()),
                        normalize(server.getWebhookSecretId()),
                        server.isSkipTlsVerify(),
                        server.isDebugLogging(),
                        server.getSeverity(),
                        normalize(server.getTimeout()),
                        normalize(server.getPollInterval()),
                        server.getAbortPipeline());
            }

            List<String> diffFrom(ServerSnapshot current) {
                List<String> changes = new ArrayList<>();
                if (!Objects.equals(baseUrl, current.baseUrl)) {
                    String previousUrl = redactUrl(baseUrl);
                    String currentUrl = redactUrl(current.baseUrl);
                    if (Objects.equals(previousUrl, currentUrl)) {
                        changes.add("baseUrl: <redacted URL changed>");
                    } else {
                        appendIfChanged(changes, "baseUrl", previousUrl, currentUrl);
                    }
                }
                appendIfChanged(changes, "webhookSecretId", webhookSecretId, current.webhookSecretId);
                appendIfChanged(changes, "skipTlsVerify", skipTlsVerify, current.skipTlsVerify);
                appendIfChanged(changes, "debugLogging", debugLogging, current.debugLogging);
                appendIfChanged(changes, "severity", severity, current.severity);
                appendIfChanged(changes, "timeout", timeout, current.timeout);
                appendIfChanged(changes, "pollInterval", pollInterval, current.pollInterval);
                appendIfChanged(changes, "abortPipeline", abortPipeline, current.abortPipeline);
                return changes;
            }
        }
    }

    private void validateDurations() throws FormException {
        try {
            DurationParser.parse(getTimeout());
            DurationParser.parsePollIntervalMillis(getPollInterval());
        } catch (IllegalArgumentException e) {
            throw new FormException(e.getMessage(), "timeout");
        }
    }

    private void validateWebhookConfiguration() throws FormException {
        if (!requireWebhookSecret) {
            return;
        }
        for (HarborServer server : getServers()) {
            if (server != null
                    && server.getWebhookSecretId() != null
                    && !server.getWebhookSecretId().trim().isEmpty()) {
                return;
            }
        }
        throw new FormException(
                "Webhook authentication is required, but no Harbor server has a Webhook Secret configured.",
                "requireWebhookSecret");
    }

    void validateServers() throws FormException {
        Set<String> names = new HashSet<>();
        for (HarborServer server : getServers()) {
            if (server == null) {
                throw new FormException("Harbor server configuration must not be null.", "servers");
            }
            String name = server.getName() == null ? "" : server.getName().trim();
            if (name.isEmpty()) {
                throw new FormException("Harbor server name is required.", "servers");
            }
            if (!names.add(name)) {
                throw new FormException("Duplicate Harbor server name: " + name, "servers");
            }
            String urlError = HarborUrlBuilder.validateBaseUrl(server.getBaseUrl());
            if (urlError != null) {
                throw new FormException("Invalid Harbor server base URL for " + name + ": " + urlError, "servers");
            }
            String durationError = validateServerDurations(server, name);
            if (durationError != null) {
                throw new FormException(durationError, "servers");
            }
        }
    }

    /**
     * Validates a server's optional timeout/poll interval overrides at save time so invalid values
     * are rejected here instead of failing only at Pipeline runtime. Blank values inherit the
     * global defaults and are valid.
     */
    private static String validateServerDurations(HarborServer server, String name) {
        try {
            String timeout = server.getTimeout();
            if (timeout != null && !timeout.trim().isEmpty()) {
                DurationParser.parse(timeout);
            }
            String pollInterval = server.getPollInterval();
            if (pollInterval != null && !pollInterval.trim().isEmpty()) {
                DurationParser.parsePollIntervalMillis(pollInterval);
            }
        } catch (IllegalArgumentException e) {
            return "Invalid duration for Harbor server " + name + ": " + e.getMessage();
        }
        return null;
    }

    @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
    public ListBoxModel doFillSeverityItems(@QueryParameter String severity) {
        ListBoxModel items = new ListBoxModel();
        if (!HarborPermissions.canConfigure()) {
            return items;
        }
        items.add(Severity.Critical.getSeverity(), Severity.Critical.getSeverity());
        items.add(Severity.High.getSeverity(), Severity.High.getSeverity());
        items.add(Severity.Medium.getSeverity(), Severity.Medium.getSeverity());
        items.add(Severity.Low.getSeverity(), Severity.Low.getSeverity());
        items.add(Severity.Negligible.getSeverity(), Severity.Negligible.getSeverity());
        return items;
    }
}
