package dev.thihup.caleb.tests;

import dev.thihup.caleb.embeddable.CalebEjbContainer;
import dev.thihup.caleb.embeddable.CalebEjbContainerProvider;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBException;
import jakarta.ejb.Local;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.ejb.embeddable.EJBContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.naming.Context;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddableEjbContainerTest {

    private static final AtomicBoolean STARTUP_INITIALIZED = new AtomicBoolean();
    private static final AtomicBoolean STARTUP_DESTROYED = new AtomicBoolean();

    @Local
    public interface Calculator {
        int add(int a, int b);
    }

    @Stateless
    public static class CalculatorBean implements Calculator {
        @Override
        public int add(int a, int b) {
            return a + b;
        }
    }

    @Singleton
    @Startup
    public static class LifecycleSingleton {
        @EJB
        Calculator calculator;

        @PostConstruct
        void init() {
            STARTUP_INITIALIZED.set(true);
        }

        @PreDestroy
        void destroy() {
            STARTUP_DESTROYED.set(true);
        }

        public int compute(int a, int b) {
            return calculator.add(a, b);
        }
    }

    @Stateful
    public static class CounterStateful {
        private int count;

        public int increment() {
            return ++count;
        }
    }

    @Test
    void createLookupLifecycleAndCloseWork() throws Exception {
        STARTUP_INITIALIZED.set(false);
        STARTUP_DESTROYED.set(false);

        Map<String, Object> props = Map.of(
                EJBContainer.PROVIDER, CalebEjbContainerProvider.class.getName(),
                EJBContainer.APP_NAME, "sample-app",
                EJBContainer.MODULES, "sample-mod",
                CalebEjbContainerProvider.BEAN_CLASSES, new Class<?>[]{
                        CalculatorBean.class,
                        LifecycleSingleton.class,
                        CounterStateful.class
                }
        );

        EJBContainer container = EJBContainer.createEJBContainer(props);
        try {
            assertInstanceOf(CalebEjbContainer.class, container);
            assertTrue(STARTUP_INITIALIZED.get(), "@Startup @Singleton should initialize on createEJBContainer");

            Context ctx = container.getContext();
            assertNotNull(ctx);
            assertEquals("sample-app", ctx.lookup("java:app/AppName"));
            assertEquals("sample-mod", ctx.lookup("java:module/ModuleName"));

            Calculator calcByAppAndMod = (Calculator) ctx.lookup("java:global/sample-app/sample-mod/CalculatorBean");
            assertEquals(7, calcByAppAndMod.add(3, 4));

            Calculator calcByInterface = (Calculator) ctx.lookup(
                    "java:global/sample-mod/CalculatorBean!" + Calculator.class.getName());
            assertEquals(9, calcByInterface.add(4, 5));

            LifecycleSingleton singleton = (LifecycleSingleton) ctx.lookup("java:module/LifecycleSingleton");
            assertEquals(15, singleton.compute(7, 8));

            Context globalCtx = (Context) ctx.lookup("java:global");
            CounterStateful counter = (CounterStateful) globalCtx.lookup("sample-mod/CounterStateful");
            assertEquals(1, counter.increment());
            assertEquals(2, counter.increment());
        } finally {
            container.close();
        }

        assertTrue(STARTUP_DESTROYED.get(), "@PreDestroy should run on container.close()");
        assertFalse(((CalebEjbContainer) container).isOpen());
        // Closing twice must be idempotent
        container.close();
        assertThrows(IllegalStateException.class, container::getContext);
    }

    @Test
    void unknownProviderThrowsEjbException() {
        Map<String, Object> props = Map.of(
                EJBContainer.PROVIDER, "com.example.NonExistentEjbContainerProvider"
        );
        assertThrows(EJBException.class, () -> EJBContainer.createEJBContainer(props));
    }

    @Test
    void directoryModuleScansClassesAndEjbJarXml(@TempDir Path tempDir) throws Exception {
        copyClassFile(CalculatorBean.class, tempDir);
        Path metaInf = tempDir.resolve("META-INF");
        Files.createDirectories(metaInf);
        Files.writeString(metaInf.resolve("ejb-jar.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                    <enterprise-beans>
                        <session>
                            <ejb-name>CalculatorBean</ejb-name>
                            <ejb-class>%s</ejb-class>
                            <session-type>Stateless</session-type>
                        </session>
                    </enterprise-beans>
                </ejb-jar>
                """.formatted(CalculatorBean.class.getName()), StandardCharsets.UTF_8);

        Map<String, Object> props = Map.of(
                EJBContainer.MODULES, tempDir.toFile()
        );

        try (EJBContainer container = EJBContainer.createEJBContainer(props)) {
            Context ctx = container.getContext();
            String moduleName = tempDir.getFileName().toString();
            Calculator calc = (Calculator) ctx.lookup("java:global/" + moduleName + "/CalculatorBean");
            assertEquals(42, calc.add(20, 22));
        }
    }

    private static void copyClassFile(Class<?> cls, Path rootDir) throws IOException {
        String resource = cls.getName().replace('.', '/') + ".class";
        Path target = rootDir.resolve(resource);
        Files.createDirectories(target.getParent());
        try (InputStream in = cls.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "Class resource must exist: " + resource);
            Files.write(target, in.readAllBytes());
        }
    }
}
