package dev.thihup.ejb.tck.arquillian;

import dev.thihup.ejb.spi.NamingProvider;

import javax.naming.Binding;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NameClassPair;
import javax.naming.NameNotFoundException;
import javax.naming.NameParser;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.spi.InitialContextFactory;
import java.util.Hashtable;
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
            if (isNamespacePrefix(fullName)) {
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
                    || "java:global".equals(name);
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
            throw new NamingException("list is not supported");
        }

        @Override
        public NamingEnumeration<NameClassPair> list(String name) throws NamingException {
            throw new NamingException("list is not supported");
        }

        @Override
        public NamingEnumeration<Binding> listBindings(Name name) throws NamingException {
            throw new NamingException("listBindings is not supported");
        }

        @Override
        public NamingEnumeration<Binding> listBindings(String name) throws NamingException {
            throw new NamingException("listBindings is not supported");
        }

        @Override
        public void destroySubcontext(Name name) {
        }

        @Override
        public void destroySubcontext(String name) {
        }

        @Override
        public Context createSubcontext(Name name) throws NamingException {
            throw new NamingException("createSubcontext is not supported");
        }

        @Override
        public Context createSubcontext(String name) throws NamingException {
            throw new NamingException("createSubcontext is not supported");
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
