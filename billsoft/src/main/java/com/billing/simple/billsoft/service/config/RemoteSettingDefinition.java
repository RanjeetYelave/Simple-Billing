package com.billing.simple.billsoft.service.config;

/**
 * Central setting-definition contract for Remote Application Configuration (config/app-config.json).
 * Mirrors SMT's RemoteSettingRegistry so validation bounds and defaults stay aligned.
 */
public final class RemoteSettingDefinition {

    public static final int SUPPORTED_SCHEMA_VERSION = 1;
    public static final String KEY_POLLING_INTERVAL_HOURS = "polling.intervalHours";
    public static final int POLLING_INTERVAL_MIN_HOURS = 1;
    public static final int POLLING_INTERVAL_MAX_HOURS = 720;
    public static final int POLLING_INTERVAL_DEFAULT_HOURS = 24;

    private final String key;
    private final String displayName;
    private final String description;
    private final String dataType;
    private final Object defaultValue;
    private final Integer minValue;
    private final Integer maxValue;
    private final String supportedAppVersion;
    private final boolean remotelyConfigurable;
    private final String consumerComponent;

    public RemoteSettingDefinition(
            String key,
            String displayName,
            String description,
            String dataType,
            Object defaultValue,
            Integer minValue,
            Integer maxValue,
            String supportedAppVersion,
            boolean remotelyConfigurable,
            String consumerComponent) {
        this.key = key;
        this.displayName = displayName;
        this.description = description;
        this.dataType = dataType;
        this.defaultValue = defaultValue;
        this.minValue = minValue;
        this.maxValue = maxValue;
        this.supportedAppVersion = supportedAppVersion;
        this.remotelyConfigurable = remotelyConfigurable;
        this.consumerComponent = consumerComponent;
    }

    public String getKey() { return key; }
    public String getDisplayName() { return displayName; }
    public String getDescription() { return description; }
    public String getDataType() { return dataType; }
    public Object getDefaultValue() { return defaultValue; }
    public Integer getMinValue() { return minValue; }
    public Integer getMaxValue() { return maxValue; }
    public String getSupportedAppVersion() { return supportedAppVersion; }
    public boolean isRemotelyConfigurable() { return remotelyConfigurable; }
    public String getConsumerComponent() { return consumerComponent; }

    public static RemoteSettingDefinition pollingIntervalDefinition() {
        return new RemoteSettingDefinition(
                KEY_POLLING_INTERVAL_HOURS,
                "Global RupeeCRM Polling Interval (Hours)",
                "Controls how frequently all compatible RupeeCRM installations automatically synchronize with the remote service.",
                "INTEGER",
                POLLING_INTERVAL_DEFAULT_HOURS,
                POLLING_INTERVAL_MIN_HOURS,
                POLLING_INTERVAL_MAX_HOURS,
                "1.0.473",
                true,
                "GitCheckSchedulerService"
        );
    }

    public static Integer validatePollingIntervalHours(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Boolean) return null;
        if (raw instanceof Double || raw instanceof Float) {
            double d = ((Number) raw).doubleValue();
            if (d != Math.floor(d) || Double.isInfinite(d) || Double.isNaN(d)) {
                return null;
            }
        }
        String text = String.valueOf(raw).trim();
        if (!text.matches("^-?\\d+$")) {
            return null;
        }
        try {
            long val = Long.parseLong(text);
            if (val < POLLING_INTERVAL_MIN_HOURS || val > POLLING_INTERVAL_MAX_HOURS) {
                return null;
            }
            return (int) val;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
