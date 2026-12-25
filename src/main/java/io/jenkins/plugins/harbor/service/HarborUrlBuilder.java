package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.domain.ExecutableImage;
import java.net.MalformedURLException;
import java.net.URL;

/**
 * Validates Harbor base URLs and builds Harbor UI/API URLs from the configured Harbor API base URL.
 */
public final class HarborUrlBuilder {
    private static final String API_SUFFIX = "/api/v2.0";

    private HarborUrlBuilder() {}

    /**
     * Validates that a Harbor base URL uses {@code http} or {@code https} and includes a host.
     *
     * @return {@code null} when valid, otherwise a user-facing validation error message
     */
    public static String validateBaseUrl(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "Harbor base URL is required.";
        }
        try {
            URL url = new URL(value.trim());
            String protocol = url.getProtocol();
            if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                return "Harbor base URL must use http or https.";
            }
            if (url.getHost() == null || url.getHost().isEmpty()) {
                return "Harbor base URL must include a host.";
            }
        } catch (MalformedURLException e) {
            return "Invalid URL: " + e.getMessage();
        }
        return null;
    }

    public static boolean isHttpUrl(String value) {
        return validateBaseUrl(value) == null;
    }

    /**
     * @return the trimmed URL when it is a valid {@code http}/{@code https} URL, otherwise {@code null}
     */
    public static String safeHttpUrl(String value) {
        return isHttpUrl(value) ? value.trim() : null;
    }

    public static String artifactUrl(String baseUrl, ExecutableImage image) {
        if (image == null || !isHttpUrl(baseUrl)) {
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
        String url = String.format(
                "%s/projects/%s/repositories/%s/artifacts-tab/artifacts/%s",
                base, image.getProject(), image.getRepository(), image.getImageDigest());
        return isHttpUrl(url) ? url : "";
    }
}
