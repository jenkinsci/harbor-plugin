package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.model.Descriptor.FormException;
import hudson.util.FormValidation;
import io.jenkins.plugins.harbor.client.models.Severity;
import java.util.Collections;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
public class HarborConfigurationValidationTest {

    @Test
    public void failedSaveRollsBackInMemoryState(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.Critical);
        config.setTimeout("30m");
        config.setPollInterval("10s");
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));

        // A request that cannot bind leaves the previously valid configuration intact.
        assertThrows(
                RuntimeException.class,
                () -> config.configure((org.kohsuke.stapler.StaplerRequest) null, new JSONObject()));
        assertEquals(Severity.Critical, config.getSeverity());
        assertEquals("30m", config.getTimeout());
        assertEquals("10s", config.getPollInterval());
        assertEquals(1, config.getServers().size());
        assertEquals("local", config.getServers().get(0).getName());
    }

    @Test
    public void rawStateCaptureRestoreRoundTrip(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.Critical);
        config.setTimeout("30m");
        config.setPollInterval("10s");
        config.setRequireWebhookSecret(true);
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", "secret-id", false, false)));
        HarborPluginGlobalConfiguration.RawState snapshot = HarborPluginGlobalConfiguration.RawState.capture(config);

        // Simulate a failed bind that leaves invalid state in memory, then roll back.
        config.setSeverity(Severity.Negligible);
        config.setTimeout("garbage");
        config.setPollInterval(null);
        config.setRequireWebhookSecret(false);
        config.setServers(null);
        snapshot.restore(config);

        assertEquals(Severity.Critical, config.getSeverity());
        assertEquals("30m", config.getTimeout());
        assertEquals("10s", config.getPollInterval());
        assertEquals(true, config.isRequireWebhookSecret());
        assertEquals(1, config.getServers().size());
    }

    @Test
    public void invalidServerDurationsAreRejectedAtSaveTime(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        HarborServer server = new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false);
        config.setServers(Collections.singletonList(server));

        server.setTimeout("not-a-duration");
        assertThrows(FormException.class, () -> config.validateServers());
        server.setTimeout(null);

        server.setPollInterval("nope");
        assertThrows(FormException.class, () -> config.validateServers());
        server.setPollInterval(null);

        // Blank overrides inherit the global defaults and stay valid; 0 disables polling.
        server.setTimeout("1h");
        server.setPollInterval("0");
        assertDoesNotThrow(() -> config.validateServers());
    }

    @Test
    public void serverDurationFormValidationMatchesSaveTimeValidation(JenkinsRule j) {
        HarborServer.DescriptorImpl descriptor = j.jenkins.getDescriptorByType(HarborServer.DescriptorImpl.class);
        assertEquals(FormValidation.Kind.OK, descriptor.doCheckTimeout("30m").kind);
        assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckTimeout("10x").kind);
        assertEquals(FormValidation.Kind.OK, descriptor.doCheckPollInterval("0").kind);
        assertEquals(FormValidation.Kind.ERROR, descriptor.doCheckPollInterval("nope").kind);
    }
}
