package io.jenkins.plugins.harbor.domain;

import java.io.Serializable;
import java.text.DateFormat;
import java.util.Date;

/**
 * Immutable record of a change to the Harbor plugin global configuration, kept as a bounded audit
 * trail on {@code HarborPluginGlobalConfiguration}.
 */
public final class ConfigurationChange implements Serializable {
    private static final long serialVersionUID = 1L;

    private final long timestamp;
    private final String actor;
    private final String changes;

    public ConfigurationChange(long timestamp, String actor, String changes) {
        this.timestamp = timestamp;
        this.actor = actor;
        this.changes = changes;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public String getActor() {
        return actor;
    }

    public String getChanges() {
        return changes;
    }

    /** Localized display string for the configuration page; not persisted. */
    public String getTimestampString() {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(timestamp));
    }
}
