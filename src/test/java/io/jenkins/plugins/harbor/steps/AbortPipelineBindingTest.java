package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.harbor.configuration.HarborServer;
import java.util.Map;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.junit.jupiter.api.Test;

class AbortPipelineBindingTest {
    @Test
    void rejectsInvalidChoicesAndPreservesThePreviousPolicy() {
        var step = new WaitForHarborWebhookStep(null, null, null, null, null);
        var server = new HarborServer("server", "https://example.com/api/v2.0", null, false, false);
        step.setAbortPipelineChoice(" true ");
        server.setAbortPipelineChoice(" false ");
        for (String invalid : new String[] {"ture", "yes", "TRUE"}) {
            assertThrows(IllegalArgumentException.class, () -> step.setAbortPipelineChoice(invalid));
            assertThrows(IllegalArgumentException.class, () -> server.setAbortPipelineChoice(invalid));
        }
        assertEquals(Boolean.TRUE, step.getAbortPipeline());
        assertEquals(Boolean.FALSE, server.getAbortPipeline());
        step.setAbortPipelineChoice("  ");
        server.setAbortPipelineChoice(null);
        assertNull(step.getAbortPipeline());
        assertNull(server.getAbortPipeline());
    }

    @Test
    void bindsInheritedAndExplicitAbortPolicies() throws Exception {
        var model = DescribableModel.of(WaitForHarborWebhookStep.class);

        assertNull(model.instantiate(Map.of("abortPipelineChoice", "")).getAbortPipeline());
        assertEquals(
                Boolean.TRUE,
                model.instantiate(Map.of("abortPipelineChoice", "true")).getAbortPipeline());
        assertEquals(
                Boolean.FALSE,
                model.instantiate(Map.of("abortPipelineChoice", "false")).getAbortPipeline());
        assertEquals(
                Boolean.FALSE, model.instantiate(Map.of("abortPipeline", false)).getAbortPipeline());
    }

    @Test
    void bindsServerDefaultAndExplicitPolicies() throws Exception {
        var model = DescribableModel.of(HarborServer.class);

        assertNull(model.instantiate(Map.of("abortPipelineChoice", "")).getAbortPipeline());
        assertEquals(
                Boolean.TRUE,
                model.instantiate(Map.of("abortPipelineChoice", "true")).getAbortPipeline());
        assertEquals(
                Boolean.FALSE,
                model.instantiate(Map.of("abortPipelineChoice", "false")).getAbortPipeline());
    }
}
