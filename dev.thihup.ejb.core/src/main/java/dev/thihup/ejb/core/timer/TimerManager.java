package dev.thihup.ejb.core.timer;

import dev.thihup.ejb.core.cdi.EjbRegistry;
import dev.thihup.ejb.core.descriptor.EjbJarDescriptor;
import dev.thihup.ejb.core.interceptor.EjbInterceptorChain;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import dev.thihup.ejb.spi.TimerStoreProvider;
import dev.thihup.ejb.spi.TransactionProvider;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.ejb.EJBException;
import jakarta.ejb.Schedule;
import jakarta.ejb.ScheduleExpression;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;

import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates lifecycle, transaction synchronization, scheduling, and invocation of EJB timers.
 */
public class TimerManager {

    private static final System.Logger LOGGER = System.getLogger(TimerManager.class.getName());

    private final TimerStoreProvider timerStoreProvider;
    private final TransactionProvider transactionProvider;
    private final BeanManager beanManager;
    private final EjbRegistry registry;
    private final EjbJarDescriptor xmlDescriptor;
    private final ConcurrentHashMap<String, EjbTimer> timers = new ConcurrentHashMap<>();

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        BeanManager beanManager,
                        EjbRegistry registry) {
        this(timerStoreProvider, transactionProvider, beanManager, registry, EjbJarDescriptor.EMPTY);
    }

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        BeanManager beanManager,
                        EjbRegistry registry,
                        EjbJarDescriptor xmlDescriptor) {
        this.timerStoreProvider = Objects.requireNonNull(timerStoreProvider, "TimerStoreProvider must not be null");
        this.transactionProvider = Objects.requireNonNull(transactionProvider, "TransactionProvider must not be null");
        this.beanManager = Objects.requireNonNull(beanManager, "BeanManager must not be null");
        this.registry = Objects.requireNonNull(registry, "EjbRegistry must not be null");
        this.xmlDescriptor = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
    }

    public Timer createSingleActionTimer(EjbBeanDescriptor descriptor, long durationMs, TimerConfig config) {
        if (durationMs < 0) {
            throw new IllegalArgumentException("Timer duration must not be negative: " + durationMs);
        }
        return createTimer(
                descriptor,
                requireTimeoutMethod(descriptor),
                validateNonPersistentConfig(config),
                Instant.now().plusMillis(durationMs),
                0L,
                null,
                null
        );
    }

    public Timer createSingleActionTimer(EjbBeanDescriptor descriptor, Instant expiration, TimerConfig config) {
        if (expiration == null) {
            throw new IllegalArgumentException("Expiration date must not be null");
        }
        return createTimer(
                descriptor,
                requireTimeoutMethod(descriptor),
                validateNonPersistentConfig(config),
                expiration,
                0L,
                null,
                null
        );
    }

    public Timer createIntervalTimer(EjbBeanDescriptor descriptor,
                                     long initialDurationMs,
                                     long intervalDurationMs,
                                     TimerConfig config) {
        if (initialDurationMs < 0) {
            throw new IllegalArgumentException("Initial timer duration must not be negative: " + initialDurationMs);
        }
        if (intervalDurationMs <= 0) {
            throw new IllegalArgumentException("Interval duration must be positive: " + intervalDurationMs);
        }
        return createTimer(
                descriptor,
                requireTimeoutMethod(descriptor),
                validateNonPersistentConfig(config),
                Instant.now().plusMillis(initialDurationMs),
                intervalDurationMs,
                null,
                null
        );
    }

    public Timer createIntervalTimer(EjbBeanDescriptor descriptor,
                                     Instant initialExpiration,
                                     long intervalDurationMs,
                                     TimerConfig config) {
        if (initialExpiration == null) {
            throw new IllegalArgumentException("Initial expiration date must not be null");
        }
        if (intervalDurationMs <= 0) {
            throw new IllegalArgumentException("Interval duration must be positive: " + intervalDurationMs);
        }
        return createTimer(
                descriptor,
                requireTimeoutMethod(descriptor),
                validateNonPersistentConfig(config),
                initialExpiration,
                intervalDurationMs,
                null,
                null
        );
    }

    public Timer createCalendarTimer(EjbBeanDescriptor descriptor,
                                     ScheduleExpression schedule,
                                     TimerConfig config) {
        return createCalendarTimer(descriptor, requireTimeoutMethod(descriptor), schedule, config);
    }

    private Timer createCalendarTimer(EjbBeanDescriptor descriptor,
                                      Method callbackMethod,
                                      ScheduleExpression schedule,
                                      TimerConfig config) {
        if (schedule == null) {
            throw new IllegalArgumentException("ScheduleExpression must not be null");
        }
        Serializable info = validateNonPersistentConfig(config);
        ScheduleExpressionEvaluator.CompiledSchedule compiled = ScheduleExpressionEvaluator.compile(schedule);
        Instant initialTimeout = compiled.nextTimeout(Instant.now()).orElse(null);
        return createTimer(
                descriptor,
                callbackMethod,
                info,
                initialTimeout,
                0L,
                schedule,
                compiled
        );
    }

    public void registerAutomaticTimers(Collection<EjbBeanDescriptor> descriptors) {
        for (EjbBeanDescriptor descriptor : descriptors) {
            EjbBeanDescriptor.TimerMetadata timerMetadata = descriptor.timerMetadata();
            if (timerMetadata == null || timerMetadata.scheduledMethods().isEmpty()) {
                continue;
            }
            for (EjbBeanDescriptor.ScheduledMethod scheduled : timerMetadata.scheduledMethods()) {
                Schedule ann = scheduled.schedule();
                if (ann.persistent() && !timerStoreProvider.supportsPersistentTimers()) {
                    throw new EJBException("Persistent @Schedule timer on "
                            + descriptor.beanClass().getName() + "." + scheduled.method().getName()
                            + " is not supported in Jakarta Enterprise Beans Lite; set persistent = false");
                }
                ScheduleExpression expr = toScheduleExpression(ann);
                TimerConfig config = new TimerConfig(ann.info().isEmpty() ? null : ann.info(), ann.persistent());
                createCalendarTimer(descriptor, scheduled.method(), expr, config);
            }
        }
    }

    public Collection<Timer> getTimersForBean(EjbBeanDescriptor descriptor) {
        Object txKey = currentTransactionKey();
        List<Timer> result = new ArrayList<>();
        for (EjbTimer timer : timers.values()) {
            if (timer.getDescriptor().beanClass().equals(descriptor.beanClass())
                    && timer.isVisibleToTransaction(txKey)) {
                result.add(timer);
            }
        }
        return List.copyOf(result);
    }

    public Collection<Timer> getAllTimers() {
        Object txKey = currentTransactionKey();
        List<Timer> result = new ArrayList<>();
        for (EjbTimer timer : timers.values()) {
            if (timer.isVisibleToTransaction(txKey)) {
                result.add(timer);
            }
        }
        return List.copyOf(result);
    }

    public void cancelAll() {
        for (EjbTimer timer : timers.values()) {
            timer.finalizeCancel();
        }
        timers.clear();
    }

    void requestCancel(EjbTimer timer) {
        TransactionSynchronizationRegistry tsr = transactionProvider.getTransactionSynchronizationRegistry();
        if (tsr != null && isTransactionActive(tsr)) {
            Object txKey = tsr.getTransactionKey();
            timer.markPendingCancel(txKey);
            tsr.registerInterposedSynchronization(new Synchronization() {
                @Override
                public void beforeCompletion() {
                    // No-op
                }

                @Override
                public void afterCompletion(int status) {
                    if (status == Status.STATUS_COMMITTED) {
                        timer.finalizeCancel();
                        timers.remove(timer.getId(), timer);
                    } else {
                        timer.abortPendingCancel(txKey);
                    }
                }
            });
            return;
        }
        timer.finalizeCancel();
        timers.remove(timer.getId(), timer);
    }

    Object currentTransactionKey() {
        TransactionSynchronizationRegistry tsr = transactionProvider.getTransactionSynchronizationRegistry();
        if (tsr == null || !isTransactionActive(tsr)) {
            return null;
        }
        return tsr.getTransactionKey();
    }

    private EjbTimer createTimer(EjbBeanDescriptor descriptor,
                                 Method callbackMethod,
                                 Serializable info,
                                 Instant initialTimeout,
                                 long intervalMillis,
                                 ScheduleExpression scheduleExpression,
                                 ScheduleExpressionEvaluator.CompiledSchedule compiledSchedule) {
        if (descriptor.type() == SessionBeanType.STATEFUL) {
            throw new IllegalStateException("@Stateful bean " + descriptor.ejbName() + " cannot use TimerService");
        }

        TransactionSynchronizationRegistry tsr = transactionProvider.getTransactionSynchronizationRegistry();
        boolean inTx = tsr != null && isTransactionActive(tsr);
        Object txKey = inTx ? tsr.getTransactionKey() : null;

        EjbTimer timer = new EjbTimer(
                this,
                descriptor,
                callbackMethod,
                info,
                initialTimeout,
                intervalMillis,
                scheduleExpression,
                compiledSchedule,
                txKey
        );
        timers.put(timer.getId(), timer);

        if (inTx) {
            tsr.registerInterposedSynchronization(new Synchronization() {
                @Override
                public void beforeCompletion() {
                    // No-op
                }

                @Override
                public void afterCompletion(int status) {
                    if (status == Status.STATUS_COMMITTED) {
                        timer.markCommittedCreation();
                        scheduleOrExpire(timer);
                    } else {
                        timer.finalizeCancel();
                        timers.remove(timer.getId(), timer);
                    }
                }
            });
        } else {
            scheduleOrExpire(timer);
        }

        return timer;
    }

    private void scheduleOrExpire(EjbTimer timer) {
        if (!timer.isActiveUnconditionally()) {
            timers.remove(timer.getId(), timer);
            return;
        }
        Instant next = timer.currentNextTimeout();
        if (next == null) {
            timer.markExpired();
            timers.remove(timer.getId(), timer);
            return;
        }
        long delayMs = Math.max(0L, next.toEpochMilli() - System.currentTimeMillis());
        ScheduledExecutorService scheduler = timerStoreProvider.getScheduler();
        ScheduledFuture<?> future = scheduler.schedule(() -> onFire(timer), delayMs, TimeUnit.MILLISECONDS);
        timer.setScheduledFuture(future);
    }

    private void onFire(EjbTimer timer) {
        if (!timer.isActiveUnconditionally()) {
            timers.remove(timer.getId(), timer);
            return;
        }

        try {
            invokeCallback(timer);
        } catch (Throwable t) {
            LOGGER.log(System.Logger.Level.ERROR,
                    "Unhandled exception during timeout callback for bean " + timer.getDescriptor().ejbName(), t);
        }

        if (!timer.isActiveUnconditionally()) {
            timers.remove(timer.getId(), timer);
            return;
        }

        if (timer.isIntervalTimer()) {
            Instant previous = timer.currentNextTimeout();
            Instant base = previous != null ? previous : Instant.now();
            Instant next = base.plusMillis(timer.getIntervalMillis());
            Instant now = Instant.now();
            if (next.isBefore(now)) {
                long missedIntervals = ((now.toEpochMilli() - base.toEpochMilli()) / timer.getIntervalMillis()) + 1L;
                next = base.plusMillis(missedIntervals * timer.getIntervalMillis());
            }
            timer.setNextTimeout(next);
            scheduleOrExpire(timer);
        } else if (timer.isCalendarTimer()) {
            Instant previous = timer.currentNextTimeout();
            Instant after = previous != null && previous.isAfter(Instant.now()) ? previous : Instant.now();
            Optional<Instant> next = timer.getCompiledSchedule().nextTimeout(after);
            if (next.isPresent()) {
                timer.setNextTimeout(next.get());
                scheduleOrExpire(timer);
            } else {
                timer.markExpired();
                timers.remove(timer.getId(), timer);
            }
        } else {
            timer.markExpired();
            timers.remove(timer.getId(), timer);
        }
    }

    private void invokeCallback(EjbTimer timer) throws Throwable {
        EjbBeanDescriptor descriptor = timer.getDescriptor();
        if (registry.findByClass(descriptor.beanClass()).isEmpty()) {
            return;
        }

        Set<Bean<?>> rccBeans = beanManager.getBeans(RequestContextController.class);
        Bean<?> rccBean = beanManager.resolve(rccBeans);
        CreationalContext<?> rccCtx = beanManager.createCreationalContext(rccBean);
        RequestContextController requestContext = (RequestContextController)
                beanManager.getReference(rccBean, RequestContextController.class, rccCtx);

        boolean activated = requestContext.activate();
        Bean<?> bean = null;
        CreationalContext<?> beanCtx = null;
        try {
            bean = beanManager.resolve(beanManager.getBeans(
                    descriptor.beanClass(), dev.thihup.ejb.core.cdi.EjbName.Literal.of(descriptor.ejbName())));
            beanCtx = beanManager.createCreationalContext(bean);
            Method method = timer.getCallbackMethod();
            Object instance = (java.lang.reflect.Modifier.isPrivate(method.getModifiers())
                    && beanManager.isNormalScope(bean.getScope()))
                    ? getContextualInstance(bean, beanCtx)
                    : beanManager.getReference(bean, descriptor.beanClass(), beanCtx);

            method.setAccessible(true);
            EjbInterceptorChain.invokeTimeoutWithAroundTimeout(
                    descriptor,
                    instance,
                    method,
                    timer,
                    xmlDescriptor,
                    beanManager,
                    ic -> {
                        if (method.getParameterCount() == 1) {
                            return method.invoke(instance, ic.getParameters()[0]);
                        }
                        return method.invoke(instance);
                    }
            );
        } catch (InvocationTargetException ex) {
            throw ex.getCause() != null ? ex.getCause() : ex;
        } finally {
            if (beanCtx != null && bean != null && !beanManager.isNormalScope(bean.getScope())) {
                beanCtx.release();
            }
            if (activated) {
                try {
                    requestContext.deactivate();
                } catch (RuntimeException ignored) {
                    // Request context already deactivated
                }
            }
            rccCtx.release();
        }
    }

    private Method requireTimeoutMethod(EjbBeanDescriptor descriptor) {
        EjbBeanDescriptor.TimerMetadata timerMetadata = descriptor.timerMetadata();
        if (timerMetadata == null || timerMetadata.timeoutMethod() == null) {
            throw new IllegalStateException("Bean " + descriptor.ejbName()
                    + " does not declare a @Timeout method or implement TimedObject");
        }
        return timerMetadata.timeoutMethod();
    }

    @SuppressWarnings("unchecked")
    private <T> T getContextualInstance(Bean<?> bean, CreationalContext<?> ctx) {
        return beanManager.getContext(bean.getScope()).get((Bean<T>) bean, (CreationalContext<T>) ctx);
    }

    private Serializable validateNonPersistentConfig(TimerConfig config) {
        boolean persistent = config == null || config.isPersistent();
        if (persistent && !timerStoreProvider.supportsPersistentTimers()) {
            throw new EJBException("Persistent timers are not supported in Jakarta Enterprise Beans Lite; "
                    + "set TimerConfig.setPersistent(false) or use new TimerConfig(info, false)");
        }
        return config != null ? config.getInfo() : null;
    }

    private static boolean isTransactionActive(TransactionSynchronizationRegistry tsr) {
        int status = tsr.getTransactionStatus();
        return status == Status.STATUS_ACTIVE || status == Status.STATUS_MARKED_ROLLBACK;
    }

    private static ScheduleExpression toScheduleExpression(Schedule schedule) {
        ScheduleExpression expr = new ScheduleExpression()
                .second(schedule.second())
                .minute(schedule.minute())
                .hour(schedule.hour())
                .dayOfMonth(schedule.dayOfMonth())
                .month(schedule.month())
                .dayOfWeek(schedule.dayOfWeek())
                .year(schedule.year());
        if (!schedule.timezone().isBlank()) {
            expr.timezone(schedule.timezone());
        }
        return expr;
    }
}
