package dev.thihup.caleb.core.timer;

import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import jakarta.ejb.EJBException;
import jakarta.ejb.NoMoreTimeoutsException;
import jakarta.ejb.NoSuchObjectLocalException;
import jakarta.ejb.ScheduleExpression;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerHandle;

import java.io.Serial;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Non-persistent {@link Timer} implementation backed by {@link TimerManager}.
 */
public final class EjbTimer implements Timer {

    private final String id = UUID.randomUUID().toString();
    private final TimerManager manager;
    private final EjbBeanDescriptor descriptor;
    private final Method callbackMethod;
    private final Serializable info;
    private final boolean persistent;
    private final long intervalMillis;
    private final ScheduleExpression scheduleExpression;
    private final ScheduleExpressionEvaluator.CompiledSchedule compiledSchedule;

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean expired = new AtomicBoolean(false);
    private final AtomicReference<Instant> nextTimeout;
    private final AtomicReference<ScheduledFuture<?>> scheduledFuture = new AtomicReference<>();

    private final AtomicReference<Object> createdTxKey;
    private final AtomicReference<Object> pendingCancelTxKey = new AtomicReference<>();

    public EjbTimer(TimerManager manager,
                    EjbBeanDescriptor descriptor,
                    Method callbackMethod,
                    Serializable info,
                    boolean persistent,
                    Instant initialTimeout,
                    long intervalMillis,
                    ScheduleExpression scheduleExpression,
                    ScheduleExpressionEvaluator.CompiledSchedule compiledSchedule,
                    Object createdTxKey) {
        this.manager = Objects.requireNonNull(manager, "TimerManager must not be null");
        this.descriptor = Objects.requireNonNull(descriptor, "EjbBeanDescriptor must not be null");
        this.callbackMethod = Objects.requireNonNull(callbackMethod, "Callback method must not be null");
        this.info = info;
        this.persistent = persistent;
        this.nextTimeout = new AtomicReference<>(initialTimeout);
        this.intervalMillis = intervalMillis;
        this.scheduleExpression = copyScheduleExpression(scheduleExpression);
        this.compiledSchedule = compiledSchedule;
        this.createdTxKey = new AtomicReference<>(createdTxKey);
    }

    public String getId() {
        return id;
    }

    public EjbBeanDescriptor getDescriptor() {
        return descriptor;
    }

    public Method getCallbackMethod() {
        return callbackMethod;
    }

    public boolean isIntervalTimer() {
        return intervalMillis > 0;
    }

    public long getIntervalMillis() {
        return intervalMillis;
    }

    public ScheduleExpressionEvaluator.CompiledSchedule getCompiledSchedule() {
        return compiledSchedule;
    }

    @Override
    public void cancel() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        manager.requestCancel(this);
    }

    @Override
    public long getTimeRemaining()
            throws IllegalStateException, NoSuchObjectLocalException, NoMoreTimeoutsException, EJBException {
        ensureActiveForCurrentTx();
        Instant next = nextTimeout.get();
        if (next == null) {
            throw new NoMoreTimeoutsException("Timer " + id + " has no future timeouts remaining");
        }
        return next.toEpochMilli() - System.currentTimeMillis();
    }

    @Override
    public Date getNextTimeout()
            throws IllegalStateException, NoSuchObjectLocalException, NoMoreTimeoutsException, EJBException {
        ensureActiveForCurrentTx();
        Instant next = nextTimeout.get();
        if (next == null) {
            throw new NoMoreTimeoutsException("Timer " + id + " has no future timeouts remaining");
        }
        return Date.from(next);
    }

    @Override
    public ScheduleExpression getSchedule() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        if (scheduleExpression == null) {
            throw new IllegalStateException("Timer " + id + " is not a calendar-based timer");
        }
        return copyScheduleExpression(scheduleExpression);
    }

    private static ScheduleExpression copyScheduleExpression(ScheduleExpression src) {
        if (src == null) {
            return null;
        }
        ScheduleExpression copy = new ScheduleExpression()
                .second(src.getSecond())
                .minute(src.getMinute())
                .hour(src.getHour())
                .dayOfMonth(src.getDayOfMonth())
                .month(src.getMonth())
                .dayOfWeek(src.getDayOfWeek())
                .year(src.getYear())
                .timezone(src.getTimezone());
        if (src.getStart() != null) {
            copy.start(new Date(src.getStart().getTime()));
        }
        if (src.getEnd() != null) {
            copy.end(new Date(src.getEnd().getTime()));
        }
        return copy;
    }

    @Override
    public boolean isPersistent() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        return persistent;
    }

    @Override
    public boolean isCalendarTimer() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        return scheduleExpression != null;
    }

    @Override
    public Serializable getInfo() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        return info;
    }

    @Override
    public TimerHandle getHandle() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
        ensureActiveForCurrentTx();
        if (!persistent) {
            throw new IllegalStateException("TimerHandle is not supported for non-persistent timers (EJB Lite)");
        }
        return new EjbTimerHandle(id);
    }

    private static final class EjbTimerHandle implements TimerHandle {

        @Serial
        private static final long serialVersionUID = 1L;

        private final String timerId;

        private EjbTimerHandle(String timerId) {
            this.timerId = timerId;
        }

        @Override
        public Timer getTimer() throws IllegalStateException, NoSuchObjectLocalException, EJBException {
            EjbTimer timer = TimerManager.findById(timerId);
            if (timer == null) {
                throw new NoSuchObjectLocalException("Timer " + timerId + " is no longer active");
            }
            timer.ensureActiveForCurrentTx();
            return timer;
        }
    }

    void ensureActiveForCurrentTx() {
        if (!isVisibleToTransaction(manager.currentTransactionKey())) {
            throw new NoSuchObjectLocalException("Timer " + id + " is no longer active");
        }
    }

    boolean isVisibleToTransaction(Object txKey) {
        if (cancelled.get() || expired.get()) {
            return false;
        }
        Object creatorTx = createdTxKey.get();
        if (creatorTx != null && !creatorTx.equals(txKey)) {
            return false;
        }
        Object cancellingTx = pendingCancelTxKey.get();
        return cancellingTx == null || !cancellingTx.equals(txKey);
    }

    boolean isActiveUnconditionally() {
        return !cancelled.get() && !expired.get();
    }

    void markCommittedCreation() {
        createdTxKey.set(null);
    }

    void markPendingCancel(Object txKey) {
        pendingCancelTxKey.compareAndSet(null, txKey);
    }

    void abortPendingCancel(Object txKey) {
        pendingCancelTxKey.compareAndSet(txKey, null);
    }

    void finalizeCancel() {
        cancelled.set(true);
        pendingCancelTxKey.set(null);
        ScheduledFuture<?> future = scheduledFuture.getAndSet(null);
        if (future != null) {
            future.cancel(false);
        }
    }

    void markExpired() {
        expired.set(true);
        nextTimeout.set(null);
        scheduledFuture.set(null);
    }

    Instant currentNextTimeout() {
        return nextTimeout.get();
    }

    void setNextTimeout(Instant next) {
        nextTimeout.set(next);
    }

    void setScheduledFuture(ScheduledFuture<?> future) {
        ScheduledFuture<?> previous = scheduledFuture.getAndSet(future);
        if (previous != null && previous != future && !previous.isDone()) {
            previous.cancel(false);
        }
    }
}
