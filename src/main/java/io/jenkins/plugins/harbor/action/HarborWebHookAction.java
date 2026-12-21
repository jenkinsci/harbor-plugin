package io.jenkins.plugins.harbor.action;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import hudson.Extension;
import hudson.model.RootAction;
import hudson.model.UnprotectedRootAction;
import hudson.security.csrf.CrumbExclusion;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.service.WebhookRegistry;
import io.jenkins.plugins.harbor.util.JsonParser;
import io.jenkins.plugins.harbor.webhook.WebhookAuthenticator;
import java.io.IOException;
import java.io.Reader;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.StaplerRequest;
import org.kohsuke.stapler.StaplerResponse;
import org.kohsuke.stapler.interceptor.RequirePOST;

@Extension
public class HarborWebHookAction extends CrumbExclusion implements UnprotectedRootAction {
    private static final Logger logger = Logger.getLogger(HarborWebHookAction.class.getName());
    private static final String URL_NAME = "harbor-webhook";
    static final int MAX_PAYLOAD_SIZE_CHARS = 1024 * 1024;
    private static final int BAD_REQUEST = HttpServletResponse.SC_BAD_REQUEST;
    private static final int UNAUTHORIZED = HttpServletResponse.SC_UNAUTHORIZED;
    private static final int PAYLOAD_TOO_LARGE = 413;
    private static final Cache<String, HarborWebhookEvent> eventCache = Caffeine.newBuilder()
            .expireAfterWrite(2, TimeUnit.HOURS)
            .recordStats()
            .build();
    private final transient WebhookRegistry registry = new WebhookRegistry();

    public static HarborWebHookAction get() {
        return Jenkins.get().getExtensionList(RootAction.class).get(HarborWebHookAction.class);
    }

    public static Cache<String, HarborWebhookEvent> getEventCache() {
        return eventCache;
    }

    /**
     * Harbor WebHook API
     *
     * @param req StaplerRequest
     * @param rsp StaplerResponse
     * @throws IOException Invalid JSON Payload
     * @see <a href="https://wiki.jenkins-ci.org/display/JENKINS/Web+Method">Web+Method</a>
     */
    @RequirePOST
    @SuppressWarnings("lgtm[jenkins/no-permission-check]")
    public void doIndex(StaplerRequest req, StaplerResponse rsp) throws IOException {
        if (!WebhookAuthenticator.isAuthorized(req)) {
            logger.warning("Rejected unauthenticated Harbor webhook request from " + req.getRemoteHost());
            rsp.sendError(UNAUTHORIZED, "Unauthorized");
            return;
        }

        String payload;
        try {
            payload = readBoundedPayload(req);
        } catch (PayloadTooLargeException e) {
            logger.warning("Rejected oversized Harbor webhook payload from " + req.getRemoteHost());
            rsp.sendError(PAYLOAD_TOO_LARGE, "Payload too large");
            return;
        }

        if (payload == null || payload.trim().isEmpty()) {
            rsp.sendError(BAD_REQUEST, "Empty webhook payload");
            return;
        }

        try {
            WebhookEventPayload webhookEventPayload = JsonParser.toJava(payload, WebhookEventPayload.class);
            HarborWebhookEvent harborWebhookEvent = new HarborWebhookEvent(webhookEventPayload);
            for (String digest : harborWebhookEvent.getResourceDigests()) {
                eventCache.put(digest, harborWebhookEvent);
            }
            if (logger.isLoggable(Level.FINE)) {
                logger.fine("Accepted Harbor webhook event type="
                        + webhookEventPayload.getType() + " resources="
                        + harborWebhookEvent.getResources().size() + " from=" + req.getRemoteHost());
            }
            registry.dispatch(harborWebhookEvent);
            rsp.setStatus(HttpServletResponse.SC_OK);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Rejected malformed Harbor webhook payload from " + req.getRemoteHost(), e);
            }
            rsp.sendError(BAD_REQUEST, "Invalid Harbor webhook payload");
        } catch (RuntimeException e) {
            // Never surface malformed input as an HTTP 500; listeners already isolate their own failures.
            logger.log(Level.WARNING, "Failed to process Harbor webhook payload from " + req.getRemoteHost(), e);
            rsp.sendError(BAD_REQUEST, "Invalid Harbor webhook payload");
        }
    }

    private static String readBoundedPayload(StaplerRequest req) throws IOException {
        if (req.getContentLengthLong() > MAX_PAYLOAD_SIZE_CHARS) {
            throw new PayloadTooLargeException();
        }
        StringBuilder builder = new StringBuilder();
        char[] buffer = new char[2048];
        try (Reader reader = req.getReader()) {
            int read;
            while ((read = reader.read(buffer)) != -1) {
                builder.append(buffer, 0, read);
                if (builder.length() > MAX_PAYLOAD_SIZE_CHARS) {
                    throw new PayloadTooLargeException();
                }
            }
        }
        return builder.toString();
    }

    public void addListener(Consumer<HarborWebhookEvent> harborWebhookEventConsumer) {
        registry.addListener(harborWebhookEventConsumer);
    }

    public void removeListener(Consumer<HarborWebhookEvent> harborWebhookEventConsumer) {
        registry.removeListener(harborWebhookEventConsumer);
    }

    public int getListenerCount() {
        return registry.size();
    }

    @Override
    public String getIconFileName() {
        return null;
    }

    @Override
    public String getDisplayName() {
        return null;
    }

    @Override
    public String getUrlName() {
        return URL_NAME;
    }

    @Override
    public boolean process(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String pathInfo = request.getPathInfo();
        if (pathInfo != null && (pathInfo.equals("/" + URL_NAME + "/") || pathInfo.equals("/" + URL_NAME))) {
            chain.doFilter(request, response);
            return true;
        }

        return false;
    }

    public HarborWebhookEvent getWebhookEventForDigest(String digest) {
        return digest == null ? null : eventCache.getIfPresent(digest);
    }

    private static final class PayloadTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
