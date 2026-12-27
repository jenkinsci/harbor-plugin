package io.jenkins.plugins.harbor.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import io.jenkins.plugins.harbor.util.JsonParser;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

class WebhookSecurityTest {

    @Test
    void tokenComparisonUsesExactSecretMatch() {
        assertTrue(WebhookAuthenticator.matches("secret-1", Collections.singletonList("secret-1")));
        assertTrue(WebhookAuthenticator.matches("secret-2", Arrays.asList("secret-1", "secret-2")));
        assertFalse(WebhookAuthenticator.matches("secret-3", Arrays.asList("secret-1", "secret-2")));
        assertFalse(WebhookAuthenticator.matches("", Collections.singletonList("secret-1")));
        assertFalse(WebhookAuthenticator.matches(null, Collections.singletonList("secret-1")));
        assertFalse(WebhookAuthenticator.matches("secret-1", Collections.emptyList()));
        assertFalse(WebhookAuthenticator.matches("secret-1", null));
    }

    @Test
    void extractsAuthorizationBearerRawOrCustomHeader() {
        assertEquals("top-secret", WebhookAuthenticator.extractToken(request("Authorization", "Bearer top-secret")));
        assertEquals("top-secret", WebhookAuthenticator.extractToken(request("Authorization", "top-secret")));
        assertEquals("top-secret", WebhookAuthenticator.extractToken(request("X-Harbor-Webhook-Token", "top-secret")));
        assertNull(WebhookAuthenticator.extractToken(request(null, null)));
        assertNull(WebhookAuthenticator.extractToken(null));
        assertNull(WebhookAuthenticator.extractToken(request("Authorization", "Bearer ")));
    }

    private static HttpServletRequest request(String headerName, String headerValue) {
        Map<String, String> headers = new HashMap<>();
        if (headerName != null) {
            headers.put(headerName, headerValue);
        }
        return (HttpServletRequest) Proxy.newProxyInstance(
                WebhookSecurityTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getHeader".equals(method.getName()) && args != null && args.length == 1) {
                        return headers.get(args[0]);
                    }
                    if ("toString".equals(method.getName())) {
                        return "MockHttpServletRequest";
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        return 0;
    }

    @Test
    void rejectsMalformedWebhookPayloads() throws JsonProcessingException {
        assertThrows(IllegalArgumentException.class, () -> new HarborWebhookEvent(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava("{}", WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{}}", WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                                + "\"namespace\":\"n\"},\"resources\":[]}}",
                        WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                                + "\"namespace\":\"n\"},\"resources\":[{}]}}",
                        WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{\"repository\":{\"name\":\"\","
                                + "\"namespace\":\"n\"},\"resources\":[{\"digest\":\"sha256:abc\"}]}}",
                        WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_FAILED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                                + "\"namespace\":\"n\"},\"resources\":[{}]}}",
                        WebhookEventPayload.class)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarborWebhookEvent(JsonParser.toJava(
                        "{\"type\":\"SCANNING_STOPPED\",\"event_data\":{\"resources\":[{\"digest\":\"sha256:abc\"}]}}",
                        WebhookEventPayload.class)));
    }

    @Test
    void acceptsPayloadWithMultipleResourcesAndDigests() throws JsonProcessingException {
        WebhookEventPayload payload = JsonParser.toJava(
                "{\"type\":\"SCANNING_COMPLETED\",\"event_data\":{\"repository\":{\"name\":\"r\","
                        + "\"namespace\":\"n\"},\"resources\":[{\"digest\":\"sha256:a\"},"
                        + "{\"digest\":\"sha256:b\"}]}}",
                WebhookEventPayload.class);
        HarborWebhookEvent event = new HarborWebhookEvent(payload);
        assertEquals(Arrays.asList("sha256:a", "sha256:b"), event.getResourceDigests());
        assertEquals(1, event.getResourcesForDigest("sha256:b").size());
        assertTrue(event.getResourcesForDigest("sha256:missing").isEmpty());
    }
}
