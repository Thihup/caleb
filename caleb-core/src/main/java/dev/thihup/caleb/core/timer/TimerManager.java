package dev.thihup.caleb.core.timer;

import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.interceptor.EjbInterceptorChain;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.stateless.StatelessInstanceManager;
import dev.thihup.caleb.spi.SecurityContextProvider;
import dev.thihup.caleb.spi.StatelessPoolProvider.PooledInstance;
import dev.thihup.caleb.spi.TimerStoreProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.EJBException;
import jakarta.ejb.LockType;
import jakarta.ejb.Schedule;
import jakarta.ejb.ScheduleExpression;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.SystemException;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;

import javax.xml.datatype.DatatypeFactory;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Coordinates lifecycle, transaction synchronization, scheduling, and invocation of EJB timers.
 */
public class TimerManager {

    private static final System.Logger LOGGER = System.getLogger(TimerManager.class.getName());
    private static final ConcurrentHashMap<String, EjbTimer> GLOBAL_TIMERS = new ConcurrentHashMap<>();

    private final TimerStoreProvider timerStoreProvider;
    private final TransactionProvider transactionProvider;
    private final SecurityContextProvider securityContextProvider;
    private final StatelessInstanceManager statelessInstanceManager;
    private final BeanManager beanManager;
    private final EjbRegistry registry;
    private final EjbJarDescriptor xmlDescriptor;
    private final ConcurrentHashMap<String, EjbTimer> timers = new ConcurrentHashMap<>();

    protected TimerManager() {
        this.timerStoreProvider = null;
        this.transactionProvider = null;
        this.securityContextProvider = null;
        this.statelessInstanceManager = null;
        this.beanManager = null;
        this.registry = null;
        this.xmlDescriptor = EjbJarDescriptor.EMPTY;
    }

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        BeanManager beanManager,
                        EjbRegistry registry) {
        this(timerStoreProvider, transactionProvider, null, null, beanManager, registry, EjbJarDescriptor.EMPTY);
    }

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        BeanManager beanManager,
                        EjbRegistry registry,
                        EjbJarDescriptor xmlDescriptor) {
        this(timerStoreProvider, transactionProvider, null, null, beanManager, registry, xmlDescriptor);
    }

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        SecurityContextProvider securityContextProvider,
                        BeanManager beanManager,
                        EjbRegistry registry,
                        EjbJarDescriptor xmlDescriptor) {
        this(timerStoreProvider, transactionProvider, securityContextProvider, null, beanManager, registry, xmlDescriptor);
    }

    public TimerManager(TimerStoreProvider timerStoreProvider,
                        TransactionProvider transactionProvider,
                        SecurityContextProvider securityContextProvider,
                        StatelessInstanceManager statelessInstanceManager,
                        BeanManager beanManager,
                        EjbRegistry registry,
                        EjbJarDescriptor xmlDescriptor) {
        this.timerStoreProvider = Objects.requireNonNull(timerStoreProvider, "TimerStoreProvider must not be null");
        this.transactionProvider = Objects.requireNonNull(transactionProvider, "TransactionProvider must not be null");
        this.securityContextProvider = securityContextProvider;
        this.statelessInstanceManager = statelessInstanceManager;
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
                isPersistentConfig(config),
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
                isPersistentConfig(config),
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
                isPersistentConfig(config),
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
                isPersistentConfig(config),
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
                isPersistentConfig(config),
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
                if (ann != null) {
                    if (ann.persistent() && !timerStoreProvider.supportsPersistentTimers()) {
                        throw new EJBException("Persistent @Schedule timer on "
                                + descriptor.beanClass().getName() + "." + scheduled.method().getName()
                                + " is not supported in Jakarta Enterprise Beans Lite; set persistent = false");
                    }
                    ScheduleExpression expr = toScheduleExpression(ann);
                    TimerConfig config = new TimerConfig(ann.info().isEmpty() ? null : ann.info(), ann.persistent());
                    createCalendarTimer(descriptor, scheduled.method(), expr, config);
                } else if (scheduled.xmlTimer() != null) {
                    EjbJarDescriptor.TimerXml xml = scheduled.xmlTimer();
                    if (xml.persistent() && !timerStoreProvider.supportsPersistentTimers()) {
                        throw new EJBException("Persistent XML <timer> on "
                                + descriptor.beanClass().getName() + "." + scheduled.method().getName()
                                + " is not supported in Jakarta Enterprise Beans Lite; set <persistent>false</persistent>");
                    }
                    ScheduleExpression expr = toScheduleExpression(xml);
                    TimerConfig config = new TimerConfig(xml.info(), xml.persistent());
                    createCalendarTimer(descriptor, scheduled.method(), expr, config);
                }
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

    static EjbTimer findById(String id) {
        return id != null ? GLOBAL_TIMERS.get(id) : null;
    }

    private void registerTimer(EjbTimer timer) {
        timers.put(timer.getId(), timer);
        GLOBAL_TIMERS.put(timer.getId(), timer);
    }

    private void unregisterTimer(EjbTimer timer) {
        timers.remove(timer.getId(), timer);
        GLOBAL_TIMERS.remove(timer.getId(), timer);
    }

    public void cancelAll() {
        for (EjbTimer timer : timers.values()) {
            timer.finalizeCancel();
            GLOBAL_TIMERS.remove(timer.getId(), timer);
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
                        unregisterTimer(timer);
                    } else {
                        timer.abortPendingCancel(txKey);
                    }
                }
            });
            return;
        }
        timer.finalizeCancel();
        unregisterTimer(timer);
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
                                 boolean persistent,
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
                persistent,
                initialTimeout,
                intervalMillis,
                scheduleExpression,
                compiledSchedule,
                txKey
        );
        registerTimer(timer);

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
                        unregisterTimer(timer);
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
            unregisterTimer(timer);
            return;
        }
        Instant next = timer.currentNextTimeout();
        if (next == null) {
            timer.markExpired();
            unregisterTimer(timer);
            return;
        }
        long delayMs = Math.max(0L, next.toEpochMilli() - System.currentTimeMillis());
        ScheduledExecutorService scheduler = timerStoreProvider.getScheduler();
        ScheduledFuture<?> future = scheduler.schedule(() -> onFire(timer), delayMs, TimeUnit.MILLISECONDS);
        timer.setScheduledFuture(future);
    }

    private void onFire(EjbTimer timer) {
        if (!timer.isActiveUnconditionally()) {
            unregisterTimer(timer);
            return;
        }

        Instant firedAt = timer.currentNextTimeout();
        Instant upcomingNext = computeNextTimeoutAfterFire(timer, firedAt);
        timer.setNextTimeout(upcomingNext);

        int maxAttempts = 2;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (!timer.isActiveUnconditionally()) {
                break;
            }
            boolean shouldRetry = invokeCallbackAttempt(timer);
            if (!shouldRetry) {
                break;
            }
        }

        if (!timer.isActiveUnconditionally()) {
            unregisterTimer(timer);
            return;
        }

        if (timer.currentNextTimeout() != null) {
            scheduleOrExpire(timer);
        } else {
            timer.markExpired();
            unregisterTimer(timer);
        }
    }

    private Instant computeNextTimeoutAfterFire(EjbTimer timer, Instant firedAt) {
        if (timer.isIntervalTimer()) {
            Instant base = firedAt != null ? firedAt : Instant.now();
            Instant next = base.plusMillis(timer.getIntervalMillis());
            Instant now = Instant.now();
            if (next.isBefore(now)) {
                long missedIntervals = ((now.toEpochMilli() - base.toEpochMilli()) / timer.getIntervalMillis()) + 1L;
                next = base.plusMillis(missedIntervals * timer.getIntervalMillis());
            }
            return next;
        }
        if (timer.isCalendarTimer()) {
            Instant now = Instant.now();
            Instant after = (firedAt != null && firedAt.isAfter(now)) ? firedAt : now;
            return timer.getCompiledSchedule().nextTimeout(after).orElse(null);
        }
        return null;
    }

    private boolean invokeCallbackAttempt(EjbTimer timer) {
        EjbBeanDescriptor descriptor = timer.getDescriptor();
        if (registry.findByClass(descriptor.beanClass()).isEmpty()) {
            return false;
        }

        Set<Bean<?>> rccBeans = beanManager.getBeans(RequestContextController.class);
        Bean<?> rccBean = beanManager.resolve(rccBeans);
        CreationalContext<?> rccCtx = beanManager.createCreationalContext(rccBean);
        RequestContextController requestContext = (RequestContextController)
                beanManager.getReference(rccBean, RequestContextController.class, rccCtx);

        boolean activated = requestContext.activate();
        Bean<?> bean = null;
        CreationalContext<?> beanCtx = null;
        PooledInstance<Object> leasedStateless = null;
        boolean statelessSystemException = false;
        Lock acquiredSingletonLock = null;
        TransactionManager tm = transactionProvider.getTransactionManager();
        boolean isBmt = descriptor.transactionManagement() == TransactionManagementType.BEAN;
        boolean startedCmtTx = false;
        boolean pushedFrame = false;
        AutoCloseable runAsHandle = null;
        try {
            Method method = timer.getCallbackMethod();
            Object instance;
            if (descriptor.type() == SessionBeanType.STATELESS && statelessInstanceManager != null) {
                leasedStateless = statelessInstanceManager.borrow(descriptor, null, beanManager);
                instance = leasedStateless.instance();
            } else {
                bean = beanManager.resolve(beanManager.getBeans(
                        descriptor.beanClass(), dev.thihup.caleb.core.cdi.EjbName.Literal.of(descriptor.ejbName())));
                beanCtx = beanManager.createCreationalContext(bean);
                instance = beanManager.isNormalScope(bean.getScope())
                        ? getContextualInstance(bean, beanCtx)
                        : beanManager.getReference(bean, descriptor.beanClass(), beanCtx);
            }

            acquiredSingletonLock = acquireSingletonLockIfNeeded(descriptor, method);

            if (!isBmt && tm != null) {
                TransactionAttributeType attr = descriptor.resolveTransactionAttribute(method, true);
                if (attr == TransactionAttributeType.REQUIRED || attr == TransactionAttributeType.REQUIRES_NEW) {
                    tm.begin();
                    startedCmtTx = true;
                }
            }

            Map<String, Object> contextData = new HashMap<>();
            EjbInvocationContext.push(new EjbInvocationContext.Frame(
                    descriptor,
                    instance,
                    null,
                    false,
                    null,
                    contextData,
                    method,
                    true
            ));
            pushedFrame = true;

            EjbBeanDescriptor.SecurityMetadata sec = descriptor.securityMetadata();
            String runAsRole = sec != null ? sec.runAsRole() : null;
            if (securityContextProvider != null && runAsRole != null && !runAsRole.isBlank()) {
                runAsHandle = securityContextProvider.pushRunAs(runAsRole);
            }

            method.setAccessible(true);
            EjbInterceptorChain.invokeTimeoutWithAroundTimeout(
                    descriptor,
                    instance,
                    method,
                    timer,
                    xmlDescriptor,
                    beanManager,
                    contextData,
                    ic -> {
                        EjbInvocationContext.setTimeoutDispatch(instance, method);
                        try {
                            if (method.getParameterCount() == 1) {
                                return method.invoke(instance, ic.getParameters()[0]);
                            }
                            return method.invoke(instance);
                        } finally {
                            EjbInvocationContext.clearTimeoutDispatch();
                        }
                    }
            );

            if (startedCmtTx) {
                int status = tm.getStatus();
                if (status == Status.STATUS_MARKED_ROLLBACK) {
                    tm.rollback();
                    return true;
                }
                if (status == Status.STATUS_ACTIVE) {
                    tm.commit();
                }
                return false;
            }
            if (isBmt && tm != null && hasActiveTx(tm)) {
                safeRollback(tm);
                return true;
            }
            return false;
        } catch (Throwable raw) {
            Throwable cause = (raw instanceof InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause() : raw;
            LOGGER.log(System.Logger.Level.WARNING,
                    "Exception during timeout callback for bean " + descriptor.ejbName(), cause);
            if (!descriptor.isApplicationException(cause)) {
                statelessSystemException = true;
            }
            if (startedCmtTx) {
                safeRollback(tm);
                return true;
            }
            if (isBmt) {
                if (tm != null) {
                    safeRollback(tm);
                }
                return true;
            }
            return !descriptor.isApplicationException(cause);
        } finally {
            if (runAsHandle != null) {
                try {
                    runAsHandle.close();
                } catch (Exception ignored) {
                    // Best-effort cleanup
                }
            }
            if (pushedFrame) {
                EjbInvocationContext.pop();
            }
            if (acquiredSingletonLock != null) {
                acquiredSingletonLock.unlock();
            }
            if (leasedStateless != null) {
                if (statelessSystemException) {
                    statelessInstanceManager.discard(descriptor, leasedStateless);
                } else {
                    statelessInstanceManager.release(descriptor, leasedStateless);
                }
            }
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

    private Lock acquireSingletonLockIfNeeded(EjbBeanDescriptor descriptor, Method method) throws InterruptedException {
        if (descriptor.type() != SessionBeanType.SINGLETON
                || descriptor.concurrencyManagement() != ConcurrencyManagementType.CONTAINER) {
            return null;
        }
        ReentrantReadWriteLock rwLock = registry.getSingletonLock(descriptor.beanClass());
        if (rwLock == null) {
            return null;
        }
        LockType lockType = descriptor.resolveLockType(method);
        Lock lock = lockType == LockType.READ ? rwLock.readLock() : rwLock.writeLock();
        long timeoutNanos = descriptor.resolveAccessTimeoutNanos(method);
        if (timeoutNanos < 0) {
            lock.lock();
            return lock;
        }
        if (timeoutNanos == 0) {
            if (!lock.tryLock()) {
                throw new jakarta.ejb.ConcurrentAccessTimeoutException(
                        "Concurrent access denied for timeout callback on @Singleton " + descriptor.ejbName());
            }
            return lock;
        }
        if (!lock.tryLock(timeoutNanos, TimeUnit.NANOSECONDS)) {
            throw new jakarta.ejb.ConcurrentAccessTimeoutException(
                    "Timed out acquiring " + lockType + " lock for timeout callback on @Singleton " + descriptor.ejbName());
        }
        return lock;
    }

    private static boolean hasActiveTx(TransactionManager tm) throws SystemException {
        return tm != null && tm.getStatus() != Status.STATUS_NO_TRANSACTION;
    }

    private static void safeRollback(TransactionManager tm) {
        try {
            if (hasActiveTx(tm)) {
                tm.rollback();
            }
        } catch (SystemException ignored) {
            // Suppress secondary rollback failure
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

    private static boolean isPersistentConfig(TimerConfig config) {
        return config == null || config.isPersistent();
    }

    private Serializable validateNonPersistentConfig(TimerConfig config) {
        boolean persistent = isPersistentConfig(config);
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

    private static ScheduleExpression toScheduleExpression(EjbJarDescriptor.TimerXml xml) {
        ScheduleExpression expr = new ScheduleExpression()
                .second(xml.second())
                .minute(xml.minute())
                .hour(xml.hour())
                .dayOfMonth(xml.dayOfMonth())
                .month(xml.month())
                .dayOfWeek(xml.dayOfWeek())
                .year(xml.year());
        if (xml.timezone() != null && !xml.timezone().isBlank()) {
            expr.timezone(xml.timezone());
        }
        if (xml.start() != null && !xml.start().isBlank()) {
            expr.start(parseXmlDateTime(xml.start()));
        }
        if (xml.end() != null && !xml.end().isBlank()) {
            expr.end(parseXmlDateTime(xml.end()));
        }
        return expr;
    }

    private static Date parseXmlDateTime(String raw) {
        try {
            return DatatypeFactory.newInstance()
                    .newXMLGregorianCalendar(raw.trim())
                    .toGregorianCalendar()
                    .getTime();
        } catch (Exception ex) {
            throw new EJBException("Invalid XML <timer> dateTime value: " + raw, ex);
        }
    }
}
