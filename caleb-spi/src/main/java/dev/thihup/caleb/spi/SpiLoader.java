package dev.thihup.caleb.spi;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.function.ToIntFunction;

/**
 * Utility for loading highest-priority SPI implementations via {@link ServiceLoader}.
 */
public final class SpiLoader {

    private SpiLoader() {
    }

    public static <T> T loadHighestPriority(Class<T> serviceType, ToIntFunction<T> priorityFn, ClassLoader classLoader) {
        Objects.requireNonNull(serviceType, "serviceType");
        Objects.requireNonNull(priorityFn, "priorityFn");
        return loadAll(serviceType, priorityFn, classLoader).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No provider found for SPI: " + serviceType.getName()));
    }

    public static <T> List<T> loadAll(Class<T> serviceType, ToIntFunction<T> priorityFn, ClassLoader classLoader) {
        Objects.requireNonNull(serviceType, "serviceType");
        Objects.requireNonNull(priorityFn, "priorityFn");
        ClassLoader loader = classLoader != null ? classLoader : SpiLoader.class.getClassLoader();
        return ServiceLoader.load(serviceType, loader).stream()
                .map(ServiceLoader.Provider::get)
                .sorted(Comparator.comparingInt(priorityFn).reversed())
                .toList();
    }
}
