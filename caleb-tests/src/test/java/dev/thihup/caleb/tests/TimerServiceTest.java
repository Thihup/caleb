package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.timer.ScheduleExpressionEvaluator;
import jakarta.annotation.Resource;
import jakarta.ejb.ApplicationException;
import jakarta.ejb.EJBException;
import jakarta.ejb.NoSuchObjectLocalException;
import jakarta.ejb.Schedule;
import jakarta.ejb.ScheduleExpression;
import jakarta.ejb.Schedules;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.ejb.TimedObject;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TimerService;
import jakarta.ejb.Timeout;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.Serial;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimerServiceTest {

    @ApplicationException(rollback = true)
    public static class RollbackAppException extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;

        public RollbackAppException(String message) {
            super(message);
        }
    }

    @RequestScoped
    public static class TimeoutRequestMarker {
        private final String id = UUID.randomUUID().toString();

        public String getId() {
            return id;
        }
    }

    @Singleton
    public static class SingleAndIntervalTimerBean {

        @Resource
        private TimerService timerService;

        @Resource
        private SessionContext sessionContext;

        @Inject
        private TimeoutRequestMarker requestMarker;

        private final List<String> firedInfos = new CopyOnWriteArrayList<>();
        private final List<String> requestIds = new CopyOnWriteArrayList<>();
        private volatile CountDownLatch singleLatch = new CountDownLatch(1);
        private volatile CountDownLatch intervalLatch = new CountDownLatch(2);
        private final AtomicInteger txTimerFiredCount = new AtomicInteger();

        public Timer scheduleSingleViaResource(long delayMs, String info) {
            return timerService.createSingleActionTimer(delayMs, new TimerConfig(info, false));
        }

        public Timer scheduleSingleViaSessionContext(long delayMs, String info) {
            return sessionContext.getTimerService().createSingleActionTimer(delayMs, new TimerConfig(info, false));
        }

        public Timer scheduleInterval(long initialMs, long intervalMs, String info) {
            return timerService.createIntervalTimer(initialMs, intervalMs, new TimerConfig(info, false));
        }

        public Timer scheduleCalendar(ScheduleExpression expr, String info) {
            return timerService.createCalendarTimer(expr, new TimerConfig(info, false));
        }

        public void scheduleSingleAndRollback(long delayMs, String info) throws RollbackAppException {
            timerService.createSingleActionTimer(delayMs, new TimerConfig(info, false));
            throw new RollbackAppException("force timer creation rollback");
        }

        public void cancelTimerAndRollback(Timer timer) throws RollbackAppException {
            timer.cancel();
            assertFalse(timerService.getTimers().contains(timer));
            throw new RollbackAppException("force timer cancellation rollback");
        }

        public Collection<Timer> activeTimers() {
            return timerService.getTimers();
        }

        public Collection<Timer> allContainerTimers() {
            return timerService.getAllTimers();
        }

        public Timer attemptPersistentCreateTimer() {
            return timerService.createTimer(100L, "persistent");
        }

        public Timer attemptPersistentConfig() {
            return timerService.createSingleActionTimer(100L, new TimerConfig("persistent-cfg", true));
        }

        public Timer attemptPersistentCalendar() {
            return timerService.createCalendarTimer(new ScheduleExpression().second("*").minute("*").hour("*"));
        }

        public void resetLatches(int singleCount, int intervalCount) {
            this.singleLatch = new CountDownLatch(singleCount);
            this.intervalLatch = new CountDownLatch(intervalCount);
            this.firedInfos.clear();
            this.requestIds.clear();
        }

        public List<String> getFiredInfos() {
            return List.copyOf(firedInfos);
        }

        public List<String> getRequestIds() {
            return List.copyOf(requestIds);
        }

        public int getTxTimerFiredCount() {
            return txTimerFiredCount.get();
        }

        public CountDownLatch getSingleLatch() {
            return singleLatch;
        }

        public CountDownLatch getIntervalLatch() {
            return intervalLatch;
        }

        @Timeout
        void onTimeout(Timer timer) {
            String info = String.valueOf(timer.getInfo());
            firedInfos.add(info);
            requestIds.add(requestMarker.getId());
            if ("rolled-back-create".equals(info)) {
                txTimerFiredCount.incrementAndGet();
            }
            if (info.startsWith("interval")) {
                intervalLatch.countDown();
            } else {
                singleLatch.countDown();
            }
        }
    }

    @Stateless
    public static class TimedObjectStatelessBean implements TimedObject {

        private static final AtomicReference<String> LAST_INFO = new AtomicReference<>();
        private static final AtomicReference<CountDownLatch> LATCH = new AtomicReference<>(new CountDownLatch(1));

        @Resource
        private TimerService timerService;

        public static void reset() {
            LAST_INFO.set(null);
            LATCH.set(new CountDownLatch(1));
        }

        public static String awaitLastInfo() throws InterruptedException {
            assertTrue(LATCH.get().await(5, TimeUnit.SECONDS));
            return LAST_INFO.get();
        }

        public Timer trigger(long delayMs, String info) {
            return timerService.createSingleActionTimer(delayMs, new TimerConfig(info, false));
        }

        @Override
        public void ejbTimeout(Timer timer) {
            LAST_INFO.set(String.valueOf(timer.getInfo()));
            LATCH.get().countDown();
        }
    }

    @Singleton
    public static class AutomaticScheduleBean {

        private final CountDownLatch scheduleLatch = new CountDownLatch(1);
        private final CountDownLatch schedulesLatch = new CountDownLatch(1);
        private final List<String> observedInfos = new CopyOnWriteArrayList<>();
        private final AtomicBoolean noParamInvoked = new AtomicBoolean(false);

        @Schedule(second = "*", minute = "*", hour = "*", info = "auto-every-sec", persistent = false)
        void onEverySecond(Timer timer) {
            assertTrue(timer.isCalendarTimer());
            assertFalse(timer.isPersistent());
            assertNotNull(timer.getSchedule());
            observedInfos.add(String.valueOf(timer.getInfo()));
            scheduleLatch.countDown();
        }

        @Schedules({
                @Schedule(second = "*", minute = "*", hour = "*", info = "multi-a", persistent = false)
        })
        void onSchedules() {
            noParamInvoked.set(true);
            schedulesLatch.countDown();
        }

        public CountDownLatch getScheduleLatch() {
            return scheduleLatch;
        }

        public CountDownLatch getSchedulesLatch() {
            return schedulesLatch;
        }

        public List<String> getObservedInfos() {
            return List.copyOf(observedInfos);
        }

        public boolean isNoParamInvoked() {
            return noParamInvoked.get();
        }
    }

    @Singleton
    public static class PersistentScheduleRejectedBean {
        @Schedule(second = "0", minute = "0", hour = "0")
        void defaultPersistentSchedule(Timer timer) {
            // Rejected in EJB Lite because @Schedule.persistent() defaults to true
        }
    }

    @Stateful
    public static class StatefulWithTimeoutAnnotationBean {
        @Timeout
        void badTimeout(Timer timer) {
        }
    }

    @Stateful
    public static class StatefulCallingGetTimerServiceBean {
        @Resource
        private SessionContext sessionContext;

        public void callTimerService() {
            sessionContext.getTimerService();
        }
    }

    private static SeContainer newContainer(Class<?>... classes) {
        Class<?>[] all = new Class<?>[classes.length + 4];
        all[0] = EjbAsyncInterceptor.class;
        all[1] = EjbConcurrencyInterceptor.class;
        all[2] = EjbTransactionInterceptor.class;
        all[3] = EjbStatefulInterceptor.class;
        System.arraycopy(classes, 0, all, 4, classes.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void singleActionTimersWorkViaResourceSessionContextAndTimedObject() throws Exception {
        TimedObjectStatelessBean.reset();
        try (SeContainer container = newContainer(
                SingleAndIntervalTimerBean.class,
                TimedObjectStatelessBean.class,
                TimeoutRequestMarker.class)) {
            SingleAndIntervalTimerBean bean = container.select(SingleAndIntervalTimerBean.class).get();
            TimedObjectStatelessBean stateless = container.select(TimedObjectStatelessBean.class).get();

            bean.resetLatches(2, 0);
            Timer t1 = bean.scheduleSingleViaResource(50L, "single-1");
            Timer t2 = bean.scheduleSingleViaSessionContext(70L, "single-2");

            assertFalse(t1.isPersistent());
            assertFalse(t1.isCalendarTimer());
            assertEquals("single-1", t1.getInfo());
            assertNotNull(t1.getNextTimeout());
            assertThrows(IllegalStateException.class, t1::getHandle);
            assertThrows(IllegalStateException.class, t1::getSchedule);

            assertTrue(bean.getSingleLatch().await(5, TimeUnit.SECONDS));
            assertEquals(2, bean.getFiredInfos().size());
            assertTrue(bean.getFiredInfos().containsAll(List.of("single-1", "single-2")));
            assertEquals(2, bean.getRequestIds().size());
            assertNotNull(bean.getRequestIds().get(0));

            // Allow onFire post-callback cleanup to mark single-action timers expired
            Thread.sleep(30L);
            assertThrows(NoSuchObjectLocalException.class, t1::getInfo);
            assertThrows(NoSuchObjectLocalException.class, t2::cancel);

            stateless.trigger(40L, "stateless-timed-object");
            assertEquals("stateless-timed-object", TimedObjectStatelessBean.awaitLastInfo());
        }
    }

    @Test
    void intervalTimerFiresRepeatedlyAndStopsOnCancel() throws Exception {
        try (SeContainer container = newContainer(SingleAndIntervalTimerBean.class, TimeoutRequestMarker.class)) {
            SingleAndIntervalTimerBean bean = container.select(SingleAndIntervalTimerBean.class).get();
            bean.resetLatches(0, 3);

            Timer timer = bean.scheduleInterval(25L, 45L, "interval-tick");
            assertFalse(timer.isPersistent());
            assertFalse(timer.isCalendarTimer());
            assertTrue(bean.activeTimers().contains(timer));
            assertTrue(bean.allContainerTimers().contains(timer));

            assertTrue(bean.getIntervalLatch().await(5, TimeUnit.SECONDS));
            int countAtCancel = bean.getFiredInfos().size();
            assertTrue(countAtCancel >= 3);

            timer.cancel();
            assertFalse(bean.activeTimers().contains(timer));
            assertThrows(NoSuchObjectLocalException.class, timer::getTimeRemaining);

            Thread.sleep(150L);
            // Allow at most 1 in-flight callback that started before cancel
            assertTrue(bean.getFiredInfos().size() <= countAtCancel + 1);
        }
    }

    @Test
    void automaticScheduleAndCalendarTimersFire() throws Exception {
        try (SeContainer container = newContainer(
                AutomaticScheduleBean.class,
                SingleAndIntervalTimerBean.class,
                TimeoutRequestMarker.class)) {
            AutomaticScheduleBean autoBean = container.select(AutomaticScheduleBean.class).get();
            SingleAndIntervalTimerBean programmaticBean = container.select(SingleAndIntervalTimerBean.class).get();
            programmaticBean.resetLatches(1, 0);

            Timer calendarTimer = programmaticBean.scheduleCalendar(
                    new ScheduleExpression().second("*/1").minute("*").hour("*"),
                    "prog-cal");
            assertTrue(calendarTimer.isCalendarTimer());
            assertFalse(calendarTimer.isPersistent());

            assertTrue(autoBean.getScheduleLatch().await(5, TimeUnit.SECONDS));
            assertTrue(autoBean.getSchedulesLatch().await(5, TimeUnit.SECONDS));
            assertTrue(autoBean.getObservedInfos().contains("auto-every-sec"));
            assertTrue(autoBean.isNoParamInvoked());

            assertTrue(programmaticBean.getSingleLatch().await(5, TimeUnit.SECONDS));
            assertTrue(programmaticBean.getFiredInfos().contains("prog-cal"));
            calendarTimer.cancel();
        }
    }

    @Test
    void scheduleExpressionEvaluatorCoversCronSyntaxAndBounds() {
        // Every 15 minutes at :10 and :40 seconds during Jan-Mar Mon-Fri in UTC
        ScheduleExpression expr = new ScheduleExpression()
                .second("10,40")
                .minute("0/15")
                .hour("9-17")
                .month("Jan-Mar")
                .dayOfWeek("Mon-Fri")
                .timezone("UTC");

        // Friday 2026-01-02T09:14:50Z -> next is 09:15:10Z
        Instant base = ZonedDateTime.of(2026, 1, 2, 9, 14, 50, 0, ZoneOffset.UTC).toInstant();
        Optional<Instant> next = ScheduleExpressionEvaluator.nextTimeout(expr, base);
        assertTrue(next.isPresent());
        assertEquals(ZonedDateTime.of(2026, 1, 2, 9, 15, 10, 0, ZoneOffset.UTC).toInstant(), next.get());

        // "Last" day of February 2026 (28)
        ScheduleExpression lastDom = new ScheduleExpression()
                .second("0").minute("0").hour("12")
                .dayOfMonth("Last").month("Feb").year("2026").timezone("UTC");
        Instant febStart = ZonedDateTime.of(2026, 2, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant();
        assertEquals(
                Optional.of(ZonedDateTime.of(2026, 2, 28, 12, 0, 0, 0, ZoneOffset.UTC).toInstant()),
                ScheduleExpressionEvaluator.nextTimeout(lastDom, febStart));

        // Ordinal "2nd Fri": March 2026 -> 1st=Sun, 6th=1st Fri, 13th=2nd Fri
        ScheduleExpression secondFri = new ScheduleExpression()
                .second("0").minute("30").hour("8")
                .dayOfMonth("2nd Fri").month("Mar").year("2026").timezone("UTC");
        Instant marStart = ZonedDateTime.of(2026, 3, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant();
        assertEquals(
                Optional.of(ZonedDateTime.of(2026, 3, 13, 8, 30, 0, 0, ZoneOffset.UTC).toInstant()),
                ScheduleExpressionEvaluator.nextTimeout(secondFri, marStart));

        // EJB OR rule: dayOfMonth="10" AND dayOfWeek="Mon" in Jan 2026 (Jan 5 is Mon, Jan 10 is Sat) -> Jan 5 matches!
        ScheduleExpression orSemantics = new ScheduleExpression()
                .second("0").minute("0").hour("0")
                .dayOfMonth("10").dayOfWeek("Mon").month("Jan").year("2026").timezone("UTC");
        Instant jan2 = ZonedDateTime.of(2026, 1, 2, 0, 0, 0, 0, ZoneOffset.UTC).toInstant();
        assertEquals(
                Optional.of(ZonedDateTime.of(2026, 1, 5, 0, 0, 0, 0, ZoneOffset.UTC).toInstant()),
                ScheduleExpressionEvaluator.nextTimeout(orSemantics, jan2));

        // end bound respected -> empty
        ScheduleExpression expiredWindow = new ScheduleExpression()
                .second("0").minute("0").hour("10").timezone("UTC")
                .start(Date.from(ZonedDateTime.of(2026, 1, 1, 9, 0, 0, 0, ZoneOffset.UTC).toInstant()))
                .end(Date.from(ZonedDateTime.of(2026, 1, 1, 9, 30, 0, 0, ZoneOffset.UTC).toInstant()));
        assertTrue(ScheduleExpressionEvaluator.nextTimeout(expiredWindow, jan2).isEmpty());

        // Invalid expression throws IllegalArgumentException
        assertThrows(IllegalArgumentException.class,
                () -> ScheduleExpressionEvaluator.compile(new ScheduleExpression().second("99")));
    }

    @Test
    void persistentTimersAndStatefulTimersAreRejectedInLite() {
        try (SeContainer container = newContainer(
                SingleAndIntervalTimerBean.class,
                StatefulCallingGetTimerServiceBean.class,
                TimeoutRequestMarker.class)) {
            SingleAndIntervalTimerBean bean = container.select(SingleAndIntervalTimerBean.class).get();
            assertThrows(EJBException.class, bean::attemptPersistentCreateTimer);
            assertThrows(EJBException.class, bean::attemptPersistentConfig);
            assertThrows(EJBException.class, bean::attemptPersistentCalendar);

            StatefulCallingGetTimerServiceBean stateful = container.select(StatefulCallingGetTimerServiceBean.class).get();
            EJBException ex = assertThrows(EJBException.class, stateful::callTimerService);
            assertTrue(ex.getCause() instanceof IllegalStateException);
        }

        // Default @Schedule (persistent = true) fails deployment
        assertThrows(DeploymentException.class, () -> {
            try (SeContainer container = newContainer(PersistentScheduleRejectedBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }

    @Test
    void statefulDeclaringTimeoutFailsDeployment() {
        // @Stateful declaring @Timeout fails scanning
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(StatefulWithTimeoutAnnotationBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }

    @Test
    void transactionRollbackAbortsTimerCreationAndCancellation() throws Exception {
        try (SeContainer container = newContainer(SingleAndIntervalTimerBean.class, TimeoutRequestMarker.class)) {
            SingleAndIntervalTimerBean bean = container.select(SingleAndIntervalTimerBean.class).get();
            bean.resetLatches(0, 2);

            // Rolled back timer creation never fires and is removed from active timers
            assertThrows(RollbackAppException.class, () -> bean.scheduleSingleAndRollback(20L, "rolled-back-create"));
            Thread.sleep(100L);
            assertEquals(0, bean.getTxTimerFiredCount());
            assertTrue(bean.activeTimers().isEmpty());

            // Rolled back timer cancellation leaves interval timer alive and firing
            Timer liveTimer = bean.scheduleInterval(30L, 40L, "interval-survives");
            assertThrows(RollbackAppException.class, () -> bean.cancelTimerAndRollback(liveTimer));
            assertTrue(bean.activeTimers().contains(liveTimer));
            assertTrue(bean.getIntervalLatch().await(5, TimeUnit.SECONDS));

            liveTimer.cancel();
        }
    }
}
