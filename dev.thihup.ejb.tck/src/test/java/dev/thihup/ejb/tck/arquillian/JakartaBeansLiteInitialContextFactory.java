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
        return new ActiveNamingContext();
    }

    private static final class ActiveNamingContext implements Context {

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
            NamingProvider provider = deployment.namingProvider();
            try {
                return provider.lookup(name);
            } catch (NamingException primaryEx) {
                if (name != null && !name.startsWith("java:")) {
                    String normalized = name.startsWith("/") ? name.substring(1) : name;
                    for (String candidate : new String[]{
                            "java:comp/env/" + normalized,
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
