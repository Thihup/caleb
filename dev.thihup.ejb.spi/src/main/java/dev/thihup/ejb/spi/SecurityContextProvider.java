package dev.thihup.ejb.spi;

import java.security.Principal;

/**
 * Service Provider Interface supplying caller identity and role checks for {@code EJBContext}
 * and security interceptors ({@code @RolesAllowed}, {@code @RunAs}).
 */
public interface SecurityContextProvider {

    int priority();

    Principal getCallerPrincipal();

    boolean isCallerInRole(String roleName);

    /**
     * Pushes a temporary {@code @RunAs} identity onto the current thread.
     * Callers must close the returned handle in a {@code try}-with-resources block.
     */
    AutoCloseable pushRunAs(String roleName);
}
