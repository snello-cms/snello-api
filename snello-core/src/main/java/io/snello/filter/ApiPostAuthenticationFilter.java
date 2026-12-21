package io.snello.filter;

import io.quarkus.security.identity.SecurityIdentity;
import io.snello.api.service.AbstractServiceRs;
import io.snello.service.rs.ApiWriteServiceRs;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Set;

/** Keeps the existing authenticated-POST rule except for data writes, whose metadata policy is checked in ApiWriteServiceRs. */
@Provider
@Priority(Priorities.AUTHORIZATION - 1)
public class ApiPostAuthenticationFilter implements ContainerRequestFilter {

    private static final Set<String> API_WRITE_ROLES = Set.of(
            "Admin", "admin", "Manager", "manager", "User", "user");

    @ConfigProperty(name = "snello.security.api-posts.authenticated", defaultValue = "true")
    boolean requireAuthentication;

    @Context
    ResourceInfo resourceInfo;

    @Inject
    SecurityIdentity identity;

    @Override
    public void filter(ContainerRequestContext request) {
        if (!requireAuthentication || !"POST".equals(request.getMethod())
                || !request.getUriInfo().getPath().startsWith("api/")) {
            return;
        }
        String path = request.getUriInfo().getPath();
        if (path.equals("api/auth") || path.startsWith("api/auth/")) {
            if (identity == null || identity.isAnonymous()) {
                request.abortWith(Response.status(Response.Status.UNAUTHORIZED).build());
            } else if (!identity.hasRole("Admin") && !identity.hasRole("admin")) {
                request.abortWith(Response.status(Response.Status.FORBIDDEN).build());
            }
            return;
        }
        Class<?> resource = resourceInfo == null ? null : resourceInfo.getResourceClass();
        if (resource == null || ApiWriteServiceRs.class.isAssignableFrom(resource)) {
            return;
        }
        if (AbstractServiceRs.class.isAssignableFrom(resource)) {
            return; // configuration writes are checked by AdminConfigWriteFilter
        }
        if (identity == null || identity.isAnonymous()) {
            request.abortWith(Response.status(Response.Status.UNAUTHORIZED).build());
            return;
        }
        if (API_WRITE_ROLES.stream().noneMatch(identity::hasRole)) {
            request.abortWith(Response.status(Response.Status.FORBIDDEN).build());
        }
    }
}
