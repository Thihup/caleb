package dev.thihup.ejb.tck.arquillian;

import dev.thihup.ejb.core.provider.InMemoryTimerStoreProvider;

/**
 * TCK-only {@link dev.thihup.ejb.spi.TimerStoreProvider} that enables persistent timer semantics
 * for EJB 3.2 Lite TCK timer suites that use default {@code persistent = true} configurations.
 * Core EJB Lite continues to reject persistent timers via {@link InMemoryTimerStoreProvider}.
 */
public class TckTimerStoreProvider extends InMemoryTimerStoreProvider {

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public boolean supportsPersistentTimers() {
        return true;
    }
}
