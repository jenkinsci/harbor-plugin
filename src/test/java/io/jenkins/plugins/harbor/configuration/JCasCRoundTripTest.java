package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import io.jenkins.plugins.harbor.client.models.Severity;
import org.junit.jupiter.api.Test;

/**
 * Verifies that the plugin's global configuration is fully manageable through
 * configuration-as-code (see {@code harbor-jcasc.yml}).
 */
@WithJenkinsConfiguredWithCode
class JCasCRoundTripTest {

    @ConfiguredWithCode("harbor-jcasc.yml")
    static JenkinsConfiguredWithCodeRule j = new JenkinsConfiguredWithCodeRule();

    @Test
    void globalSettingsAreBoundFromYaml() {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        assertEquals(Severity.Critical, config.getSeverity());
        assertEquals("30m", config.getTimeout());
        assertEquals("15s", config.getPollInterval());
        assertFalse(config.isRequireWebhookSecret());
    }

    @Test
    void serverListIsBoundFromYaml() {
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        assertEquals(1, config.getServers().size());
        HarborServer server = config.getServers().get(0);
        assertEquals("local", server.getName());
        assertEquals("https://harbor.example.com/api/v2.0", server.getBaseUrl());
        assertEquals(Severity.Low, server.getSeverity());
        assertEquals("1h", server.getTimeout());
        assertEquals("60s", server.getPollInterval());
        assertEquals(Boolean.FALSE, server.getAbortPipeline());
        assertNull(server.getWebhookSecretId());
    }
}
