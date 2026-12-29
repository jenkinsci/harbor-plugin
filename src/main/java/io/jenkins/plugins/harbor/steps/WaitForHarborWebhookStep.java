package io.jenkins.plugins.harbor.steps;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.cloudbees.plugins.credentials.common.UsernamePasswordCredentials;
import com.google.common.collect.ImmutableSet;
import hudson.EnvVars;
import hudson.Extension;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.Item;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import io.jenkins.plugins.harbor.util.AbortPipelineChoice;
import io.jenkins.plugins.harbor.util.DurationParser;
import io.jenkins.plugins.harbor.util.SeverityChoice;
import java.io.Serializable;
import java.util.Collections;
import java.util.Set;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;

public class WaitForHarborWebhookStep extends Step implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Logger logger = Logger.getLogger(WaitForHarborWebhookStep.class.getName());
    private String server;
    private String credentialsId;
    private String fullImageName;
    private String imageDigest;
    private Severity severity;
    private Boolean abortPipeline;
    private String timeout;
    private String pollInterval;

    @DataBoundConstructor
    public WaitForHarborWebhookStep(
            String server, String credentialsId, String fullImageName, Severity severity, Boolean abortPipeline) {
        this.server = server;
        this.credentialsId = credentialsId;
        this.fullImageName = fullImageName;
        this.severity = severity;
        this.abortPipeline = abortPipeline;
    }

    public String getServer() {
        return server;
    }

    @DataBoundSetter
    public void setServer(String server) {
        this.server = server;
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = credentialsId;
    }

    /**
     * Optional acceptable severity threshold for this step. When {@code null} the Harbor server
     * default is used, then the global Harbor default (defaults to {@code High}).
     */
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

    public String getFullImageName() {
        return fullImageName;
    }

    @DataBoundSetter
    public void setFullImageName(String fullImageName) {
        this.fullImageName = fullImageName;
    }

    /**
     * Optional explicit image digest ({@code sha256:<64 hex>}). When set, image resolution skips
     * {@code docker inspect} and uses this digest.
     */
    public String getImageDigest() {
        return imageDigest;
    }

    @DataBoundSetter
    public void setImageDigest(String imageDigest) {
        this.imageDigest = imageDigest;
    }

    /**
     * Whether to abort the pipeline when the scan fails the threshold. When {@code null} the Harbor
     * server setting is used, then the built-in default ({@code true}).
     */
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

    /**
     * Maximum time to wait for the Harbor scan/webhook, for example {@code 30m}, {@code 1h}, {@code 45s}.
     * When unset, the Harbor server setting is used, then the global default (itself {@code 1h}).
     */
    public String getTimeout() {
        return timeout;
    }

    @DataBoundSetter
    public void setTimeout(String timeout) {
        this.timeout = timeout;
    }

    /**
     * Poll interval while waiting for scan completion. When unset, the Harbor server setting is
     * used, then the global default (itself {@code 30s}). {@code 0} disables polling.
     */
    public String getPollInterval() {
        return pollInterval;
    }

    @DataBoundSetter
    public void setPollInterval(String pollInterval) {
        this.pollInterval = pollInterval;
    }

    @Override
    public StepExecution start(StepContext context) throws Exception {
        return new WaitForHarborWebhookExecution(context, this);
    }

    @Extension
    public static class DescriptorImpl extends StepDescriptor {
        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillAbortPipelineChoiceItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("Use server default", "");
            items.add("Abort pipeline", "true");
            items.add("Continue pipeline", "false");
            return items;
        }

        @Override
        public String getFunctionName() {
            return "waitForHarborWebHook";
        }

        @Override
        public Set<Class<?>> getRequiredContext() {
            return ImmutableSet.of(FilePath.class, TaskListener.class, Run.class, Launcher.class, EnvVars.class);
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillServerItems(@AncestorInPath Item item) {
            if (item != null) {
                if (!item.hasPermission(Item.CONFIGURE)) {
                    return new ListBoxModel();
                }
            } else if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return new ListBoxModel();
            }
            StandardListBoxModel result = new StandardListBoxModel();
            HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
            if (config != null) {
                for (HarborServer harborServer : config.getServers()) {
                    if (harborServer != null && harborServer.getName() != null) {
                        result.add(harborServer.getName());
                    }
                }
            }
            return result;
        }

        private boolean hasConfigurePermission(Item item) {
            if (item != null) {
                return item.hasPermission(Item.CONFIGURE);
            }
            return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item) {
            if (item == null || !item.hasPermission(Item.CONFIGURE)) {
                return new ListBoxModel();
            }

            StandardListBoxModel model = new StandardListBoxModel();
            model.withEmptySelection();
            model.withMatching(
                    CredentialsMatchers.instanceOf(UsernamePasswordCredentials.class),
                    CredentialsProvider.lookupCredentials(
                            StandardUsernamePasswordCredentials.class, item, ACL.SYSTEM, Collections.emptyList()));
            return model;
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillSeverityItems() {
            ListBoxModel items = new ListBoxModel();
            items.add(new ListBoxModel.Option("Use configured default (server/global)", ""));
            for (Severity severity :
                    new Severity[] {Severity.Critical, Severity.High, Severity.Medium, Severity.Low, Severity.Negligible
                    }) {
                items.add(severity.getSeverity(), severity.getSeverity());
            }
            return items;
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public ListBoxModel doFillSeverityChoiceItems() {
            return doFillSeverityItems();
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public FormValidation doCheckTimeout(@AncestorInPath Item item, @QueryParameter String value) {

            if (!hasConfigurePermission(item)) {
                return FormValidation.ok();
            }

            if (value == null || value.trim().isEmpty()) {
                return FormValidation.ok("Empty uses the server default, then the global default");
            }

            try {
                DurationParser.parse(value);
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public FormValidation doCheckPollInterval(@AncestorInPath Item item, @QueryParameter String value) {

            if (!hasConfigurePermission(item)) {
                return FormValidation.ok();
            }

            try {
                DurationParser.parsePollIntervalMillis(value);
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }

        @SuppressWarnings({"unused", "lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public FormValidation doCheckImageDigest(@AncestorInPath Item item, @QueryParameter String value) {

            if (!hasConfigurePermission(item)) {
                return FormValidation.ok();
            }

            if (value == null || value.trim().isEmpty()) {
                return FormValidation.ok();
            }

            if (!value.trim().matches("sha256:[0-9a-fA-F]{64}")) {
                return FormValidation.error("Image digest must be sha256 followed by 64 hex characters.");
            }

            return FormValidation.ok();
        }
    }
}
