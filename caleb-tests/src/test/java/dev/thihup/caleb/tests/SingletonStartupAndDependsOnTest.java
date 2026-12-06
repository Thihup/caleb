package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import jakarta.annotation.PostConstruct;
import jakarta.ejb.DependsOn;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DeploymentException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SingletonStartupAndDependsOnTest {

    private static final List<String> INIT_ORDER = new CopyOnWriteArrayList<>();

    @Singleton
    public static class BaseConfigBean {
        @PostConstruct
        void init() {
            INIT_ORDER.add("BaseConfigBean");
        }
    }

    @Singleton
    @Startup
    @DependsOn("BaseConfigBean")
    public static class MiddleServiceBean {
        @PostConstruct
        void init() {
            INIT_ORDER.add("MiddleServiceBean");
        }
    }

    @Singleton
    @Startup
    @DependsOn("MiddleServiceBean")
    public static class TopFacadeBean {
        @PostConstruct
        void init() {
            INIT_ORDER.add("TopFacadeBean");
        }
    }

    @Singleton
    @Startup
    @DependsOn("CircularB")
    public static class CircularA {
    }

    @Singleton
    @Startup
    @DependsOn("CircularA")
    public static class CircularB {
    }

    @Test
    void startupSingletonsInitializeInDependsOnTopologicalOrder() {
        INIT_ORDER.clear();
        try (SeContainer container = SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(EjbConcurrencyInterceptor.class, TopFacadeBean.class, MiddleServiceBean.class, BaseConfigBean.class)
                .initialize()) {
            assertTrue(container.isRunning());
            assertEquals(List.of("BaseConfigBean", "MiddleServiceBean", "TopFacadeBean"), INIT_ORDER);
        }
    }

    @Test
    void circularDependsOnFailsDeploymentValidation() {
        assertThrows(DeploymentException.class, () -> {
            try (SeContainer container = SeContainerInitializer.newInstance()
                    .disableDiscovery()
                    .addExtensions(new EjbLiteExtension())
                    .addBeanClasses(EjbConcurrencyInterceptor.class, CircularA.class, CircularB.class)
                    .initialize()) {
                assertTrue(container.isRunning());
            }
        });
    }
}
