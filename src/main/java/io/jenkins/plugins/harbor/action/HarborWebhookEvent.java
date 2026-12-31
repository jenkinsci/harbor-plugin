package io.jenkins.plugins.harbor.action;

import io.jenkins.plugins.harbor.action.model.EventData;
import io.jenkins.plugins.harbor.action.model.Repository;
import io.jenkins.plugins.harbor.action.model.Resource;
import io.jenkins.plugins.harbor.action.model.WebhookEventPayload;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class HarborWebhookEvent {
    private WebhookEventPayload webhookEventPayload;
    private String digest;
    private String name;
    private String namespace;
    private String tag;
    private String resourceUrl;

    public HarborWebhookEvent(
            WebhookEventPayload webhookEventPayload,
            String digest,
            String name,
            String namespace,
            String tag,
            String resourceUrl) {
        this.webhookEventPayload = webhookEventPayload;
        this.digest = digest;
        this.name = name;
        this.namespace = namespace;
        this.tag = tag;
        this.resourceUrl = resourceUrl;
    }

    public HarborWebhookEvent(WebhookEventPayload webhookEventPayload) {
        validate(webhookEventPayload);
        this.webhookEventPayload = webhookEventPayload;
        EventData eventData = webhookEventPayload.getEventData();
        Resource[] resources = eventData.getResources();
        Resource first = resources == null || resources.length == 0 ? null : resources[0];
        Repository repository = eventData.getRepository();
        if (first != null) {
            this.digest = first.getDigest();
            this.tag = first.getTag();
            this.resourceUrl = first.getResourceURL();
        }
        if (repository != null) {
            this.name = repository.getName();
            this.namespace = repository.getNamespace();
        }
    }

    /**
     * Validate required fields before creating an event. Malformed webhook payloads are rejected by
     * the endpoint with HTTP 400 instead of throwing an uncaught runtime exception.
     */
    public static void validate(WebhookEventPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Webhook payload is required");
        }
        if (payload.getType() == null) {
            throw new IllegalArgumentException("Webhook payload type is required");
        }
        EventData data = payload.getEventData();
        if (data == null) {
            throw new IllegalArgumentException("Webhook payload event_data is required");
        }
        if (payload.getType().isTerminalScanEvent()) {
            Repository repository = data.getRepository();
            if (repository == null || isBlank(repository.getName()) || isBlank(repository.getNamespace())) {
                throw new IllegalArgumentException("Webhook payload repository is required for scan events");
            }
            Resource[] resources = data.getResources();
            if (resources == null || resources.length == 0) {
                throw new IllegalArgumentException("Webhook payload resources are required for scan events");
            }
            for (Resource resource : resources) {
                if (resource == null || isBlank(resource.getDigest())) {
                    throw new IllegalArgumentException("Webhook payload resource digest is required");
                }
            }
        } else if (data.getResources() != null) {
            for (Resource resource : data.getResources()) {
                if (resource != null
                        && resource.getDigest() != null
                        && resource.getDigest().trim().isEmpty()) {
                    throw new IllegalArgumentException("Webhook payload resource digest must not be blank");
                }
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public WebhookEventPayload getWebhookEventPayload() {
        return webhookEventPayload;
    }

    public void setWebhookEventPayload(WebhookEventPayload webhookEventPayload) {
        this.webhookEventPayload = webhookEventPayload;
    }

    public String getDigest() {
        return digest;
    }

    public void setDigest(String digest) {
        this.digest = digest;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getNamespace() {
        return namespace;
    }

    public void setNamespace(String namespace) {
        this.namespace = namespace;
    }

    public String getTag() {
        return tag;
    }

    public void setTag(String tag) {
        this.tag = tag;
    }

    public String getResourceUrl() {
        return resourceUrl;
    }

    public void setResourceUrl(String resourceUrl) {
        this.resourceUrl = resourceUrl;
    }

    public String getImageName() {
        StringBuilder builder = new StringBuilder();
        if (namespace != null && !namespace.trim().isEmpty()) {
            builder.append(namespace);
        }
        if (name != null && !name.trim().isEmpty()) {
            if (builder.length() > 0) {
                builder.append('/');
            }
            builder.append(name);
        }
        if (tag != null && !tag.trim().isEmpty()) {
            if (builder.length() > 0) {
                builder.append(':');
            }
            builder.append(tag);
        }
        if (digest != null && !digest.trim().isEmpty()) {
            if (builder.length() > 0) {
                builder.append('@');
            }
            builder.append(digest);
        }
        return builder.length() == 0 ? "<unknown>" : builder.toString();
    }

    public List<Resource> getResources() {
        if (webhookEventPayload == null
                || webhookEventPayload.getEventData() == null
                || webhookEventPayload.getEventData().getResources() == null) {
            return Collections.emptyList();
        }
        List<Resource> resources = new ArrayList<>();
        for (Resource resource : webhookEventPayload.getEventData().getResources()) {
            if (resource != null) {
                resources.add(resource);
            }
        }
        return resources;
    }

    public List<Resource> getResourcesForDigest(String targetDigest) {
        if (targetDigest == null) {
            return Collections.emptyList();
        }
        List<Resource> matching = new ArrayList<>();
        for (Resource resource : getResources()) {
            if (targetDigest.equals(resource.getDigest())) {
                matching.add(resource);
            }
        }
        return matching;
    }

    public List<String> getResourceDigests() {
        List<String> digests = new ArrayList<>();
        for (Resource resource : getResources()) {
            if (resource.getDigest() != null && !resource.getDigest().trim().isEmpty()) {
                digests.add(resource.getDigest());
            }
        }
        return digests;
    }
}
