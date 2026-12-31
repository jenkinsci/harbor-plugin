package io.jenkins.plugins.harbor.configuration;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import hudson.Extension;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.security.HarborPermissions;
import io.jenkins.plugins.harbor.service.HarborUrlBuilder;
import io.jenkins.plugins.harbor.util.AbortPipelineChoice;
import io.jenkins.plugins.harbor.util.DurationParser;
import io.jenkins.plugins.harbor.util.SeverityChoice;
import java.io.Serializable;
import java.util.Collections;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.plaincredentials.StringCredentials;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;

public class HarborServer extends AbstractDescribableImpl<HarborServer> implements Serializable {
    private static final long serialVersionUID = 1L;
    private String name;
    private String baseUrl;
    private String webhookSecretId;
    private boolean skipTlsVerify = false;
    private boolean debugLogging = false;
    private Severity severity;
    private String timeout;
    private String pollInterval;
    private Boolean abortPipeline;

    @DataBoundConstructor
    public HarborServer(
            String name, String baseUrl, String webhookSecretId, boolean skipTlsVerify, boolean debugLogging) {
        this.name = name;
        this.baseUrl = baseUrl;
        this.webhookSecretId = webhookSecretId;
        this.skipTlsVerify = skipTlsVerify;
        this.debugLogging = debugLogging;
    }

    /**
     * Copy constructor for configuration rollback snapshots. Package-private:
     * {@link HarborPluginGlobalConfiguration.RawState} deep-copies the server list
     * before {@code bindJSON} so a failed save can restore the exact previous state
     * even if binding mutates the existing objects in place.
     */
    HarborServer(HarborServer other) {
        this(other.name, other.baseUrl, other.webhookSecretId, other.skipTlsVerify, other.debugLogging);
        this.severity = other.severity;
        this.timeout = other.timeout;
        this.pollInterval = other.pollInterval;
        this.abortPipeline = other.abortPipeline;
    }

    public String getName() {
        return name;
    }

    @DataBoundSetter
    public void setName(String name) {
        this.name = name;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    @DataBoundSetter
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getWebhookSecretId() {
        return webhookSecretId;
    }

    @DataBoundSetter
    public void setWebhookSecretId(String webhookSecretId) {
        this.webhookSecretId = webhookSecretId;
    }

    public boolean isSkipTlsVerify() {
        return skipTlsVerify;
    }

    @DataBoundSetter
    public void setSkipTlsVerify(boolean skipTlsVerify) {
        this.skipTlsVerify = skipTlsVerify;
    }

    public boolean isDebugLogging() {
        return debugLogging;
    }

    @DataBoundSetter
    public void setDebugLogging(boolean debugLogging) {
        this.debugLogging = debugLogging;
    }

    /** Optional per-server acceptable severity override; {@code null} uses the global default. */
    public Severity getSeverity() {
        return severity;
    }

    @DataBoundSetter
    public void setSeverity(Severity severity) {
        this.severity = severity;
    }

    /** Form value for the optional severity override. */
    public String getSeverityChoice() {
        return SeverityChoice.format(severity);
    }

    @DataBoundSetter
    public void setSeverityChoice(String choice) {
        severity = SeverityChoice.parse(choice);
    }

    /** Optional per-server timeout override; {@code null} uses the global default. */
    public String getTimeout() {
        return timeout;
    }

    @DataBoundSetter
    public void setTimeout(String timeout) {
        this.timeout = timeout;
    }

    /** Optional per-server poll interval override; {@code null} uses the global default. */
    public String getPollInterval() {
        return pollInterval;
    }

    @DataBoundSetter
    public void setPollInterval(String pollInterval) {
        this.pollInterval = pollInterval;
    }

    /** Optional per-server abort-pipeline policy; {@code null} falls back to aborting. */
    public Boolean getAbortPipeline() {
        return abortPipeline;
    }

    @DataBoundSetter
    public void setAbortPipeline(Boolean abortPipeline) {
        this.abortPipeline = abortPipeline;
    }

    /** Form value for the optional abort policy. */
    public String getAbortPipelineChoice() {
        return abortPipeline == null ? "" : abortPipeline.toString();
    }

    @DataBoundSetter
    public void setAbortPipelineChoice(String choice) {
        abortPipeline = AbortPipelineChoice.parse(choice);
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<HarborServer> {
        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillAbortPipelineChoiceItems() {
            if (!HarborPermissions.canConfigure()) {
                return new ListBoxModel();
            }
            ListBoxModel items = new ListBoxModel();
            items.add("Use built-in default", "");
            items.add("Abort pipeline", "true");
            items.add("Continue pipeline", "false");
            return items;
        }

        /**
         * Checks that the supplied URL is valid.
         *
         * @param value the URL to check.
         * @return the validation results.
         */
        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
        public static FormValidation doCheckBaseUrl(@QueryParameter String value) {
            if (!HarborPermissions.canConfigure()) {
                return FormValidation.error("You do not have sufficient permissions.");
            }
            String error = HarborUrlBuilder.validateBaseUrl(value);
            return error == null ? FormValidation.ok() : FormValidation.error(error);
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
        public static FormValidation doCheckName(@QueryParameter String value) {
            if (!HarborPermissions.canConfigure()) {
                return FormValidation.error("You do not have sufficient permissions.");
            }
            if (value == null || value.trim().isEmpty()) {
                return FormValidation.error("Harbor server name is required.");
            }
            return FormValidation.ok();
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public FormValidation doCheckTimeout(@QueryParameter String value) {
            return checkDuration(value, false);
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public FormValidation doCheckPollInterval(@QueryParameter String value) {
            return checkDuration(value, true);
        }

        private static FormValidation checkDuration(String value, boolean pollInterval) {
            if (!HarborPermissions.canConfigure()) {
                return FormValidation.error("You do not have sufficient permissions.");
            }
            if (value == null || value.trim().isEmpty()) {
                return FormValidation.ok("Empty uses the global default");
            }
            try {
                if (pollInterval) {
                    DurationParser.parsePollIntervalMillis(value);
                } else {
                    DurationParser.parse(value);
                }
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
        public ListBoxModel doFillWebhookSecretIdItems(@QueryParameter String webhookSecretId) {
            if (!HarborPermissions.canConfigure()) {
                return new StandardListBoxModel().includeCurrentValue(webhookSecretId);
            }

            return new StandardListBoxModel()
                    .includeEmptyValue()
                    .includeMatchingAs(
                            ACL.SYSTEM,
                            Jenkins.get(),
                            StringCredentials.class,
                            Collections.emptyList(),
                            CredentialsMatchers.always());
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillSeverityChoiceItems() {
            return doFillSeverityItems(null);
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]"})
        public ListBoxModel doFillSeverityItems(@QueryParameter String severity) {
            if (!HarborPermissions.canConfigure()) {
                return new ListBoxModel();
            }
            ListBoxModel items = new ListBoxModel();
            items.add(new ListBoxModel.Option("Use global default", ""));
            for (Severity value :
                    new Severity[] {Severity.Critical, Severity.High, Severity.Medium, Severity.Low, Severity.Negligible
                    }) {
                items.add(value.getSeverity(), value.getSeverity());
            }
            return items;
        }

        @Override
        public String getDisplayName() {
            return "Harbor Server";
        }
    }
}
