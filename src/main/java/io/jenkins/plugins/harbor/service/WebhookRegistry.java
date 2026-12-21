package io.jenkins.plugins.harbor.service;

import io.jenkins.plugins.harbor.action.HarborWebhookEvent;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe webhook listener registry. Registration is idempotent per listener instance and a
 * failing listener never prevents other listeners or the HTTP endpoint from completing.
 */
public class WebhookRegistry {
    private static final Logger logger = Logger.getLogger(WebhookRegistry.class.getName());

    private final CopyOnWriteArrayList<Consumer<HarborWebhookEvent>> listeners = new CopyOnWriteArrayList<>();

    public void addListener(Consumer<HarborWebhookEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Consumer<HarborWebhookEvent> listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void dispatch(HarborWebhookEvent event) {
        for (Consumer<HarborWebhookEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                logger.log(
                        Level.WARNING,
                        "Harbor webhook listener failed for digest " + (event == null ? "<null>" : event.getDigest()),
                        e);
            }
        }
    }

    public int size() {
        return listeners.size();
    }
}
