package dev.thihup.ejb.core.timer;

import dev.thihup.ejb.core.context.EjbInvocationContext;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import jakarta.ejb.EJBException;
import jakarta.ejb.ScheduleExpression;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TimerService;

import java.io.Serializable;
import java.util.Collection;
import java.util.Date;
import java.util.Objects;

/**
 * Jakarta Enterprise Beans 4.0 Lite {@link TimerService} contextual delegate bound per bean invocation.
 */
public class EjbTimerService implements TimerService {

    private final TimerManager timerManager;
    private final EjbBeanDescriptor fixedDescriptor;

    public EjbTimerService(TimerManager timerManager) {
        this(timerManager, null);
    }

    public EjbTimerService(TimerManager timerManager, EjbBeanDescriptor fixedDescriptor) {
        this.timerManager = Objects.requireNonNull(timerManager, "TimerManager must not be null");
        this.fixedDescriptor = fixedDescriptor;
    }

    @Override
    public Timer createTimer(long duration, Serializable info) throws IllegalArgumentException, IllegalStateException, EJBException {
        return createSingleActionTimer(duration, new TimerConfig(info, true));
    }

    @Override
    public Timer createSingleActionTimer(long duration, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return timerManager.createSingleActionTimer(currentDescriptor(), duration, timerConfig);
    }

    @Override
    public Timer createTimer(long initialDuration, long intervalDuration, Serializable info)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createIntervalTimer(initialDuration, intervalDuration, new TimerConfig(info, true));
    }

    @Override
    public Timer createIntervalTimer(long initialDuration, long intervalDuration, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return timerManager.createIntervalTimer(currentDescriptor(), initialDuration, intervalDuration, timerConfig);
    }

    @Override
    public Timer createTimer(Date expiration, Serializable info)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createSingleActionTimer(expiration, new TimerConfig(info, true));
    }

    @Override
    public Timer createSingleActionTimer(Date expiration, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        Objects.requireNonNull(expiration, "Expiration date must not be null");
        return timerManager.createSingleActionTimer(currentDescriptor(), expiration.toInstant(), timerConfig);
    }

    @Override
    public Timer createTimer(Date initialExpiration, long intervalDuration, Serializable info)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createIntervalTimer(initialExpiration, intervalDuration, new TimerConfig(info, true));
    }

    @Override
    public Timer createIntervalTimer(Date initialExpiration, long intervalDuration, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        Objects.requireNonNull(initialExpiration, "Initial expiration date must not be null");
        return timerManager.createIntervalTimer(currentDescriptor(), initialExpiration.toInstant(), intervalDuration, timerConfig);
    }

    @Override
    public Timer createCalendarTimer(ScheduleExpression schedule)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createCalendarTimer(schedule, new TimerConfig(null, true));
    }

    @Override
    public Timer createCalendarTimer(ScheduleExpression schedule, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return timerManager.createCalendarTimer(currentDescriptor(), schedule, timerConfig);
    }

    @Override
    public Collection<Timer> getTimers() throws IllegalStateException, EJBException {
        return timerManager.getTimersForBean(currentDescriptor());
    }

    @Override
    public Collection<Timer> getAllTimers() throws IllegalStateException, EJBException {
        currentDescriptor();
        return timerManager.getAllTimers();
    }

    private EjbBeanDescriptor currentDescriptor() {
        EjbBeanDescriptor descriptor = fixedDescriptor;
        if (descriptor == null) {
            EjbInvocationContext.Frame frame = EjbInvocationContext.current();
            if (frame == null) {
                throw new IllegalStateException("No active EJB invocation context for TimerService");
            }
            descriptor = frame.descriptor();
        }
        if (descriptor.type() == SessionBeanType.STATEFUL) {
            throw new IllegalStateException("TimerService is not supported for @Stateful bean " + descriptor.ejbName());
        }
        return descriptor;
    }
}
