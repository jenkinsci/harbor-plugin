package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.harbor.client.models.Severity;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import java.util.Map;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.junit.jupiter.api.Test;

class SeverityChoiceBindingTest {
    @Test
    void rejectsInvalidChoicesAndPreservesThePreviousSeverity() {
        var step = new WaitForHarborWebhookStep(null, null, null, null, null);
        var server = new HarborServer("server", "https://example.com/api/v2.0", null, false, false);
        step.setSeverityChoice(" High ");
        server.setSeverityChoice(" Medium ");
        for (String invalid : new String[] {"high", "HIGH", "Urgent", "1"}) {
            assertThrows(IllegalArgumentException.class, () -> step.setSeverityChoice(invalid));
            assertThrows(IllegalArgumentException.class, () -> server.setSeverityChoice(invalid));
        }
        assertEquals(Severity.High, step.getSeverity());
        assertEquals(Severity.Medium, server.getSeverity());
        step.setSeverityChoice("  ");
        server.setSeverityChoice(null);
        assertNull(step.getSeverity());
        assertNull(server.getSeverity());
    }

    @Test
    void bindsDefaultAndExplicitStepSeverities() throws Exception {
        var model = DescribableModel.of(WaitForHarborWebhookStep.class);

        assertNull(model.instantiate(Map.of("severityChoice", "")).getSeverity());
        assertEquals(
                Severity.High,
                model.instantiate(Map.of("severityChoice", "High")).getSeverity());
        assertEquals(
                Severity.Low,
                model.instantiate(Map.of("severity", Severity.Low)).getSeverity());
    }

    @Test
    void bindsServerDefaultAndExplicitSeverities() throws Exception {
        var model = DescribableModel.of(HarborServer.class);

        assertNull(model.instantiate(Map.of("severityChoice", "")).getSeverity());
        assertEquals(
                Severity.High,
                model.instantiate(Map.of("severityChoice", "High")).getSeverity());
        assertEquals(
                Severity.Low,
                model.instantiate(Map.of("severity", Severity.Low)).getSeverity());
    }
}
