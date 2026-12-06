package dev.thihup.caleb.spi;

import java.security.Principal;
import java.util.function.Supplier;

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

    /**
     * Captures the caller's security context on the calling thread and returns a {@link Supplier}
     * that installs that snapshot onto a worker thread (used by {@code @Asynchronous} invocations).
     * Closing the returned {@link AutoCloseable} restores the worker thread's prior state.
     */
    default Supplier<AutoCloseable> captureContext() {
        return () -> () -> {
        };
    }
}
