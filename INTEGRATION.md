# Integrating CalEB

This guide explains how to integrate **CalEB** (`dev.thihup.caleb`) into:

1. A **Jakarta Servlet + CDI** web application (Tomcat, Jetty, Undertow, Piranha + Weld, etc.)
2. A standalone **Weld SE** application or test suite
3. A **Java Module System (JPMS)** application
4. Custom runtime environments (JTA/XA, JPA, Security, JNDI, Async executors, Timers) via SPI

---

## 1. Requirements

- **Java 17+** (Java 21+ for Piranha 25.x)
- **Jakarta CDI 4.0+** container (validated against **Weld 5.x/6.x** and **Apache OpenWebBeans 4.x**)
- **Jakarta Enterprise Beans 4.0 API** (`jakarta.ejb:jakarta.ejb-api:4.0.1`, brought in transitively by `caleb-core`)
- Optional: **Jakarta Servlet 6.0** container if using `caleb-servlet`

---

## 2. Maven Dependencies

### Servlet + CDI Web Application (WAR)

Add `caleb-core` and `caleb-servlet` to your `pom.xml`:

```xml
<dependencies>
    <!-- Core CDI Extension & EJB 4.0 Lite runtime -->
    <dependency>
        <groupId>dev.thihup.caleb</groupId>
        <artifactId>caleb-core</artifactId>
        <version>4.0.0-SNAPSHOT</version>
    </dependency>

    <!-- Optional: bridges HttpServletRequest security & WEB-INF/ejb-jar.xml -->
    <dependency>
        <groupId>dev.thihup.caleb</groupId>
        <artifactId>caleb-servlet</artifactId>
        <version>4.0.0-SNAPSHOT</version>
    </dependency>
</dependencies>
```

### Standalone CDI SE Application (Weld SE or OpenWebBeans SE)

For non-Servlet environments (CLI tools, microservices, JUnit 5 tests), only `caleb-core` is required alongside a CDI SE implementation (`weld-se-core` or `openwebbeans-se`):

```xml
<dependencies>
    <dependency>
        <groupId>dev.thihup.caleb</groupId>
        <artifactId>caleb-core</artifactId>
        <version>4.0.0-SNAPSHOT</version>
    </dependency>

    <!-- Option A: Weld SE -->
    <dependency>
        <groupId>org.jboss.weld.se</groupId>
        <artifactId>weld-se-core</artifactId>
        <version>5.1.3.Final</version>
    </dependency>

    <!-- Option B: Apache OpenWebBeans SE -->
    <!--
    <dependency>
        <groupId>org.apache.openwebbeans</groupId>
        <artifactId>openwebbeans-se</artifactId>
        <version>4.0.3</version>
    </dependency>
    -->
</dependencies>
```

### Runnable Servlet Container Examples

Complete, tested embedded examples are included in `examples/`:

- **Apache Tomcat 10.1 + Weld:** `examples/tomcat` (Java 17+)
- **Eclipse Jetty 12 (EE10) + Weld:** `examples/jetty` (Java 17+)
- **Piranha 25.x + Weld:** `examples/piranha` (Java 21+, automatically enabled by Maven profile on JDK 21+)

---

## 3. CDI Discovery & `beans.xml`

CalEB registers itself automatically via `META-INF/services/jakarta.enterprise.inject.spi.Extension` (`dev.thihup.caleb.core.cdi.EjbLiteExtension`) and JPMS `provides jakarta.enterprise.inject.spi.Extension`.

### Important `beans.xml` Requirement

In CDI 4.0, bean discovery defaults to **annotated** mode (`bean-discovery-mode="annotated"`). Because `@Stateless`, `@Stateful`, and `@Singleton` are not CDI bean-defining annotations by themselves, make sure your application either:

- Uses `bean-discovery-mode="all"` in `META-INF/beans.xml` (or `WEB-INF/beans.xml`), **or**
- Explicitly registers your EJB classes when bootstrapping Weld SE (`SeContainerInitializer.addBeanClasses(...)`).

Example `WEB-INF/beans.xml` (or `META-INF/beans.xml`):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="https://jakarta.ee/xml/ns/jakartaee"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xsi:schemaLocation="https://jakarta.ee/xml/ns/jakartaee https://jakarta.ee/xml/ns/jakartaee/beans_4_0.xsd"
       version="4.0"
       bean-discovery-mode="all">
</beans>
```

### Weld SE Bootstrap Example

```java
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;

try (SeContainer container = SeContainerInitializer.newInstance().initialize()) {
    OrderService orders = container.select(OrderService.class).get();
    orders.placeOrder("SKU-42");
}
```

> **Note:** If you disable automatic extension discovery in Weld SE (`disableDiscovery()`), remember to register `EjbLiteExtension` and the EJB interceptors explicitly or use `SeContainerInitializer.newInstance().addExtensions(new EjbLiteExtension())`.

---

## 4. Servlet Container Integration (`caleb-servlet`)

CDI already manages request, session, and application scopes inside Servlet containers. `caleb-servlet` provides a minimal `@WebListener` (`ServletEjbBridgeListener`) that automatically bridges only the two Servlet-specific concerns:

1. **HTTP Security Context:** propagates `HttpServletRequest#getUserPrincipal()` and `HttpServletRequest#isUserInRole(String)` to `SessionContext#getCallerPrincipal()`, `SessionContext#isCallerInRole(String)`, and `@RolesAllowed`/`@DenyAll`/`@PermitAll`/`@RunAs`.
2. **Deployment Descriptor Discovery:** automatically loads `WEB-INF/ejb-jar.xml` in addition to `META-INF/ejb-jar.xml`.

Because `ServletEjbBridgeListener` is annotated with `@WebListener`, Servlet 6.0 containers discover it automatically when `caleb-servlet` is in `WEB-INF/lib`. No `web.xml` configuration is required (unless `metadata-complete="true"` is set, in which case declare `<listener><listener-class>dev.thihup.caleb.servlet.ServletEjbBridgeListener</listener-class></listener>`).

---

## 5. Java Module System (JPMS) Integration

All runtime modules ship with explicit `module-info.java` descriptors and matching `META-INF/services/*` entries so they work identically on `--module-path` and `--class-path`:

```java
module com.example.myapp {
    requires dev.thihup.caleb.core;
    // Optional: only if running inside a Servlet container
    // requires dev.thihup.caleb.servlet;

    // Open your EJB packages to Weld and CalEB for proxying & injection
    opens com.example.myapp.ejb to dev.thihup.caleb.core, weld.core.impl;
}
```

---

## 6. Writing & Injecting EJB Lite Beans

You can use standard Jakarta Enterprise Beans 4.0 Lite annotations and deployment descriptors (`META-INF/ejb-jar.xml` or `WEB-INF/ejb-jar.xml`):

- **Bean types:** `@Stateless`, `@Stateful` (`@Remove`, `@StatefulTimeout`, `@PrePassivate`, `@PostActivate`, `SessionSynchronization`), `@Singleton` (`@Startup`, `@DependsOn`, `@ConcurrencyManagement`, `@Lock`, `@AccessTimeout`)
- **Views & injection:** `@Local`, `@LocalBean`, no-interface view, `@EJB`, `@Resource` (`SessionContext`, `EJBContext`, `UserTransaction`, `TimerService`)
- **Transactions:** `@TransactionManagement` (CMT & BMT), `@TransactionAttribute`, `@ApplicationException(rollback, inherited)`
- **Asynchronous:** local `@Asynchronous` methods returning `void` or `Future<V>` (`AsyncResult<V>`)
- **Timers:** non-persistent `TimerService`, `@Timeout`, `@Schedule`, `@Schedules`
- **Security & Interceptors:** `@RolesAllowed`, `@PermitAll`, `@DenyAll`, `@DeclareRoles`, `@RunAs`, `@Interceptors`, `@AroundInvoke`, `@AroundTimeout`, `@ExcludeClassInterceptors`, `@ExcludeDefaultInterceptors`

Both `@EJB` and `@Inject` can be used to inject EJB views, and JNDI lookups (`java:global/...`, `java:app/...`, `java:module/...`, `java:comp/EJBContext`, `java:comp/UserTransaction`, `java:comp/env/...`) are available via `SessionContext#lookup(String)` or the configured `NamingProvider`.

---

## 7. Customizing Runtime Services via SPI

CalEB ships with lightweight, self-contained default providers (priority `0`). To integrate with an external JTA transaction manager (e.g., Narayana/Atomikos), a custom security framework, a container JNDI tree, a managed thread pool, or a persistent timer store, implement the corresponding SPI from `caleb-spi` with a higher `priority()` (e.g., `100`):

| SPI Interface (`caleb-spi`) | Default Provider (`priority = 0`) | Purpose |
| :--- | :--- | :--- |
| `TransactionProvider` | `LocalTransactionProvider` | Supplies `TransactionManager`, `UserTransaction`, and `TransactionSynchronizationRegistry` for CMT/BMT. |
| `SecurityContextProvider` | `ThreadLocalSecurityContextProvider` (`ServletSecurityContextProvider` has priority `50`) | Supplies caller `Principal`, role checks, `@RunAs`, and `@Asynchronous` context propagation. |
| `StatelessPoolProvider` | `DefaultStatelessPoolProvider` | Manages per-EJB `@Stateless` instance pools, concurrency isolation, and system-exception discard without `@PreDestroy`. |
| `NamingProvider` | `InMemoryNamingProvider` | Backs `java:global`, `java:app`, `java:module`, `java:comp` bindings (with per-bean `java:comp/env` isolation) and `EJBContext#lookup`. |
| `AsyncExecutorProvider` | `DefaultAsyncExecutorProvider` | Supplies the `ExecutorService` for local `@Asynchronous` calls. |
| `TimerStoreProvider` | `InMemoryTimerStoreProvider` | Supplies the `ScheduledExecutorService` and controls persistent timer support (`supportsPersistentTimers()`). |
| `DeploymentDescriptorProvider` | `MetaInfDescriptorProvider` (`WebInfDescriptorProvider` has priority `50`) | Discovers `ejb-jar.xml` streams. |

### Tuning `@Stateless` Pooling & `@Stateful` Eviction

The default `DefaultStatelessPoolProvider` uses an elastic pool (`maxSize = 32`, `strictPooling = false`): it keeps up to `maxSize` warm instances per `@Stateless` EJB and creates temporary instances during traffic spikes (destroying excess instances on release). You can tune it via JVM system properties or replace it completely via `StatelessPoolProvider`:

| System Property | Default | Description |
| :--- | :--- | :--- |
| `dev.thihup.caleb.stateless.pool.maxSize` | `32` | Maximum pooled instances retained per `@Stateless` bean (`0` = unbounded). |
| `dev.thihup.caleb.stateless.pool.strictPooling` | `false` | When `true`, blocks incoming threads once `maxSize` instances are active (like WildFly `strict-max-pool` / TomEE `StrictPooling=true`). |
| `dev.thihup.caleb.stateless.pool.borrowTimeoutMs` | `5000` | Wait timeout in milliseconds when `strictPooling=true` before throwing `ConcurrentAccessTimeoutException` (`< 0` = wait indefinitely). |
| `dev.thihup.caleb.stateful.evictionIntervalMs` | `100` | Background sweep interval in milliseconds for evicting expired `@StatefulTimeout` instances. |

### Registering a Custom SPI Provider

1. **Classpath (`META-INF/services`):** create `META-INF/services/dev.thihup.caleb.spi.<InterfaceName>` containing your implementation class name.
2. **JPMS (`module-info.java`):** also declare:
   ```java
   provides dev.thihup.caleb.spi.TransactionProvider
       with com.example.jta.NarayanaTransactionProvider;
   ```

### Integrating with JTA & Jakarta Persistence (JPA)

The default `LocalTransactionProvider` implements full local JTA semantics (`TransactionManager`, `UserTransaction`, `TransactionSynchronizationRegistry`, including `registerSynchronization` and `registerInterposedSynchronization`).

For **JPA / JDBC / XA** workloads:
- **Option A (Real JTA/XA manager):** provide a `TransactionProvider` backed by a JTA implementation such as Narayana or Atomikos, and configure your JPA provider (`hibernate.transaction.jta.platform` / `JTA` persistence unit) and DataSource to enlist with that same `TransactionManager`.
- **Option B (Lightweight single-resource JTA with `LocalTransactionProvider`):** enlist your `DataSource` / `EntityManager` via `Transaction#registerSynchronization` and `TransactionSynchronizationRegistry#registerInterposedSynchronization` (see `TckPersistenceManager` and `TckJtaDataSource` in `caleb-tck` for a complete reference implementation).

---

## 8. Specification Compliance

CalEB targets **Jakarta Enterprise Beans 4.0 Lite** (Chapter 22 of the Jakarta Enterprise Beans 4.0 Core Specification) and has been verified against:

- **Jakarta Enterprise Beans 4.0 Lite TCK:** **92/92** official servlet suites (**563/563 tests passing**).
- **Jakarta CDI 4.0 TCK (Enterprise Integration):** **99/99** tests passing.
- **Multi-container test suite:** executed on **Weld SE** (`--module-path` and `--class-path`), **Apache OpenWebBeans 4.x**, **Tomcat 10.1**, **Jetty 12**, and **Piranha 25.x**.
