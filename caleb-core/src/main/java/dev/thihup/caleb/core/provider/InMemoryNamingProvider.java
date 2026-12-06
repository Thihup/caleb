package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.NamingReference;

import javax.naming.NameNotFoundException;
import javax.naming.NamingException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default in-memory {@link NamingProvider} backing {@code java:global}, {@code java:app},
 * {@code java:module}, and {@code java:comp/env} lookups when no container JNDI is present.
 */
public class InMemoryNamingProvider implements NamingProvider {

    private final Map<String, Object> bindings = new ConcurrentHashMap<>();

    public InMemoryNamingProvider() {
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public void bind(String name, Object value) throws NamingException {
        if (name == null || value == null) {
            throw new NamingException("Both JNDI name and value must be non-null");
        }
        bindings.put(normalize(name), value);
    }

    @Override
    public Object lookup(String name) throws NamingException {
        if (name == null) {
            throw new NamingException("JNDI name must be non-null");
        }
        String normalized = normalize(name);
        Object value = bindings.get(normalized);
        if (value == null) {
            value = bindings.get("java:comp/env/" + normalized);
        }
        if (value == null) {
            throw new NameNotFoundException("Name not bound: " + name);
        }
        if (value instanceof NamingReference reference) {
            return reference.resolve();
        }
        return value;
    }

    @Override
    public void unbind(String name) throws NamingException {
        if (name == null) {
            throw new NamingException("JNDI name must be non-null");
        }
        bindings.remove(normalize(name));
    }

    @Override
    public Map<String, Object> bindingsSnapshot() {
        return Map.copyOf(bindings);
    }

    private static String normalize(String name) {
        return name.trim();
    }
}
