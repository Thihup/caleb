package dev.thihup.caleb.spi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpiLoaderTest {

    public static final class LowPriorityDescriptorProvider implements DeploymentDescriptorProvider {
        @Override
        public int priority() {
            return 10;
        }

        @Override
        public List<InputStream> openEjbJarDescriptors(ClassLoader classLoader) {
            return List.of();
        }
    }

    public static final class HighPriorityDescriptorProvider implements DeploymentDescriptorProvider {
        @Override
        public int priority() {
            return 250;
        }

        @Override
        public List<InputStream> openEjbJarDescriptors(ClassLoader classLoader) {
            return List.of();
        }
    }

    private static URLClassLoader testServicesLoader(Path tempDir) throws Exception {
        Path serviceFile = tempDir.resolve("META-INF/services/" + DeploymentDescriptorProvider.class.getName());
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(
                serviceFile,
                LowPriorityDescriptorProvider.class.getName() + "\n"
                        + HighPriorityDescriptorProvider.class.getName() + "\n",
                StandardCharsets.UTF_8);
        return new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, SpiLoaderTest.class.getClassLoader());
    }

    @Test
    void loadAllOrdersProvidersByDescendingPriority(@TempDir Path tempDir) throws Exception {
        try (URLClassLoader loader = testServicesLoader(tempDir)) {
            List<DeploymentDescriptorProvider> providers = SpiLoader.loadAll(
                    DeploymentDescriptorProvider.class,
                    DeploymentDescriptorProvider::priority,
                    loader);

            assertEquals(2, providers.size());
            assertEquals(HighPriorityDescriptorProvider.class, providers.get(0).getClass());
            assertEquals(LowPriorityDescriptorProvider.class, providers.get(1).getClass());
        }
    }

    @Test
    void loadHighestPrioritySelectsHighestPriorityProvider(@TempDir Path tempDir) throws Exception {
        try (URLClassLoader loader = testServicesLoader(tempDir)) {
            DeploymentDescriptorProvider selected = SpiLoader.loadHighestPriority(
                    DeploymentDescriptorProvider.class,
                    DeploymentDescriptorProvider::priority,
                    loader);

            assertEquals(HighPriorityDescriptorProvider.class, selected.getClass());
            assertEquals(250, selected.priority());
        }
    }

    @Test
    void loadHighestPriorityThrowsWhenNoProviderAvailable() throws Exception {
        try (URLClassLoader emptyLoader = new URLClassLoader(new URL[0], null)) {
            IllegalStateException ex = assertThrows(
                    IllegalStateException.class,
                    () -> SpiLoader.loadHighestPriority(NamingProvider.class, NamingProvider::priority, emptyLoader));
            assertTrue(ex.getMessage().contains(NamingProvider.class.getName()));
        }
    }

    @Test
    void nullArgumentsAreRejected() {
        assertThrows(NullPointerException.class,
                () -> SpiLoader.loadAll(null, DeploymentDescriptorProvider::priority, null));
        assertThrows(NullPointerException.class,
                () -> SpiLoader.loadAll(DeploymentDescriptorProvider.class, null, null));
    }
}
