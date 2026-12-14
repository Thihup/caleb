package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.context.ScopedVal;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScopedValTest {

    @Test
    void unboundStateAndDefaults() {
        ScopedVal<String> key = ScopedVal.newInstance();
        assertFalse(key.isBound());
        assertThrows(NoSuchElementException.class, key::get);
        assertEquals("fallback", key.orElse("fallback"));
        assertNull(key.orElse(null));
        assertThrows(IllegalStateException.class, () -> key.orElseThrow(IllegalStateException::new));
    }

    @Test
    void bindsNullDistinctFromUnbound() {
        ScopedVal<String> key = ScopedVal.newInstance();
        ScopedVal.where(key, null).run(() -> {
            assertTrue(key.isBound());
            assertNull(key.get());
            assertNull(key.orElse("fallback"));
            assertNull(key.orElseThrow(IllegalStateException::new));
        });
        assertFalse(key.isBound());
    }

    @Test
    void nestedRebindingAndRestorationOnException() {
        ScopedVal<String> key = ScopedVal.newInstance();
        ScopedVal.where(key, "outer").run(() -> {
            assertEquals("outer", key.get());
            assertThrows(IOException.class, () -> ScopedVal.where(key, "inner").call(() -> {
                assertEquals("inner", key.get());
                throw new IOException("boom");
            }));
            assertEquals("outer", key.get());
        });
        assertFalse(key.isBound());
    }

    @Test
    void chainedCarrierAndSameKeyShadowing() {
        ScopedVal<String> k1 = ScopedVal.newInstance();
        ScopedVal<Integer> k2 = ScopedVal.newInstance();

        ScopedVal.Carrier carrier = ScopedVal.where(k1, "a").where(k2, 42).where(k1, "b");
        assertEquals("b", carrier.get(k1));
        assertEquals(42, carrier.get(k2));

        String result = carrier.call(() -> k1.get() + ":" + k2.get());
        assertEquals("b:42", result);
        assertFalse(k1.isBound());
        assertFalse(k2.isBound());
    }

    @Test
    void isolatedPerThread() throws InterruptedException {
        ScopedVal<String> key = ScopedVal.newInstance();
        AtomicBoolean otherThreadSawBound = new AtomicBoolean(true);

        ScopedVal.where(key, "main-thread").run(() -> {
            Thread t = new Thread(() -> otherThreadSawBound.set(key.isBound()));
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            assertEquals("main-thread", key.get());
        });
        assertFalse(otherThreadSawBound.get());
    }
}
