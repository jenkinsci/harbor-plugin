package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.jenkins.plugins.harbor.domain.WaitingPolicy;
import io.jenkins.plugins.harbor.domain.WaitingPolicySource;
import org.junit.jupiter.api.Test;

class WaitingPolicyResolverTest {

    @Test
    void stepValuesWinOverServerAndGlobal() {
        WaitingPolicy policy =
                WaitingPolicyResolver.resolve("10s", "30s", "1h", "5s", "15s", "30s", Boolean.FALSE, Boolean.TRUE);
        assertEquals("10s", policy.getTimeout());
        assertEquals(WaitingPolicySource.PIPELINE_STEP, policy.getTimeoutSource());
        assertEquals("5s", policy.getPollInterval());
        assertEquals(WaitingPolicySource.PIPELINE_STEP, policy.getPollIntervalSource());
        assertEquals(false, policy.isAbortPipeline());
        assertEquals(WaitingPolicySource.PIPELINE_STEP, policy.getAbortPipelineSource());
    }

    @Test
    void serverValuesWinOverGlobalWhenStepUnset() {
        WaitingPolicy policy = WaitingPolicyResolver.resolve(null, "2m", "1h", "", "45s", "30s", null, Boolean.FALSE);
        assertEquals("2m", policy.getTimeout());
        assertEquals(WaitingPolicySource.SERVER_DEFAULT, policy.getTimeoutSource());
        assertEquals("45s", policy.getPollInterval());
        assertEquals(WaitingPolicySource.SERVER_DEFAULT, policy.getPollIntervalSource());
        assertEquals(false, policy.isAbortPipeline());
        assertEquals(WaitingPolicySource.SERVER_DEFAULT, policy.getAbortPipelineSource());
    }

    @Test
    void globalValuesApplyWhenStepAndServerUnset() {
        WaitingPolicy policy = WaitingPolicyResolver.resolve("", null, "1h30m", null, "  ", "30s", null, null);
        assertEquals("1h30m", policy.getTimeout());
        assertEquals(WaitingPolicySource.GLOBAL_DEFAULT, policy.getTimeoutSource());
        assertEquals("30s", policy.getPollInterval());
        assertEquals(WaitingPolicySource.GLOBAL_DEFAULT, policy.getPollIntervalSource());
        assertEquals(true, policy.isAbortPipeline());
        assertEquals(WaitingPolicySource.BUILT_IN, policy.getAbortPipelineSource());
    }

    @Test
    void builtInDefaultsWhenNothingConfigured() {
        WaitingPolicy policy = WaitingPolicyResolver.resolve(null, null, "", null, null, null, null, null);
        assertEquals(null, policy.getTimeout());
        assertEquals(WaitingPolicySource.BUILT_IN, policy.getTimeoutSource());
        assertEquals(null, policy.getPollInterval());
        assertEquals(WaitingPolicySource.BUILT_IN, policy.getPollIntervalSource());
        assertEquals(true, policy.isAbortPipeline());
        assertEquals(WaitingPolicySource.BUILT_IN, policy.getAbortPipelineSource());
    }
}
