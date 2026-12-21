package io.jenkins.plugins.harbor.domain;

/**
 * Harbor scan status independent of the wire model.
 */
public enum ScanStatus {
    NOT_SCANNED("Not Scanned"),
    PENDING("Pending"),
    RUNNING("Running"),
    ERROR("Error"),
    STOPPED("Stopped"),
    SUCCESS("Success"),
    SCHEDULED("Scheduled"),
    UNKNOWN("Unknown");

    private final String displayValue;

    ScanStatus(String displayValue) {
        this.displayValue = displayValue;
    }

    public String getDisplayValue() {
        return displayValue;
    }

    public static ScanStatus fromDisplayValue(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        for (ScanStatus status : values()) {
            if (status.displayValue.equalsIgnoreCase(value) || status.name().equalsIgnoreCase(value)) {
                return status;
            }
        }
        return UNKNOWN;
    }

    public boolean isPending() {
        return this == PENDING || this == RUNNING || this == SCHEDULED;
    }

    public boolean isFailure() {
        return this == ERROR || this == STOPPED || this == NOT_SCANNED || this == UNKNOWN;
    }
}
