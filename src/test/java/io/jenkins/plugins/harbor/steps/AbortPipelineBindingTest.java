package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.jenkins.plugins.harbor.configuration.HarborServer;
import java.util.Map;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.junit.jupiter.api.Test;

class AbortPipelineBindingTest {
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
