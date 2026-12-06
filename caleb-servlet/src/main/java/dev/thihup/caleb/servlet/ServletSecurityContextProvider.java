package dev.thihup.caleb.servlet;

import dev.thihup.caleb.spi.SecurityContextProvider;
import jakarta.servlet.http.HttpServletRequest;

import java.security.Principal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;

/**
 * {@link SecurityContextProvider} backed by the active {@link HttpServletRequest}
 * captured by {@link ServletEjbBridgeListener}, supporting {@code @RunAs} overrides.
 */
public class ServletSecurityContextProvider implements SecurityContextProvider {

    private static final Principal ANONYMOUS = () -> "ANONYMOUS";
    private static final ThreadLocal<Deque<String>> RUN_AS_STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Principal> ASYNC_PRINCIPAL = new ThreadLocal<>();

    public ServletSecurityContextProvider() {
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public Principal getCallerPrincipal() {
        Deque<String> runAs = RUN_AS_STACK.get();
        if (!runAs.isEmpty()) {
            String role = runAs.peek();
            return () -> role;
        }
        HttpServletRequest request = ServletEjbBridgeListener.currentRequest();
        if (request != null && request.getUserPrincipal() != null) {
            return request.getUserPrincipal();
        }
        Principal asyncPrincipal = ASYNC_PRINCIPAL.get();
        return asyncPrincipal != null ? asyncPrincipal : ANONYMOUS;
    }

    @Override
    public boolean isCallerInRole(String roleName) {
        if (roleName == null) {
            return false;
        }
        Deque<String> runAs = RUN_AS_STACK.get();
        if (!runAs.isEmpty()) {
            return roleName.equals(runAs.peek());
        }
        HttpServletRequest request = ServletEjbBridgeListener.currentRequest();
        return request != null && request.isUserInRole(roleName);
    }

    @Override
    public AutoCloseable pushRunAs(String roleName) {
        Deque<String> stack = RUN_AS_STACK.get();
        stack.push(roleName);
        return () -> {
            stack.pop();
            if (stack.isEmpty()) {
                RUN_AS_STACK.remove();
            }
        };
    }

    @Override
    public Supplier<AutoCloseable> captureContext() {
        HttpServletRequest request = ServletEjbBridgeListener.currentRequest();
        Principal principal = request != null ? request.getUserPrincipal() : ASYNC_PRINCIPAL.get();
        Deque<String> currentRunAs = RUN_AS_STACK.get();
        Deque<String> runAsSnapshot = currentRunAs.isEmpty() ? null : new ArrayDeque<>(currentRunAs);
        if (currentRunAs.isEmpty()) {
            RUN_AS_STACK.remove();
        }
        return () -> {
            Principal prevPrincipal = ASYNC_PRINCIPAL.get();
            Deque<String> prevRunAs = RUN_AS_STACK.get();
            Deque<String> prevRunAsCopy = prevRunAs.isEmpty() ? null : new ArrayDeque<>(prevRunAs);

            if (principal != null) {
                ASYNC_PRINCIPAL.set(principal);
            } else {
                ASYNC_PRINCIPAL.remove();
            }
            if (runAsSnapshot != null) {
                RUN_AS_STACK.set(new ArrayDeque<>(runAsSnapshot));
            } else {
                RUN_AS_STACK.remove();
            }

            return () -> {
                if (prevPrincipal != null) {
                    ASYNC_PRINCIPAL.set(prevPrincipal);
                } else {
                    ASYNC_PRINCIPAL.remove();
                }
                if (prevRunAsCopy != null) {
                    RUN_AS_STACK.set(prevRunAsCopy);
                } else {
                    RUN_AS_STACK.remove();
                }
            };
        };
    }
}
