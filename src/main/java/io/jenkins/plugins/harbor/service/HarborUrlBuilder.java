package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.domain.ExecutableImage;

/**
 * Builds Harbor UI/API URLs from the configured Harbor API base URL.
 */
public final class HarborUrlBuilder {
    private static final String API_SUFFIX = "/api/v2.0";

    private HarborUrlBuilder() {}

    public static String artifactUrl(String baseUrl, ExecutableImage image) {
        if (baseUrl == null || baseUrl.trim().isEmpty() || image == null) {
            return "";
        }
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith(API_SUFFIX)) {
            base = base.substring(0, base.length() - API_SUFFIX.length());
        }
        // Harbor exposes the API at /api/v2.0 and the portal under /harbor by default.
        if (!base.endsWith("/harbor")) {
            base = base + "/harbor";
        }
        return String.format(
                "%s/projects/%s/repositories/%s/artifacts-tab/artifacts/%s",
                base, image.getProject(), image.getRepository(), image.getImageDigest());
    }
}
