package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import hudson.model.Descriptor;
import hudson.util.Secret;
import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.domain.ConfigurationChange;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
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
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);

        List<ConfigurationChange> changes = config.getConfigurationChanges();
        assertEquals(1, changes.size());
        String description = changes.get(0).getChanges();
        assertTrue(description.contains("severity: High -> Critical"), description);
        assertTrue(description.contains("timeout: 1h -> 30m"), description);
        assertTrue(description.contains("requireWebhookSecret: false -> true"), description);
        assertTrue(description.contains("server local: added"), description);
        assertTrue(changes.get(0).getTimestamp() > 0);
    }

    @Test
    public void serverSettingChangesAreRecorded(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        HarborServer beforeServer =
                new HarborServer("local", "https://harbor.example.com/api/v2.0", "old-secret-id", false, false);
        beforeServer.setSeverity(Severity.High);
        beforeServer.setTimeout("30m");
        beforeServer.setPollInterval("15s");
        beforeServer.setAbortPipeline(Boolean.TRUE);
        config.setServers(Collections.singletonList(beforeServer));
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);

        HarborServer afterServer =
                new HarborServer("local", "https://harbor-new.example.com/api/v2.0", "new-secret-id", true, true);
        afterServer.setSeverity(Severity.Critical);
        afterServer.setTimeout("1h");
        afterServer.setPollInterval("60s");
        afterServer.setAbortPipeline(Boolean.FALSE);
        config.setServers(Collections.singletonList(afterServer));
        config.recordConfigurationChange(before);

        List<ConfigurationChange> changes = config.getConfigurationChanges();
        assertEquals(1, changes.size());
        String description = changes.get(0).getChanges();
        assertTrue(description.contains("server local: "), description);
        assertTrue(
                description.contains(
                        "baseUrl: https://harbor.example.com/api/v2.0 -> https://harbor-new.example.com/api/v2.0"),
                description);
        assertTrue(description.contains("webhookSecretId: old-secret-id -> new-secret-id"), description);
        assertTrue(description.contains("skipTlsVerify: false -> true"), description);
        assertTrue(description.contains("debugLogging: false -> true"), description);
        assertTrue(description.contains("severity: High -> Critical"), description);
        assertTrue(description.contains("timeout: 30m -> 1h"), description);
        assertTrue(description.contains("pollInterval: 15s -> 60s"), description);
        assertTrue(description.contains("abortPipeline: true -> false"), description);
    }

    @Test
    public void serverAddRemoveAndRenameAreRecorded(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);

        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);
        assertTrue(
                config.getConfigurationChanges().get(0).getChanges().contains("server local: added"),
                config.getConfigurationChanges().get(0).getChanges());

        before = HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.singletonList(
                new HarborServer("renamed", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);
        String renameDescription = config.getConfigurationChanges().get(0).getChanges();
        assertTrue(renameDescription.contains("server local: removed"), renameDescription);
        assertTrue(renameDescription.contains("server renamed: added"), renameDescription);

        before = HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.emptyList());
        config.recordConfigurationChange(before);
        assertTrue(
                config.getConfigurationChanges().get(0).getChanges().contains("server renamed: removed"),
                config.getConfigurationChanges().get(0).getChanges());
    }

    @Test
    public void baseUrlCredentialsAreRedacted(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(new HarborServer(
                "local", "https://alice:old-secret@harbor.example.com/api/v2.0?token=old-token", null, false, false)));
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.singletonList(new HarborServer(
                "local", "https://bob:new-secret@harbor.example.com/api/v3.0?token=new-token", null, false, false)));
        config.recordConfigurationChange(before);

        String description = config.getConfigurationChanges().get(0).getChanges();
        assertTrue(description.contains("baseUrl:"), description);
        assertTrue(description.contains("<redacted>@harbor.example.com"), description);
        assertTrue(description.contains("/api/v2.0?<redacted> -> "), description);
        assertTrue(description.contains("/api/v3.0?<redacted>"), description);
        assertFalse(description.contains("alice"), description);
        assertFalse(description.contains("bob"), description);
        assertFalse(description.contains("old-secret"), description);
        assertFalse(description.contains("new-secret"), description);
        assertFalse(description.contains("old-token"), description);
        assertFalse(description.contains("new-token"), description);
    }

    @Test
    public void baseUrlWithOnlyRedactedPartsChangedIsStillRecorded(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://alice:old-secret@harbor.example.com/api/v2.0", null, false, false)));
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://bob:new-secret@harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);

        String description = config.getConfigurationChanges().get(0).getChanges();
        assertTrue(description.contains("baseUrl: <redacted URL changed>"), description);
        assertFalse(description.contains("alice"), description);
        assertFalse(description.contains("old-secret"), description);
        assertFalse(description.contains("new-secret"), description);
    }

    @Test
    public void webhookCredentialChangesNeverRecordSecretValues(JenkinsRule j) {
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new StringCredentialsImpl(
                        CredentialsScope.GLOBAL,
                        "webhook-secret-id",
                        null,
                        Secret.fromString("super-secret-webhook-token")));
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", "webhook-secret-id", false, false)));
        config.recordConfigurationChange(before);

        String added = config.getConfigurationChanges().get(0).getChanges();
        assertTrue(added.contains("server local: added"), added);
        assertFalse(added.contains("super-secret-webhook-token"), added);

        before = HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(Collections.singletonList(
                new HarborServer("local", "https://harbor.example.com/api/v2.0", null, false, false)));
        config.recordConfigurationChange(before);
        String cleared = config.getConfigurationChanges().get(0).getChanges();
        assertTrue(cleared.contains("webhookSecretId: webhook-secret-id -> (unset)"), cleared);
        assertFalse(cleared.contains("super-secret-webhook-token"), cleared);
    }

    @Test
    public void noEntryIsRecordedWhenNothingChanged(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        config.setServers(List.of(
                new HarborServer("a", "https://a.example.com/api/v2.0", null, false, false),
                new HarborServer("b", "https://b.example.com/api/v2.0", null, false, false)));
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setServers(List.of(
                new HarborServer("b", "https://b.example.com/api/v2.0", null, false, false),
                new HarborServer("a", "https://a.example.com/api/v2.0", null, false, false)));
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

    @Test
    public void validateServersRejectsInvalidAndNonHttpBaseUrls(JenkinsRule j) {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        for (String invalidUrl : new String[] {
            "", "javascript:alert(1)", "ftp://harbor.example.com/api/v2.0", "https:///missing-host", "not-a-url"
        }) {
            config.setServers(Collections.singletonList(new HarborServer("bad", invalidUrl, null, false, false)));
            assertThrows(Descriptor.FormException.class, config::validateServers, invalidUrl);
        }

        config.setServers(Collections.singletonList(
                new HarborServer("good", "https://harbor.example.com/api/v2.0", null, false, false)));
        try {
            config.validateServers();
        } catch (Descriptor.FormException e) {
            throw new AssertionError("Expected valid https URL to pass validation", e);
        }
    }

    @Test
    public void concurrentAuditRecordingStaysBoundedAndReadable(JenkinsRule j) throws Exception {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        config.setSeverity(Severity.High);
        HarborPluginGlobalConfiguration.ConfigurationSnapshot before =
                HarborPluginGlobalConfiguration.ConfigurationSnapshot.of(config);
        config.setSeverity(Severity.Critical);

        int threads = 8;
        int iterationsPerThread = 25;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    for (int i = 0; i < iterationsPerThread; i++) {
                        config.recordConfigurationChange(before);
                        assertTrue(config.getConfigurationChanges().size() <= 100);
                    }
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(100, config.getConfigurationChanges().size());
    }
}
