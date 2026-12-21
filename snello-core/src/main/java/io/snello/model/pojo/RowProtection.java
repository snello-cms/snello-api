package io.snello.model.pojo;

import io.quarkus.runtime.annotations.RegisterForReflection;
import io.snello.model.ApiAccessMode;

/**
 * Access settings of a readable resource: a metadata entity or a named SelectQuery.
 *
 * @param apiAccessMode access policy applied to the resource
 * @param usernameField column holding the owner username for personal resources
 * @param legacyProtected preserves the legacy SelectQuery rule when no owner column was configured
 */
@RegisterForReflection
public record RowProtection(ApiAccessMode apiAccessMode, String usernameField, boolean legacyProtected) {

    public RowProtection(ApiAccessMode apiAccessMode, String usernameField) {
        this(apiAccessMode, usernameField, false);
    }

    public RowProtection(boolean apiProtected, String usernameField) {
        this(apiProtected ? ApiAccessMode.PERSONAL : ApiAccessMode.PUBLIC, usernameField, apiProtected);
    }

    /** Row filtering is active only when the resource is personal and names its owner column. */
    public boolean rowLevelSecured() {
        return apiAccessMode == ApiAccessMode.PERSONAL && usernameField != null && !usernameField.isBlank();
    }
}
