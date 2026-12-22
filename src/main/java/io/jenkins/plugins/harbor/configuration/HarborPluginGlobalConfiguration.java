package io.jenkins.plugins.harbor.configuration;

import hudson.Extension;
import hudson.Util;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.util.DurationParser;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;
import jenkins.model.GlobalConfiguration;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest;

@Extension
public class HarborPluginGlobalConfiguration extends GlobalConfiguration implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Logger logger = Logger.getLogger(HarborPluginGlobalConfiguration.class.getName());

    private List<HarborServer> servers;
    private Severity severity = Severity.High;
    private boolean requireWebhookSecret = false;
    private String timeout = DurationParser.DEFAULT_TIMEOUT;
    private String pollInterval = DurationParser.DEFAULT_POLL_INTERVAL;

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
        return get().getServers().stream()
                .filter(harborServer -> harborServer != null && Objects.equals(name, harborServer.getName()))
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

    @Override
    public boolean configure(StaplerRequest req, JSONObject json) throws FormException {
        req.bindJSON(this, json);
        validateServers();
        validateWebhookConfiguration();
        validateDurations();
        save();
        return true;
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

    private void validateServers() throws FormException {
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
            if (server.getBaseUrl() == null || server.getBaseUrl().trim().isEmpty()) {
                throw new FormException("Harbor server base URL is required for " + name + ".", "servers");
            }
        }
    }

    @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
    public ListBoxModel doFillSeverityItems(@QueryParameter String severity) {
        ListBoxModel items = new ListBoxModel();
        if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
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
