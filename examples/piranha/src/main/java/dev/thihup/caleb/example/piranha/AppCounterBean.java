package dev.thihup.caleb.example.piranha;

import jakarta.annotation.PostConstruct;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Singleton
@Startup
public class AppCounterBean {

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicInteger visits = new AtomicInteger(0);

    @PostConstruct
    void onStartup() {
        started.set(true);
    }

    @Lock(LockType.WRITE)
    public int incrementAndGet() {
        return visits.incrementAndGet();
    }

    @Lock(LockType.READ)
    public int getVisits() {
        return visits.get();
    }

    @Lock(LockType.READ)
    public boolean isStarted() {
        return started.get();
    }
}
