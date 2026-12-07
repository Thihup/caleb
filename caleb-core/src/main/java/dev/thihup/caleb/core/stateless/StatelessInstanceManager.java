package dev.thihup.caleb.core.stateless;

import dev.thihup.caleb.core.cdi.EjbName;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.spi.StatelessPoolProvider;
import dev.thihup.caleb.spi.StatelessPoolProvider.PooledInstance;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates {@code @Stateless} session bean instance pooling, primary-instance seeding,
 * pooled dispatch reentrancy tracking, and system-exception discard without {@code @PreDestroy}
 * (Jakarta Enterprise Beans 4.0 §4.7 &amp; §14.3.1).
 */
public class StatelessInstanceManager {

    private static final Set<Object> SKIP_PRE_DESTROY =
            Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    private static final ThreadLocal<Object> CURRENT_DISPATCH_TARGET = new ThreadLocal<>();
    private static final ThreadLocal<Deque<AtomicBoolean>> SYSTEM_EXCEPTION_STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    private final StatelessPoolProvider poolProvider;
    private final Set<String> seededPrimaries = ConcurrentHashMap.newKeySet();

    protected StatelessInstanceManager() {
        this.poolProvider = null;
    }

    public StatelessInstanceManager(StatelessPoolProvider poolProvider) {
        this.poolProvider = poolProvider;
    }

    /**
     * Marks an instance so {@code EjbInjectionTarget.preDestroy()} skips invoking {@code @PreDestroy}
     * callbacks when the container later destroys or discards it (Spec §14.3.1).
     */
    public static void markSkipPreDestroy(Object instance) {
        if (instance == null) {
            return;
        }
        SKIP_PRE_DESTROY.add(instance);
        Object unwrapped = EjbInvocationContext.unwrapProxyInstance(instance);
        if (unwrapped != null && unwrapped != instance) {
            SKIP_PRE_DESTROY.add(unwrapped);
        }
    }

    /**
     * Checks and consumes the skip-{@code @PreDestroy} flag for an instance.
     */
    public static boolean consumeSkipPreDestroy(Object instance) {
        if (instance == null) {
            return false;
        }
        boolean removed = SKIP_PRE_DESTROY.remove(instance);
        Object unwrapped = EjbInvocationContext.unwrapProxyInstance(instance);
        if (unwrapped != null && unwrapped != instance) {
            removed |= SKIP_PRE_DESTROY.remove(unwrapped);
        }
        return removed;
    }

    /**
     * Marks the active {@code @Stateless} invocation on the current thread as having failed with
     * a system exception so the pool discards the instance without calling {@code @PreDestroy}.
     */
    public static void markCurrentInvocationSystemException() {
        Deque<AtomicBoolean> stack = SYSTEM_EXCEPTION_STACK.get();
        AtomicBoolean top = stack.peek();
        if (top != null) {
            top.set(true);
        } else {
            SYSTEM_EXCEPTION_STACK.remove();
        }
    }

    public static AtomicBoolean pushSystemExceptionMarker() {
        AtomicBoolean marker = new AtomicBoolean(false);
        SYSTEM_EXCEPTION_STACK.get().push(marker);
        return marker;
    }

    public static void popSystemExceptionMarker() {
        Deque<AtomicBoolean> stack = SYSTEM_EXCEPTION_STACK.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            SYSTEM_EXCEPTION_STACK.remove();
        }
    }

    public static boolean isPooledDispatchTarget(Object target) {
        Object expected = CURRENT_DISPATCH_TARGET.get();
        if (expected == null || target == null) {
            return false;
        }
        Object unwrappedExpected = EjbInvocationContext.unwrapProxyInstance(expected);
        Object unwrappedTarget = EjbInvocationContext.unwrapProxyInstance(target);
        return expected == target || unwrappedExpected == unwrappedTarget;
    }

    public static boolean consumePooledDispatchTarget(Object target) {
        if (isPooledDispatchTarget(target)) {
            CURRENT_DISPATCH_TARGET.remove();
            return true;
        }
        return false;
    }

    public static Object setPooledDispatchTarget(Object target) {
        Object previous = CURRENT_DISPATCH_TARGET.get();
        if (target == null) {
            CURRENT_DISPATCH_TARGET.remove();
        } else {
            CURRENT_DISPATCH_TARGET.set(target);
        }
        return previous;
    }

    public static void restorePooledDispatchTarget(Object previous) {
        if (previous == null) {
            CURRENT_DISPATCH_TARGET.remove();
        } else {
            CURRENT_DISPATCH_TARGET.set(previous);
        }
    }

    /**
     * Borrows a {@code @Stateless} instance for {@code descriptor}. The first borrow for a bean
     * seeds the pool with {@code primaryCandidate} (the CDI-created instance) when non-null,
     * avoiding a duplicate {@code @PostConstruct} in single-threaded execution.
     */
    public PooledInstance<Object> borrow(EjbBeanDescriptor descriptor,
                                         Object primaryCandidate,
                                         BeanManager beanManager) {
        String ejbName = descriptor.ejbName();
        return poolProvider.borrow(ejbName, () -> {
            if (primaryCandidate != null && seededPrimaries.add(ejbName)) {
                return new PooledInstance<>(
                        primaryCandidate,
                        () -> {
                            // CDI manages @PreDestroy of the primary @ApplicationScoped instance on shutdown
                        },
                        () -> markSkipPreDestroy(primaryCandidate)
                );
            }
            return createNewPooledInstance(descriptor, beanManager);
        });
    }

    public void release(EjbBeanDescriptor descriptor, PooledInstance<?> instance) {
        poolProvider.release(descriptor.ejbName(), instance);
    }

    public void discard(EjbBeanDescriptor descriptor, PooledInstance<?> instance) {
        poolProvider.discard(descriptor.ejbName(), instance);
    }

    @SuppressWarnings("unchecked")
    private static PooledInstance<Object> createNewPooledInstance(EjbBeanDescriptor descriptor,
                                                                  BeanManager beanManager) {
        Set<Bean<?>> beans = beanManager.getBeans(descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName()));
        if (beans.isEmpty()) {
            beans = beanManager.getBeans(descriptor.beanClass(), Default.Literal.INSTANCE);
        }
        Bean<Object> bean = (Bean<Object>) beanManager.resolve(beans);
        if (bean == null) {
            throw new IllegalStateException("No CDI bean found for @Stateless EJB " + descriptor.ejbName());
        }
        CreationalContext<Object> cc = beanManager.createCreationalContext(bean);
        Object instance = bean.create(cc);
        return new PooledInstance<>(
                instance,
                () -> bean.destroy(instance, cc),
                () -> {
                    markSkipPreDestroy(instance);
                    bean.destroy(instance, cc);
                }
        );
    }
}
