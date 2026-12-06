package dev.thihup.caleb.core.stateful;

import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import jakarta.ejb.EJBException;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks lifecycle state, serialized access locks, timeout expiration, and passivation/activation
 * for {@code @Stateful} Session Bean instances using reference identity.
 */
public class StatefulInstanceManager {

    private final Map<IdentityWeakKey, StatefulInstanceState> states = new ConcurrentHashMap<>();
    private final ReferenceQueue<Object> refQueue = new ReferenceQueue<>();

    public StatefulInstanceManager() {
    }

    public StatefulInstanceState getOrCreateState(Object instance) {
        expungeStaleEntries();
        Object unwrapped = dev.thihup.caleb.core.context.EjbInvocationContext.unwrapProxyInstance(instance);
        IdentityWeakKey lookupKey = new IdentityWeakKey(unwrapped, null);
        StatefulInstanceState existing = states.get(lookupKey);
        if (existing != null) {
            return existing;
        }
        StatefulInstanceState created = new StatefulInstanceState(System.nanoTime());
        StatefulInstanceState race = states.putIfAbsent(new IdentityWeakKey(unwrapped, refQueue), created);
        return race != null ? race : created;
    }

    /**
     * Attempts to passivate an idle {@code @Stateful} instance by invoking {@code @PrePassivate}
     * callbacks when {@code passivationCapable = true} and no transaction is active on it.
     *
     * @return {@code true} if the instance transitioned to passivated state
     */
    public boolean passivate(Object instance, EjbBeanDescriptor descriptor) {
        if (instance == null || descriptor == null || descriptor.statefulMetadata() == null) {
            return false;
        }
        EjbBeanDescriptor.StatefulMetadata metadata = descriptor.statefulMetadata();
        if (!metadata.passivationCapable()) {
            return false;
        }
        StatefulInstanceState state = getOrCreateState(instance);
        state.lock().lock();
        try {
            if (state.isRemoved() || state.isPassivated() || state.getActiveTransactionKey() != null) {
                return false;
            }
            invokeLifecycleCallbacks(instance, metadata.prePassivateMethods());
            state.setPassivated(true);
            return true;
        } finally {
            state.lock().unlock();
        }
    }

    public void destroyInstance(Object instance,
                                StatefulInstanceState state,
                                EjbBeanDescriptor descriptor,
                                boolean invokePreDestroy) {
        state.markRemoved();
        if (invokePreDestroy && descriptor.statefulMetadata() != null && state.markPreDestroyInvoked()) {
            invokeLifecycleCallbacks(instance, descriptor.statefulMetadata().preDestroyMethods());
        }
    }

    public void invokeLifecycleCallbacks(Object target, List<Method> methods) {
        if (methods == null || methods.isEmpty()) {
            return;
        }
        for (Method method : methods) {
            invokeMethod(target, method);
        }
    }

    public Object invokeMethod(Object target, Method method, Object... args) {
        try {
            if (!method.canAccess(target)) {
                method.setAccessible(true);
            }
            return method.invoke(target, args);
        } catch (IllegalAccessException ex) {
            throw new EJBException("Failed to access method " + method.getName(), ex);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new EJBException("Exception invoking lifecycle method " + method.getName(),
                    cause instanceof Exception ? (Exception) cause : new RuntimeException(cause));
        }
    }

    private void expungeStaleEntries() {
        IdentityWeakKey stale;
        while ((stale = (IdentityWeakKey) refQueue.poll()) != null) {
            states.remove(stale);
        }
    }

    private static final class IdentityWeakKey extends WeakReference<Object> {
        private final int identityHash;

        private IdentityWeakKey(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.identityHash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof IdentityWeakKey other)) {
                return false;
            }
            Object a = this.get();
            Object b = other.get();
            return a != null && a == b;
        }
    }
}
