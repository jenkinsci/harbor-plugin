package io.jenkins.plugins.harbor.action;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import hudson.Extension;
import hudson.model.RootAction;
import hudson.model.UnprotectedRootAction;
import hudson.security.csrf.CrumbExclusion;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.service.WebhookRateLimiter;
import io.jenkins.plugins.harbor.service.WebhookRegistry;
import io.jenkins.plugins.harbor.util.JsonParser;
import io.jenkins.plugins.harbor.webhook.WebhookAuthenticator;
import java.io.IOException;
import java.io.Reader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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
    public static final int MAX_CACHED_EVENTS = 10_000;
    private static final int BAD_REQUEST = HttpServletResponse.SC_BAD_REQUEST;
    private static final int UNAUTHORIZED = HttpServletResponse.SC_UNAUTHORIZED;
    private static final int PAYLOAD_TOO_LARGE = 413;
    private static final int TOO_MANY_REQUESTS = 429;
    private static final int MAX_REQUESTS_PER_MINUTE = 600;
    private static final Cache<String, HarborWebhookEvent> eventCache = Caffeine.newBuilder()
            .expireAfterWrite(2, TimeUnit.HOURS)
            .maximumSize(MAX_CACHED_EVENTS)
            .recordStats()
            .build();
    private final transient WebhookRegistry registry = new WebhookRegistry();
    private final transient WebhookRateLimiter rateLimiter =
            new WebhookRateLimiter(MAX_REQUESTS_PER_MINUTE, TimeUnit.MINUTES.toMillis(1));
    private final transient AtomicLong acceptedRequests = new AtomicLong();
    private final transient AtomicLong rejectedUnauthorizedRequests = new AtomicLong();
    private final transient AtomicLong rejectedOversizedRequests = new AtomicLong();
    private final transient AtomicLong rejectedMalformedRequests = new AtomicLong();
    private final transient AtomicLong rejectedRateLimitedRequests = new AtomicLong();
    private final transient AtomicLong dispatchedEvents = new AtomicLong();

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
        String remoteHost = req.getRemoteHost();
        if (!rateLimiter.allow(remoteHost, System.currentTimeMillis())) {
            rejectedRateLimitedRequests.incrementAndGet();
            logger.warning("Rejected Harbor webhook request from " + remoteHost + ": rate limit exceeded");
            rsp.sendError(TOO_MANY_REQUESTS, "Too many requests");
            return;
        }
        if (!WebhookAuthenticator.isAuthorized(req)) {
            rejectedUnauthorizedRequests.incrementAndGet();
            logger.warning("Rejected unauthenticated Harbor webhook request from " + remoteHost);
            rsp.sendError(UNAUTHORIZED, "Unauthorized");
            return;
        }

        String payload;
        try {
            payload = readBoundedPayload(req);
        } catch (PayloadTooLargeException e) {
            rejectedOversizedRequests.incrementAndGet();
            logger.warning("Rejected oversized Harbor webhook payload from " + remoteHost);
            rsp.sendError(PAYLOAD_TOO_LARGE, "Payload too large");
            return;
        }

        if (payload == null || payload.trim().isEmpty()) {
            rejectedMalformedRequests.incrementAndGet();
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
                        + harborWebhookEvent.getResources().size() + " from=" + remoteHost);
            }
            acceptedRequests.incrementAndGet();
            registry.dispatch(harborWebhookEvent);
            dispatchedEvents.incrementAndGet();
            rsp.setStatus(HttpServletResponse.SC_OK);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            rejectedMalformedRequests.incrementAndGet();
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Rejected malformed Harbor webhook payload from " + remoteHost, e);
            }
            rsp.sendError(BAD_REQUEST, "Invalid Harbor webhook payload");
        } catch (RuntimeException e) {
            // Never surface malformed input as an HTTP 500; listeners already isolate their own failures.
            rejectedMalformedRequests.incrementAndGet();
            logger.log(Level.WARNING, "Failed to process Harbor webhook payload from " + remoteHost, e);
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

    public long getAcceptedRequests() {
        return acceptedRequests.get();
    }

    public long getRejectedUnauthorizedRequests() {
        return rejectedUnauthorizedRequests.get();
    }

    public long getRejectedOversizedRequests() {
        return rejectedOversizedRequests.get();
    }

    public long getRejectedMalformedRequests() {
        return rejectedMalformedRequests.get();
    }

    public long getRejectedRateLimitedRequests() {
        return rejectedRateLimitedRequests.get();
    }

    public long getDispatchedEvents() {
        return dispatchedEvents.get();
    }

    private static final class PayloadTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
