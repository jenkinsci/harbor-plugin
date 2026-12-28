package io.jenkins.plugins.harbor.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.harbor.client.models.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class HarborServerFormTest {
    @Test
    void roundTripsUnsetAndExplicitPoliciesThroughGlobalForm(JenkinsRule j) throws Exception {
        var config = HarborPluginGlobalConfiguration.get();
        var server = new HarborServer("test", "https://example.com/api/v2.0", null, false, false);
        config.setServers(List.of(server));
        j.configRoundtrip();
        assertNull(config.getServers().get(0).getAbortPipeline());
        assertNull(config.getServers().get(0).getSeverity());

        config.getServers().get(0).setSeverityChoice("High");
        j.configRoundtrip();
        assertEquals(Severity.High, config.getServers().get(0).getSeverity());
        config.getServers().get(0).setSeverityChoice("");
        j.configRoundtrip();
        assertNull(config.getServers().get(0).getSeverity());

        config.getServers().get(0).setAbortPipelineChoice("false");
        j.configRoundtrip();
        assertEquals(Boolean.FALSE, config.getServers().get(0).getAbortPipeline());

        config.getServers().get(0).setAbortPipelineChoice("");
        j.configRoundtrip();
        assertNull(config.getServers().get(0).getAbortPipeline());
    }
}
