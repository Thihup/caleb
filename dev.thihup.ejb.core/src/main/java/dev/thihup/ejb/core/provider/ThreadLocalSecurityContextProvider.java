package dev.thihup.ejb.core.provider;

import dev.thihup.ejb.spi.SecurityContextProvider;

import java.security.Principal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

/**
 * Default {@link SecurityContextProvider} using ThreadLocal state for standalone/SE usage
 * and {@code @RunAs} identity propagation.
 */
public class ThreadLocalSecurityContextProvider implements SecurityContextProvider {

    public static final Principal ANONYMOUS = () -> "ANONYMOUS";

    private static final ThreadLocal<SecurityIdentity> CURRENT_IDENTITY = new ThreadLocal<>();
    private static final ThreadLocal<Deque<String>> RUN_AS_STACK = ThreadLocal.withInitial(ArrayDeque::new);

    public ThreadLocalSecurityContextProvider() {
    }

    public record SecurityIdentity(Principal principal, Set<String> roles) {
    }

    public static void setIdentity(Principal principal, Set<String> roles) {
        if (principal == null && (roles == null || roles.isEmpty())) {
            CURRENT_IDENTITY.remove();
        } else {
            CURRENT_IDENTITY.set(new SecurityIdentity(
                    principal != null ? principal : ANONYMOUS,
                    roles != null ? Set.copyOf(roles) : Set.of()
            ));
        }
    }

    public static void clearIdentity() {
        CURRENT_IDENTITY.remove();
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public Principal getCallerPrincipal() {
        Deque<String> runAs = RUN_AS_STACK.get();
        if (!runAs.isEmpty()) {
            String role = runAs.peek();
            return () -> role;
        }
        SecurityIdentity identity = CURRENT_IDENTITY.get();
        return identity != null ? identity.principal() : ANONYMOUS;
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
        SecurityIdentity identity = CURRENT_IDENTITY.get();
        return identity != null && identity.roles().contains(roleName);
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
