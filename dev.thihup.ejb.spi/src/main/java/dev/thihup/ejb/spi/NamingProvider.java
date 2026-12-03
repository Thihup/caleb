package dev.thihup.ejb.spi;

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
}
