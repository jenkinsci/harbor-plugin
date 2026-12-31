package io.jenkins.plugins.harbor.webhook;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import hudson.security.ACL;
import io.jenkins.plugins.harbor.configuration.HarborPluginGlobalConfiguration;
import io.jenkins.plugins.harbor.configuration.HarborServer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import javax.servlet.http.HttpServletRequest;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.plaincredentials.StringCredentials;

/**
 * Verifies Harbor webhook requests against the {@code webhookSecretId} StringCredentials configured
 * on Harbor servers.
 *
 * <p>Harbor's HTTP webhook target can be configured with an {@code auth_header} value, for example
 * {@code Bearer <secret>}. The plugin accepts either the {@code Authorization} header (with or
 * without a {@code Bearer } prefix) or {@code X-Harbor-Webhook-Token}. Comparison hashes both
 * values and uses {@link MessageDigest#isEqual(byte[], byte[])} so secrets are never compared with
 * a timing-unsafe equality operation and are never logged.
 *
 * <p>Backward compatibility: if no Harbor server configures a webhook secret, requests are accepted
 * and a warning is logged once. As soon as at least one server configures a secret, a valid secret
 * is required for all webhook deliveries.
 */
public final class WebhookAuthenticator {
    private static final Logger logger = Logger.getLogger(WebhookAuthenticator.class.getName());
    private static final AtomicBoolean warnedUnconfigured = new AtomicBoolean(false);
    private static final AtomicBoolean warnedStrictUnconfigured = new AtomicBoolean(false);
    private static final AtomicBoolean warnedMissingCredential = new AtomicBoolean(false);

    private WebhookAuthenticator() {}

    public static boolean isAuthorized(HttpServletRequest request) {
        List<String> secretIds = new ArrayList<>();
        List<String> secrets = new ArrayList<>();
        HarborPluginGlobalConfiguration config = HarborPluginGlobalConfiguration.get();
        boolean requireWebhookSecret = false;
        if (config != null) {
            requireWebhookSecret = config.isRequireWebhookSecret();
            for (HarborServer server : config.getServers()) {
                if (server != null
                        && server.getWebhookSecretId() != null
                        && !server.getWebhookSecretId().trim().isEmpty()) {
                    secretIds.add(server.getWebhookSecretId().trim());
                }
            }
        }
        if (secretIds.isEmpty()) {
            if (requireWebhookSecret) {
                if (warnedStrictUnconfigured.compareAndSet(false, true)) {
                    logger.warning("Rejected Harbor webhook request: webhook authentication is required "
                            + "but no webhook secret is configured. Configure a Webhook Secret credential "
                            + "on a Harbor server or disable 'Require webhook secret'.");
                }
                return false;
            }
            if (warnedUnconfigured.compareAndSet(false, true)) {
                logger.warning("No Harbor webhook secret is configured. Harbor webhook requests are accepted "
                        + "without authentication for backward compatibility; configure a "
                        + "Webhook Secret credential on each Harbor server to authenticate webhooks.");
            }
            return true;
        }

        Jenkins jenkins = Jenkins.getInstanceOrNull();
        if (jenkins != null) {
            for (StringCredentials credential : CredentialsProvider.lookupCredentials(
                    StringCredentials.class, jenkins, ACL.SYSTEM, Collections.emptyList())) {
                if (secretIds.contains(credential.getId())
                        && credential.getSecret() != null
                        && !credential.getSecret().getPlainText().isEmpty()) {
                    secrets.add(credential.getSecret().getPlainText());
                }
            }
        }
        if (secrets.isEmpty()) {
            if (warnedMissingCredential.compareAndSet(false, true)) {
                logger.warning("Harbor webhook secret credential could not be resolved; rejecting webhook "
                        + "requests until the credential is fixed.");
            }
            return false;
        }

        String provided = extractToken(request);
        return provided != null && matches(provided, secrets);
    }

    static String extractToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String header = request.getHeader("Authorization");
        if (header == null || header.trim().isEmpty()) {
            header = request.getHeader("X-Harbor-Webhook-Token");
        }
        if (header == null) {
            return null;
        }
        String token = header.trim();
        if (token.equalsIgnoreCase("Bearer")) {
            return null;
        }
        if (token.length() > 7 && token.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = token.substring(7).trim();
        }
        return token.isEmpty() ? null : token;
    }

    public static boolean matches(String provided, Collection<String> expectedSecrets) {
        if (provided == null || expectedSecrets == null || expectedSecrets.isEmpty()) {
            return false;
        }
        byte[] providedHash = sha256(provided);
        boolean matched = false;
        for (String expected : expectedSecrets) {
            if (expected == null || expected.isEmpty()) {
                continue;
            }
            // Evaluate every candidate to avoid short-circuit timing leaks.
            matched |= MessageDigest.isEqual(providedHash, sha256(expected));
        }
        return matched;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
