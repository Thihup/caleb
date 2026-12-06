package dev.thihup.caleb.spi;

import javax.naming.NamingException;

/**
 * Dynamic factory binding registered with {@link NamingProvider} for JNDI names whose resolved
 * object must be created or looked up per invocation (e.g., {@code @Stateful} session beans).
 */
@FunctionalInterface
public interface NamingReference {

    Object resolve() throws NamingException;
}
