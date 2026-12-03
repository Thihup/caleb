package dev.thihup.ejb.core.cdi;

import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.SessionBeanType;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Runtime registry storing all discovered Enterprise Bean descriptors and singleton read/write locks.
 */
public class EjbRegistry {

    private final Map<Class<?>, EjbBeanDescriptor> byClass = new ConcurrentHashMap<>();
    private final Map<String, EjbBeanDescriptor> byName = new ConcurrentHashMap<>();
    private final Map<Class<?>, ReentrantReadWriteLock> singletonLocks = new ConcurrentHashMap<>();

    public EjbRegistry() {
    }

    public void register(EjbBeanDescriptor descriptor) {
        EjbBeanDescriptor previous = byName.putIfAbsent(descriptor.ejbName(), descriptor);
        if (previous != null && !previous.beanClass().equals(descriptor.beanClass())) {
            throw new IllegalStateException("Duplicate EJB name '" + descriptor.ejbName() + "' for "
                    + previous.beanClass().getName() + " and " + descriptor.beanClass().getName());
        }
        byClass.put(descriptor.beanClass(), descriptor);
        if (descriptor.type() == SessionBeanType.SINGLETON) {
            singletonLocks.putIfAbsent(descriptor.beanClass(), new ReentrantReadWriteLock());
        }
    }

    public Optional<EjbBeanDescriptor> findByClass(Class<?> beanClass) {
        return Optional.ofNullable(byClass.get(beanClass));
    }

    public Optional<EjbBeanDescriptor> findByName(String ejbName) {
        return Optional.ofNullable(byName.get(ejbName));
    }

    public Collection<EjbBeanDescriptor> allDescriptors() {
        return Collections.unmodifiableCollection(byClass.values());
    }

    public ReentrantReadWriteLock getSingletonLock(Class<?> beanClass) {
        return singletonLocks.get(beanClass);
    }
}
