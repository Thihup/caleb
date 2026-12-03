package dev.thihup.ejb.tck.arquillian;

import dev.thihup.ejb.spi.NamingProvider;
import dev.thihup.ejb.spi.NamingReference;

import javax.naming.Binding;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NameClassPair;
import javax.naming.NameNotFoundException;
import javax.naming.NameParser;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.OperationNotSupportedException;
import javax.naming.spi.InitialContextFactory;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * JNDI {@link InitialContextFactory} routing {@code InitialContext.lookup(...)} in TCK tests
 * to the active deployment's {@link NamingProvider}.
 */
public class JakartaBeansLiteInitialContextFactory implements InitialContextFactory {

    public JakartaBeansLiteInitialContextFactory() {
    }

    @Override
    public Context getInitialContext(Hashtable<?, ?> environment) {
        return new ActiveNamingContext("");
    }

    private static final class ActiveNamingContext implements Context {

        private final String prefix;

        private ActiveNamingContext(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Object lookup(Name name) throws NamingException {
            return lookup(Objects.requireNonNull(name, "Name must not be null").toString());
        }

        @Override
        public Object lookup(String name) throws NamingException {
            ActiveDeployment deployment = ActiveDeployment.get();
            if (deployment == null) {
                throw new NameNotFoundException("No active Jakarta Beans Lite TCK deployment for lookup: " + name);
            }
            String raw = name != null ? name.trim() : "";
            String fullName = resolveFullName(raw);
            if (isNamespacePrefix(fullName) || hasSubcontextEntries(deployment.namingProvider(), fullName)) {
                return new ActiveNamingContext(fullName);
            }
            NamingProvider provider = deployment.namingProvider();
            try {
                return provider.lookup(fullName);
            } catch (NamingException primaryEx) {
                if (fullName.startsWith("java:module/env/")) {
                    String compAlias = "java:comp/env/" + fullName.substring("java:module/env/".length());
                    try {
                        return provider.lookup(compAlias);
                    } catch (NamingException ignored) {
                        // Fall through to generic lookup fallbacks
                    }
                }
                if (!fullName.startsWith("java:")) {
                    String normalized = fullName.startsWith("/") ? fullName.substring(1) : fullName;
                    for (String candidate : new String[]{
                            "java:comp/env/" + normalized,
                            "java:comp/" + normalized,
                            "java:module/" + normalized,
                            "java:app/" + deployment.moduleName() + "/" + normalized,
                            "java:global/" + deployment.moduleName() + "/" + normalized
                    }) {
                        try {
                            return provider.lookup(candidate);
                        } catch (NamingException ignored) {
                            // Try next namespace candidate
                        }
                    }
                }
                throw primaryEx;
            }
        }

        private String resolveFullName(String name) {
            if (prefix.isEmpty() || name.startsWith("java:")) {
                return name;
            }
            String rel = name.startsWith("/") ? name.substring(1) : name;
            return rel.isEmpty() ? prefix : prefix + "/" + rel;
        }

        private static boolean isNamespacePrefix(String name) {
            return "java:comp".equals(name)
                    || "java:comp/env".equals(name)
                    || "java:module".equals(name)
                    || "java:module/env".equals(name)
                    || "java:app".equals(name)
                    || "java:app/env".equals(name)
                    || "java:global".equals(name)
                    || "java:global/env".equals(name);
        }

        @Override
        public void bind(Name name, Object obj) throws NamingException {
            bind(name.toString(), obj);
        }

        @Override
        public void bind(String name, Object obj) throws NamingException {
            ActiveDeployment deployment = ActiveDeployment.get();
            if (deployment != null) {
                deployment.namingProvider().bind(name, obj);
            }
        }

        @Override
        public void rebind(Name name, Object obj) throws NamingException {
            bind(name, obj);
        }

        @Override
        public void rebind(String name, Object obj) throws NamingException {
            bind(name, obj);
        }

        @Override
        public void unbind(Name name) throws NamingException {
            unbind(name.toString());
        }

        @Override
        public void unbind(String name) throws NamingException {
            ActiveDeployment deployment = ActiveDeployment.get();
            if (deployment != null) {
                deployment.namingProvider().unbind(name);
            }
        }

        @Override
        public void rename(Name oldName, Name newName) throws NamingException {
            throw new NamingException("rename is not supported");
        }

        @Override
        public void rename(String oldName, String newName) throws NamingException {
            throw new NamingException("rename is not supported");
        }

        @Override
        public NamingEnumeration<NameClassPair> list(Name name) throws NamingException {
            return list(Objects.requireNonNull(name, "Name must not be null").toString());
        }

        @Override
        public NamingEnumeration<NameClassPair> list(String name) throws NamingException {
            Map<String, Object> children = directChildren(name);
            List<NameClassPair> pairs = new ArrayList<>(children.size());
            for (Map.Entry<String, Object> entry : children.entrySet()) {
                Object val = resolveValue(entry.getValue());
                String className = val != null ? val.getClass().getName() : Object.class.getName();
                pairs.add(new NameClassPair(entry.getKey(), className));
            }
            return new SimpleNamingEnumeration<>(pairs);
        }

        @Override
        public NamingEnumeration<Binding> listBindings(Name name) throws NamingException {
            return listBindings(Objects.requireNonNull(name, "Name must not be null").toString());
        }

        @Override
        public NamingEnumeration<Binding> listBindings(String name) throws NamingException {
            Map<String, Object> children = directChildren(name);
            List<Binding> list = new ArrayList<>(children.size());
            for (Map.Entry<String, Object> entry : children.entrySet()) {
                Object val = resolveValue(entry.getValue());
                list.add(new Binding(entry.getKey(), val));
            }
            return new SimpleNamingEnumeration<>(list);
        }

        @Override
        public void destroySubcontext(Name name) throws NamingException {
            throw new OperationNotSupportedException("JNDI context is read-only");
        }

        @Override
        public void destroySubcontext(String name) throws NamingException {
            throw new OperationNotSupportedException("JNDI context is read-only");
        }

        @Override
        public Context createSubcontext(Name name) throws NamingException {
            throw new OperationNotSupportedException("JNDI context is read-only");
        }

        @Override
        public Context createSubcontext(String name) throws NamingException {
            throw new OperationNotSupportedException("JNDI context is read-only");
        }

        private Map<String, Object> directChildren(String name) throws NamingException {
            ActiveDeployment deployment = ActiveDeployment.get();
            if (deployment == null) {
                throw new NameNotFoundException("No active deployment");
            }
            String raw = name != null ? name.trim() : "";
            String fullName = resolveFullName(raw);
            NamingProvider provider = deployment.namingProvider();
            Map<String, Object> snapshot = provider.bindingsSnapshot();
            String basePrefix = fullName.isEmpty() ? "" : (fullName.endsWith("/") ? fullName : fullName + "/");
            Map<String, Object> children = collectChildren(snapshot, basePrefix);
            if (children.isEmpty()) {
                if (!fullName.startsWith("java:")) {
                    String rel = fullName.startsWith("/") ? fullName.substring(1) : fullName;
                    String envPrefix = rel.isEmpty() ? "java:comp/env/" : "java:comp/env/" + rel + "/";
                    children = collectChildren(snapshot, envPrefix);
                } else if ("java:comp/env".equals(fullName)) {
                    children = collectChildren(snapshot, "java:module/env/");
                } else if ("java:module/env".equals(fullName)) {
                    children = collectChildren(snapshot, "java:comp/env/");
                }
            }
            return children;
        }

        private static Map<String, Object> collectChildren(Map<String, Object> snapshot, String basePrefix) {
            Map<String, Object> children = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : snapshot.entrySet()) {
                String key = entry.getKey();
                if (!basePrefix.isEmpty() && !key.startsWith(basePrefix)) {
                    continue;
                }
                String remainder = basePrefix.isEmpty() ? key : key.substring(basePrefix.length());
                if (remainder.isEmpty()) {
                    continue;
                }
                int slash = remainder.indexOf('/');
                if (slash < 0) {
                    children.put(remainder, entry.getValue());
                } else {
                    String subName = remainder.substring(0, slash);
                    children.putIfAbsent(subName, new ActiveNamingContext(basePrefix + subName));
                }
            }
            return children;
        }

        private static Object resolveValue(Object raw) throws NamingException {
            if (raw instanceof NamingReference ref) {
                return ref.resolve();
            }
            return raw;
        }

        private static boolean hasSubcontextEntries(NamingProvider provider, String fullName) {
            if (fullName.isEmpty()) {
                return false;
            }
            String prefixSlash = fullName.endsWith("/") ? fullName : fullName + "/";
            for (String key : provider.bindingsSnapshot().keySet()) {
                if (key.startsWith(prefixSlash)) {
                    return true;
                }
            }
            return false;
        }

        private static final class SimpleNamingEnumeration<T> implements NamingEnumeration<T> {
            private final Iterator<T> iterator;

            private SimpleNamingEnumeration(List<T> items) {
                this.iterator = items.iterator();
            }

            @Override
            public T next() {
                if (!iterator.hasNext()) {
                    throw new NoSuchElementException();
                }
                return iterator.next();
            }

            @Override
            public boolean hasMore() {
                return iterator.hasNext();
            }

            @Override
            public void close() {
            }

            @Override
            public boolean hasMoreElements() {
                return iterator.hasNext();
            }

            @Override
            public T nextElement() {
                return next();
            }
        }

        @Override
        public Object lookupLink(Name name) throws NamingException {
            return lookup(name);
        }

        @Override
        public Object lookupLink(String name) throws NamingException {
            return lookup(name);
        }

        @Override
        public NameParser getNameParser(Name name) throws NamingException {
            throw new NamingException("getNameParser is not supported");
        }

        @Override
        public NameParser getNameParser(String name) throws NamingException {
            throw new NamingException("getNameParser is not supported");
        }

        @Override
        public Name composeName(Name name, Name prefix) throws NamingException {
            throw new NamingException("composeName is not supported");
        }

        @Override
        public String composeName(String name, String prefix) {
            return prefix == null || prefix.isEmpty() ? name : prefix + "/" + name;
        }

        @Override
        public Object addToEnvironment(String propName, Object propVal) {
            return null;
        }

        @Override
        public Object removeFromEnvironment(String propName) {
            return null;
        }

        @Override
        public Hashtable<?, ?> getEnvironment() {
            return new Hashtable<>();
        }

        @Override
        public void close() {
        }

        @Override
        public String getNameInNamespace() {
            return "";
        }
    }
}
