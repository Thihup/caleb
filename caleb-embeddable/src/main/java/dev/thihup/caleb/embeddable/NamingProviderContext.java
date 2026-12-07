package dev.thihup.caleb.embeddable;

import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.NamingReference;

import javax.naming.Binding;
import javax.naming.CompositeName;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NameClassPair;
import javax.naming.NameNotFoundException;
import javax.naming.NameParser;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.OperationNotSupportedException;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * {@link Context} view backed by a {@link NamingProvider} for {@link CalebEjbContainer#getContext()}.
 */
final class NamingProviderContext implements Context {

    private static final NameParser SIMPLE_NAME_PARSER = CompositeName::new;

    private final NamingProvider namingProvider;
    private final String appName;
    private final String moduleName;
    private final String prefix;
    private final Hashtable<Object, Object> environment = new Hashtable<>();

    NamingProviderContext(NamingProvider namingProvider, String appName, String moduleName) {
        this(namingProvider, appName, moduleName, "");
    }

    private NamingProviderContext(NamingProvider namingProvider,
                                  String appName,
                                  String moduleName,
                                  String prefix) {
        this.namingProvider = Objects.requireNonNull(namingProvider, "namingProvider");
        this.appName = appName;
        this.moduleName = moduleName != null ? moduleName : "default";
        this.prefix = prefix != null ? prefix : "";
    }

    @Override
    public Object lookup(Name name) throws NamingException {
        return lookup(Objects.requireNonNull(name, "Name must not be null").toString());
    }

    @Override
    public Object lookup(String name) throws NamingException {
        if (name == null) {
            throw new NamingException("JNDI name must not be null");
        }
        String raw = name.trim();
        String fullName = resolveFullName(raw);
        if (fullName.isEmpty()) {
            return new NamingProviderContext(namingProvider, appName, moduleName, "");
        }
        if (isNamespacePrefix(fullName) || hasSubcontextEntries(fullName)) {
            return new NamingProviderContext(namingProvider, appName, moduleName, fullName);
        }
        try {
            return namingProvider.lookup(fullName);
        } catch (NamingException primaryEx) {
            Object alias = tryAppNameAlias(fullName);
            if (alias != null) {
                return alias;
            }
            if (!fullName.startsWith("java:")) {
                String normalized = fullName.startsWith("/") ? fullName.substring(1) : fullName;
                for (String candidate : new String[]{
                        "java:global/" + moduleName + "/" + normalized,
                        "java:app/" + moduleName + "/" + normalized,
                        "java:module/" + normalized,
                        "java:comp/env/" + normalized,
                        "java:comp/" + normalized
                }) {
                    try {
                        return namingProvider.lookup(candidate);
                    } catch (NamingException ignored) {
                        // Try next namespace candidate
                    }
                }
            }
            throw primaryEx;
        }
    }

    private Object tryAppNameAlias(String fullName) {
        if (appName != null && !appName.isEmpty()) {
            String appPrefix = "java:global/" + appName + "/" + moduleName + "/";
            if (fullName.startsWith(appPrefix)) {
                String candidate = "java:global/" + moduleName + "/" + fullName.substring(appPrefix.length());
                try {
                    return namingProvider.lookup(candidate);
                } catch (NamingException ignored) {
                    // Fall through
                }
            }
            String appOnlyPrefix = "java:global/" + appName + "/";
            if (fullName.startsWith(appOnlyPrefix)) {
                String candidate = "java:global/" + moduleName + "/" + fullName.substring(appOnlyPrefix.length());
                try {
                    return namingProvider.lookup(candidate);
                } catch (NamingException ignored) {
                    // Fall through
                }
            }
        }
        return null;
    }

    private String resolveFullName(String name) {
        if (prefix.isEmpty() || name.startsWith("java:")) {
            return name;
        }
        String rel = name.startsWith("/") ? name.substring(1) : name;
        return rel.isEmpty() ? prefix : prefix + "/" + rel;
    }

    private static boolean isNamespacePrefix(String name) {
        return "java:global".equals(name)
                || "java:app".equals(name)
                || "java:module".equals(name)
                || "java:comp".equals(name)
                || "java:comp/env".equals(name);
    }

    private boolean hasSubcontextEntries(String fullName) {
        Map<String, Object> snapshot = namingProvider.bindingsSnapshot();
        if (snapshot.containsKey(fullName)) {
            return false;
        }
        String subPrefix = fullName + "/";
        for (String key : snapshot.keySet()) {
            if (key.startsWith(subPrefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void bind(Name name, Object obj) throws NamingException {
        bind(Objects.requireNonNull(name, "Name must not be null").toString(), obj);
    }

    @Override
    public void bind(String name, Object obj) throws NamingException {
        String fullName = resolveFullName(Objects.requireNonNull(name, "Name must not be null").trim());
        namingProvider.bind(fullName, obj);
    }

    @Override
    public void rebind(Name name, Object obj) throws NamingException {
        rebind(Objects.requireNonNull(name, "Name must not be null").toString(), obj);
    }

    @Override
    public void rebind(String name, Object obj) throws NamingException {
        bind(name, obj);
    }

    @Override
    public void unbind(Name name) throws NamingException {
        unbind(Objects.requireNonNull(name, "Name must not be null").toString());
    }

    @Override
    public void unbind(String name) throws NamingException {
        String fullName = resolveFullName(Objects.requireNonNull(name, "Name must not be null").trim());
        namingProvider.unbind(fullName);
    }

    @Override
    public void rename(Name oldName, Name newName) throws NamingException {
        rename(oldName.toString(), newName.toString());
    }

    @Override
    public void rename(String oldName, String newName) throws NamingException {
        Object value = lookup(oldName);
        bind(newName, value);
        unbind(oldName);
    }

    @Override
    public NamingEnumeration<NameClassPair> list(Name name) throws NamingException {
        return list(Objects.requireNonNull(name, "Name must not be null").toString());
    }

    @Override
    public NamingEnumeration<NameClassPair> list(String name) throws NamingException {
        Map<String, Object> children = collectDirectChildren(resolveFullName(name != null ? name.trim() : ""));
        List<NameClassPair> pairs = new ArrayList<>();
        for (Map.Entry<String, Object> entry : children.entrySet()) {
            Object value = entry.getValue();
            String className = value != null ? value.getClass().getName() : Object.class.getName();
            pairs.add(new NameClassPair(entry.getKey(), className));
        }
        return new ListNamingEnumeration<>(pairs);
    }

    @Override
    public NamingEnumeration<Binding> listBindings(Name name) throws NamingException {
        return listBindings(Objects.requireNonNull(name, "Name must not be null").toString());
    }

    @Override
    public NamingEnumeration<Binding> listBindings(String name) throws NamingException {
        Map<String, Object> children = collectDirectChildren(resolveFullName(name != null ? name.trim() : ""));
        List<Binding> bindings = new ArrayList<>();
        for (Map.Entry<String, Object> entry : children.entrySet()) {
            bindings.add(new Binding(entry.getKey(), entry.getValue()));
        }
        return new ListNamingEnumeration<>(bindings);
    }

    private Map<String, Object> collectDirectChildren(String targetPrefix) throws NamingException {
        String subPrefix = targetPrefix.isEmpty() ? "" : targetPrefix + "/";
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : namingProvider.bindingsSnapshot().entrySet()) {
            String key = entry.getKey();
            if (!subPrefix.isEmpty() && !key.startsWith(subPrefix)) {
                continue;
            }
            String remainder = subPrefix.isEmpty() ? key : key.substring(subPrefix.length());
            int slash = remainder.indexOf('/');
            if (slash < 0) {
                Object val = entry.getValue();
                if (val instanceof NamingReference ref) {
                    val = ref.resolve();
                }
                result.put(remainder, val);
            } else {
                String childContextName = remainder.substring(0, slash);
                result.putIfAbsent(childContextName, new NamingProviderContext(
                        namingProvider,
                        appName,
                        moduleName,
                        subPrefix.isEmpty() ? childContextName : targetPrefix + "/" + childContextName));
            }
        }
        if (result.isEmpty() && !targetPrefix.isEmpty() && !isNamespacePrefix(targetPrefix)) {
            throw new NameNotFoundException("Context not found: " + targetPrefix);
        }
        return result;
    }

    @Override
    public void destroySubcontext(Name name) throws NamingException {
        throw new OperationNotSupportedException("destroySubcontext is not supported");
    }

    @Override
    public void destroySubcontext(String name) throws NamingException {
        throw new OperationNotSupportedException("destroySubcontext is not supported");
    }

    @Override
    public Context createSubcontext(Name name) throws NamingException {
        throw new OperationNotSupportedException("createSubcontext is not supported");
    }

    @Override
    public Context createSubcontext(String name) throws NamingException {
        throw new OperationNotSupportedException("createSubcontext is not supported");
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
    public NameParser getNameParser(Name name) {
        return SIMPLE_NAME_PARSER;
    }

    @Override
    public NameParser getNameParser(String name) {
        return SIMPLE_NAME_PARSER;
    }

    @Override
    public Name composeName(Name name, Name prefix) throws NamingException {
        Name composed = (Name) prefix.clone();
        return composed.addAll(name);
    }

    @Override
    public String composeName(String name, String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return name;
        }
        if (name == null || name.isEmpty()) {
            return prefix;
        }
        return prefix + "/" + name;
    }

    @Override
    public Object addToEnvironment(String propName, Object propVal) {
        return environment.put(propName, propVal);
    }

    @Override
    public Object removeFromEnvironment(String propName) {
        return environment.remove(propName);
    }

    @Override
    public Hashtable<?, ?> getEnvironment() {
        return new Hashtable<>(environment);
    }

    @Override
    public void close() {
        // Closing a Context view does not close the owning EJBContainer
    }

    @Override
    public String getNameInNamespace() {
        return prefix;
    }

    private static final class ListNamingEnumeration<T> implements NamingEnumeration<T> {
        private final Iterator<T> iterator;

        private ListNamingEnumeration(List<T> items) {
            this.iterator = items.iterator();
        }

        @Override
        public T next() {
            return nextElement();
        }

        @Override
        public boolean hasMore() {
            return hasMoreElements();
        }

        @Override
        public void close() {
            // No-op
        }

        @Override
        public boolean hasMoreElements() {
            return iterator.hasNext();
        }

        @Override
        public T nextElement() {
            if (!iterator.hasNext()) {
                throw new NoSuchElementException();
            }
            return iterator.next();
        }
    }
}
