package dev.thihup.ejb.servlet;

import dev.thihup.ejb.spi.SecurityContextProvider;
import jakarta.servlet.http.HttpServletRequest;

import java.security.Principal;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * {@link SecurityContextProvider} backed by the active {@link HttpServletRequest}
 * captured by {@link ServletEjbBridgeListener}, supporting {@code @RunAs} overrides.
 */
public class ServletSecurityContextProvider implements SecurityContextProvider {

    private static final Principal ANONYMOUS = () -> "ANONYMOUS";
    private static final ThreadLocal<Deque<String>> RUN_AS_STACK = ThreadLocal.withInitial(ArrayDeque::new);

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
        return ANONYMOUS;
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
}
