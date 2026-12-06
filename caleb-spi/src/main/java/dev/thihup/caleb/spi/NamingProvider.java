package dev.thihup.caleb.spi;

import javax.naming.NamingException;

/**
 * Service Provider Interface for JNDI-like bean and resource lookup ({@code java:global}, {@code java:app},
 * {@code java:module}, {@code java:comp/env}) backing {@code EJBContext#lookup(String)} and {@code @EJB}.
 */
public interface NamingProvider {

    int priority();

    void bind(String name, Object value) throws NamingException;

    Object lookup(String name) throws NamingException;

    void unbind(String name) throws NamingException;

    /**
     * Returns an unmodifiable snapshot of all bound JNDI entries, if supported by this provider.
     */
    default java.util.Map<String, Object> bindingsSnapshot() {
        return java.util.Map.of();
    }
}
