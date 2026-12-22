package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.util.XStream2;
import io.jenkins.plugins.harbor.client.models.Severity;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class HarborConfigurationCompatibilityTest {

    @Test
    void legacyConfigurationWithoutSeverityDefaultsToHigh() {
        String legacyXml = "<io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration>"
                + "<servers>"
                + "<io.jenkins.plugins.harbor.configuration.HarborServer>"
                + "<name>Harbor</name>"
                + "<baseUrl>https://harbor.example.com/api/v2.0</baseUrl>"
                + "<skipTlsVerify>false</skipTlsVerify>"
                + "<debugLogging>false</debugLogging>"
                + "</io.jenkins.plugins.harbor.configuration.HarborServer>"
                + "</servers>"
                + "</io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration>";
        HarborPluginGlobalConfiguration config = (HarborPluginGlobalConfiguration) new XStream2().fromXML(legacyXml);
        assertEquals(Severity.High, config.getSeverity());
        assertFalse(config.isRequireWebhookSecret());
        assertEquals(1, config.getServers().size());
        HarborServer server = config.getServers().get(0);
        assertEquals("Harbor", server.getName());
        assertEquals("https://harbor.example.com/api/v2.0", server.getBaseUrl());
        assertNull(server.getWebhookSecretId());
        assertNull(server.getSeverity());
    }

    @Test
    void emptyConfigurationIsNullSafe() {
        HarborPluginGlobalConfiguration config = (HarborPluginGlobalConfiguration)
                new XStream2().fromXML("<io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration/>");
        assertTrue(config.getServers().isEmpty());
        assertEquals(Severity.High, config.getSeverity());
        assertFalse(config.isRequireWebhookSecret());
        config.setSeverity(null);
        assertEquals(Severity.High, config.getSeverity());
        config.setServers(Collections.emptyList());
        assertEquals(0, config.getServers().size());
    }

    @Test
    void strictWebhookSettingIsDeserialized() {
        String xml = "<io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration>"
                + "<requireWebhookSecret>true</requireWebhookSecret>"
                + "</io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration>";
        HarborPluginGlobalConfiguration config = (HarborPluginGlobalConfiguration) new XStream2().fromXML(xml);
        assertTrue(config.isRequireWebhookSecret());
    }
}
