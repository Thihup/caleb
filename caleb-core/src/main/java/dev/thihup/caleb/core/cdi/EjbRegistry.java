package dev.thihup.caleb.core.cdi;

import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Runtime registry storing all discovered Enterprise Bean descriptors and singleton read/write locks.
 */
public class EjbRegistry {

    private final Map<Class<?>, EjbBeanDescriptor> byClass = new ConcurrentHashMap<>();
    private final Map<String, EjbBeanDescriptor> byName = new ConcurrentHashMap<>();
    private final Map<Class<?>, ReentrantReadWriteLock> singletonLocks = new ConcurrentHashMap<>();
    private final Map<Object, EjbBeanDescriptor> instanceDescriptors =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private final List<EjbBeanDescriptor> initializedSingletons = new CopyOnWriteArrayList<>();
    private volatile EjbJarDescriptor xmlDescriptor = EjbJarDescriptor.EMPTY;

    public EjbRegistry() {
    }

    public void setXmlDescriptor(EjbJarDescriptor xmlDescriptor) {
        this.xmlDescriptor = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
    }

    public EjbJarDescriptor xmlDescriptor() {
        return xmlDescriptor;
    }

    public void register(EjbBeanDescriptor descriptor) {
        EjbBeanDescriptor previous = byName.putIfAbsent(descriptor.ejbName(), descriptor);
        if (previous != null && !previous.beanClass().equals(descriptor.beanClass())) {
            throw new IllegalStateException("Duplicate EJB name '" + descriptor.ejbName() + "' for "
                    + previous.beanClass().getName() + " and " + descriptor.beanClass().getName());
        }
        byClass.putIfAbsent(descriptor.beanClass(), descriptor);
        if (descriptor.type() == SessionBeanType.SINGLETON) {
            singletonLocks.putIfAbsent(descriptor.beanClass(), new ReentrantReadWriteLock());
        }
    }

    public Optional<EjbBeanDescriptor> findByClass(Class<?> beanClass) {
        return Optional.ofNullable(byClass.get(beanClass));
    }

    public void bindInstanceDescriptor(Object instance, EjbBeanDescriptor descriptor) {
        if (instance != null && descriptor != null) {
            instanceDescriptors.put(instance, descriptor);
        }
    }

    public Optional<EjbBeanDescriptor> findForInstance(Object instance, Class<?> beanClass) {
        if (instance != null) {
            EjbBeanDescriptor bound = instanceDescriptors.get(instance);
            if (bound != null) {
                return Optional.of(bound);
            }
        }
        return findByClass(beanClass);
    }

    public Optional<EjbBeanDescriptor> findByName(String ejbName) {
        return Optional.ofNullable(byName.get(ejbName));
    }

    public Collection<EjbBeanDescriptor> allDescriptors() {
        return Collections.unmodifiableCollection(byName.values());
    }

    public ReentrantReadWriteLock getSingletonLock(Class<?> beanClass) {
        return singletonLocks.get(beanClass);
    }

    public void recordSingletonInitialized(EjbBeanDescriptor descriptor) {
        if (descriptor != null && descriptor.type() == SessionBeanType.SINGLETON) {
            synchronized (initializedSingletons) {
                if (!initializedSingletons.contains(descriptor)) {
                    initializedSingletons.add(descriptor);
                }
            }
        }
    }

    public List<EjbBeanDescriptor> initializedSingletons() {
        return new ArrayList<>(initializedSingletons);
    }
}
