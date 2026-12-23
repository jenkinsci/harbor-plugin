package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ConfigurationChange;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension;

/** Verifies that the configuration audit trail survives a Jenkins controller restart. */
public class HarborConfigurationAuditPersistenceTest {

    @RegisterExtension
    private final JenkinsSessionExtension story = new JenkinsSessionExtension();

    @Test
    public void auditTrailSurvivesControllerRestart() throws Throwable {
        story.then(r -> {
            HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
            config.setSeverity(Severity.High);
            config.setServers(Collections.singletonList(
                    new HarborServer("local", "https://harbor.example.com/api/v2.0", "secret-id", false, false)));
            HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                    HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);

            HarborServer updated =
                    new HarborServer("local", "https://harbor-new.example.com/api/v2.0", "new-secret-id", true, true);
            updated.setSeverity(Severity.Critical);
            updated.setTimeout("30m");
            updated.setPollInterval("15s");
            updated.setAbortPipeline(Boolean.FALSE);
            config.setSeverity(Severity.Critical);
            config.setServers(Collections.singletonList(updated));
            config.recordConfigurationChange(before);
            config.save();
        });
        story.then(r -> {
            HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
            List<ConfigurationChange> changes = config.getConfigurationChanges();
            assertEquals(1, changes.size());
            ConfigurationChange change = changes.get(0);
            assertTrue(change.getTimestamp() > 0);
            assertNotNull(change.getActor());
            assertFalse(change.getActor().trim().isEmpty());
            String description = change.getChanges();
            assertTrue(description.contains("severity: High -> Critical"), description);
            assertTrue(
                    description.contains(
                            "baseUrl: https://harbor.example.com/api/v2.0 -> https://harbor-new.example.com/api/v2.0"),
                    description);
            assertTrue(description.contains("webhookSecretId: secret-id -> new-secret-id"), description);
            assertTrue(description.contains("skipTlsVerify: false -> true"), description);
            assertTrue(description.contains("debugLogging: false -> true"), description);
            assertTrue(description.contains("severity: High -> Critical"), description);
            assertTrue(description.contains("timeout: (unset) -> 30m"), description);
            assertTrue(description.contains("pollInterval: (unset) -> 15s"), description);
            assertTrue(description.contains("abortPipeline: (unset) -> false"), description);
        });
    }

    @Test
    public void boundedNewestFirstTrailSurvivesControllerRestart() throws Throwable {
        story.then(r -> {
            HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
            for (int i = 0; i < 150; i++) {
                config.setSeverity(i % 2 == 0 ? Severity.High : Severity.Critical);
                HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                        HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
                config.setSeverity(i % 2 == 0 ? Severity.Critical : Severity.High);
                config.recordConfigurationChange(before);
            }
            config.save();
            assertEquals(100, config.getConfigurationChanges().size());
        });
        story.then(r -> {
            List<ConfigurationChange> changes =
                    HarborPluginGlobalConfiguration.get().getConfigurationChanges();
            assertEquals(100, changes.size());
            assertTrue(
                    changes.get(0).getChanges().contains("Critical -> High"),
                    changes.get(0).getChanges());
            for (int i = 1; i < changes.size(); i++) {
                assertTrue(changes.get(i - 1).getTimestamp() >= changes.get(i).getTimestamp());
            }
        });
    }
}
