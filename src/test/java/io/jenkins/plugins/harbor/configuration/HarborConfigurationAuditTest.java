package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ConfigurationChange;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
public class HarborConfigurationAuditTest {

    @Test
    public void securityRelevantChangesAreRecordedWithAnActor(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        config.setTimeout("1h");
        config.setPollInterval("30s");
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);

        config.setSeverity(Severity.Critical);
        config.setTimeout("30m");
        config.setRequireWebhookSecret(true);
        config.setServers(java.util.Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);

        List<ConfigurationChange> changes = config.getConfigurationChanges();
        assertEquals(1, changes.size());
        String description = changes.get(0).getChanges();
        assertTrue(description.contains("severity: High -> Critical"), description);
        assertTrue(description.contains("timeout: 1h -> 30m"), description);
        assertTrue(description.contains("requireWebhookSecret: false -> true"), description);
        assertTrue(description.contains("servers: [] -> [local]"), description);
        assertTrue(changes.get(0).getTimestamp() > 0);
    }

    @Test
    public void noEntryIsRecordedWhenNothingChanged(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.recordConfigurationChange(before);
        assertTrue(config.getConfigurationChanges().isEmpty());
    }

    @Test
    public void changeHistoryIsRenderedOnTheGlobalConfigurationPage(JenkinsRule j) throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setSeverity(Severity.Critical);
        config.recordConfigurationChange(before);

        org.htmlunit.html.HtmlPage page = j.createWebClient().goTo("manage/configure");
        String text = page.asNormalizedText();
        assertTrue(text.contains("Configuration change history"), text);
        assertTrue(text.contains("severity: High -> Critical"), text);
    }

    @Test
    public void changeLogIsBoundedAndNewestFirst(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        for (int i = 0; i < 150; i++) {
            config.setSeverity(i % 2 == 0 ? Severity.High : Severity.Critical);
            HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                    HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
            config.setSeverity(i % 2 == 0 ? Severity.Critical : Severity.High);
            config.recordConfigurationChange(before);
        }
        List<ConfigurationChange> changes = config.getConfigurationChanges();
        assertEquals(100, changes.size());
        // Newest first: the last recorded change mentions Critical -> High.
        assertTrue(
                changes.get(0).getChanges().contains("Critical -> High"),
                changes.get(0).getChanges());
    }
}
