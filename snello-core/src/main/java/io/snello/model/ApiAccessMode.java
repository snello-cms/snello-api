package io.snello.model;

import java.util.Locale;

/** Access policy applied to rows exposed by the generic data API. */
public enum ApiAccessMode {
    PUBLIC("public"),
    PERSONAL("personal"),
    CREATE_ONLY("create_only"),
    ADMIN_ONLY("admin_only");

    private final String value;

    ApiAccessMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ApiAccessMode from(String value, boolean legacyProtected) {
        if (value == null || value.isBlank()) {
            return legacyProtected ? PERSONAL : PUBLIC;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        for (ApiAccessMode mode : values()) {
            if (mode.value.equals(normalized)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Invalid api_access mode: " + value);
    }
}
