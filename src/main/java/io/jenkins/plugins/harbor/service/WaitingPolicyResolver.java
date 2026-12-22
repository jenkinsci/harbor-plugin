package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.domain.WaitingPolicy;
import io.jenkins.plugins.harbor.domain.WaitingPolicySource;

/**
 * Pure resolution of the effective waiting policy (timeout, poll interval, abort pipeline).
 * <p>
 * Timeout and poll interval use the same three-level precedence as the severity threshold:
 * pipeline step &gt; server default &gt; global default. Abort pipeline is two-level:
 * pipeline step &gt; server default (falling back to {@code true} when neither is set).
 */
public final class WaitingPolicyResolver {
    private WaitingPolicyResolver() {}

    public static WaitingPolicy resolve(
            String stepTimeout,
            String serverTimeout,
            String globalTimeout,
            String stepPollInterval,
            String serverPollInterval,
            String globalPollInterval,
            Boolean stepAbortPipeline,
            Boolean serverAbortPipeline) {
        return new WaitingPolicy(
                resolveDuration(stepTimeout, serverTimeout, globalTimeout),
                resolveDuration(stepPollInterval, serverPollInterval, globalPollInterval),
                resolveAbort(stepAbortPipeline, serverAbortPipeline),
                durationSource(stepTimeout, serverTimeout, globalTimeout),
                durationSource(stepPollInterval, serverPollInterval, globalPollInterval),
                abortSource(stepAbortPipeline, serverAbortPipeline));
    }

    private static String resolveDuration(String step, String server, String global) {
        String value = firstSet(step, server, global);
        return value == null ? null : value.trim();
    }

    private static boolean resolveAbort(Boolean step, Boolean server) {
        if (step != null) {
            return step;
        }
        return server != null ? server : true;
    }

    private static WaitingPolicySource durationSource(String step, String server, String global) {
        if (isSet(step)) {
            return WaitingPolicySource.PIPELINE_STEP;
        }
        if (isSet(server)) {
            return WaitingPolicySource.SERVER_DEFAULT;
        }
        return isSet(global) ? WaitingPolicySource.GLOBAL_DEFAULT : WaitingPolicySource.BUILT_IN;
    }

    private static WaitingPolicySource abortSource(Boolean step, Boolean server) {
        if (step != null) {
            return WaitingPolicySource.PIPELINE_STEP;
        }
        return server != null ? WaitingPolicySource.SERVER_DEFAULT : WaitingPolicySource.BUILT_IN;
    }

    private static String firstSet(String step, String server, String global) {
        if (isSet(step)) {
            return step;
        }
        if (isSet(server)) {
            return server;
        }
        return isSet(global) ? global : null;
    }

    private static boolean isSet(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
