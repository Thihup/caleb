package dev.thihup.caleb.core.timer;

import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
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

    protected EjbTimerService() {
        this.timerManager = null;
        this.fixedDescriptor = null;
    }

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
        if (expiration == null || expiration.getTime() < 0) {
            throw new IllegalArgumentException("Expiration date must not be null or negative");
        }
        return timerManager.createSingleActionTimer(currentDescriptor(false), expiration.toInstant(), timerConfig);
    }

    @Override
    public Timer createTimer(Date initialExpiration, long intervalDuration, Serializable info)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createIntervalTimer(initialExpiration, intervalDuration, new TimerConfig(info, true));
    }

    @Override
    public Timer createIntervalTimer(Date initialExpiration, long intervalDuration, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        if (initialExpiration == null || initialExpiration.getTime() < 0) {
            throw new IllegalArgumentException("Initial expiration date must not be null or negative");
        }
        return timerManager.createIntervalTimer(currentDescriptor(false), initialExpiration.toInstant(), intervalDuration, timerConfig);
    }

    @Override
    public Timer createCalendarTimer(ScheduleExpression schedule)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return createCalendarTimer(schedule, new TimerConfig(null, true));
    }

    @Override
    public Timer createCalendarTimer(ScheduleExpression schedule, TimerConfig timerConfig)
            throws IllegalArgumentException, IllegalStateException, EJBException {
        return timerManager.createCalendarTimer(currentDescriptor(false), schedule, timerConfig);
    }

    @Override
    public Collection<Timer> getTimers() throws IllegalStateException, EJBException {
        return timerManager.getTimersForBean(currentDescriptor(false));
    }

    @Override
    public Collection<Timer> getAllTimers() throws IllegalStateException, EJBException {
        currentDescriptor(true);
        return timerManager.getAllTimers();
    }

    private EjbBeanDescriptor currentDescriptor() {
        return currentDescriptor(false);
    }

    private EjbBeanDescriptor currentDescriptor(boolean allowStateful) {
        EjbBeanDescriptor descriptor = fixedDescriptor;
        if (descriptor == null) {
            EjbInvocationContext.Frame frame = EjbInvocationContext.current();
            if (frame == null) {
                throw new IllegalStateException("No active EJB invocation context for TimerService");
            }
            descriptor = frame.descriptor();
        }
        if (!allowStateful && descriptor.type() == SessionBeanType.STATEFUL) {
            throw new IllegalStateException("TimerService is not supported for @Stateful bean " + descriptor.ejbName());
        }
        return descriptor;
    }
}
