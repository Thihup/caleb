# CalEB (`dev.thihup.caleb`)

**CalEB** is a lightweight, self-contained, CDI-based implementation of **Jakarta Enterprise Beans 4.0 Lite** targeting **Java 17+** and **JPMS (Java Modules)**.

Drop it into **Apache Tomcat**, **Eclipse Jetty 12**, **Piranha**, **Undertow**, or standalone **Weld SE / Apache OpenWebBeans** to run standard `@Stateless`, `@Stateful`, and `@Singleton` EJBs without a full Jakarta EE application server.

- **100% EJB 4.0 Lite TCK compliant:** **92/92 suites (563/563 tests)** passing across all `ejb30.lite.*` and `ejb32.lite.timer` categories.
- **CDI 4.0 TCK Enterprise verified:** **99/99** CDI-EJB integration tests passing.
- **Multi-container & JPMS ready:** Tested on **Weld SE** (`--module-path` & `--class-path`), **Apache OpenWebBeans 4.x**, **Tomcat 10.1**, **Jetty 12**, and **Piranha 25.x**.
- **Pluggable by design:** 7 SPIs with lightweight in-memory defaults — swap in your own JTA/XA manager, security realm, JNDI tree, executor, timer store, or stateless pool via `ServiceLoader`.

---

## Quick Start (Drop-in Integration)

### 1. Add Maven Dependencies

**Servlet + CDI Web Application (Tomcat, Jetty, Piranha, Undertow):**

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

**Standalone CDI SE (Weld SE or Apache OpenWebBeans SE):** only `caleb-core` is needed alongside `weld-se-core` or `openwebbeans-se`.

### 2. Enable CDI Discovery (`beans.xml`)

Place `META-INF/beans.xml` (or `WEB-INF/beans.xml`) with `bean-discovery-mode="all"` so CDI discovers `@Stateless`, `@Stateful`, and `@Singleton` beans automatically:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="https://jakarta.ee/xml/ns/jakartaee"
       version="4.0"
       bean-discovery-mode="all"/>
```

### 3. Write & Inject Standard EJBs

```java
@Stateless
public class OrderService {

    @Resource
    SessionContext ctx;

    @TransactionAttribute(TransactionAttributeType.REQUIRED)
    public String placeOrder(String sku) {
        return "Ordered " + sku + " by " + ctx.getCallerPrincipal().getName();
    }
}
```

Inject it anywhere in your Servlets, REST resources, or CDI beans using `@EJB` or `@Inject` — or bootstrap in standalone CDI SE:

```java
try (SeContainer container = SeContainerInitializer.newInstance().initialize()) {
    OrderService orders = container.select(OrderService.class).get();
    System.out.println(orders.placeOrder("SKU-42"));
}
```

> **Full Integration Guide:** See [INTEGRATION.md](INTEGRATION.md) for JPMS `module-info.java` setup, `@Stateless` pool tuning, JTA/JPA integration, Servlet security bridging, and custom SPI providers.
>
> **Runnable Examples:** Check out [`examples/tomcat`](examples/tomcat), [`examples/jetty`](examples/jetty), and [`examples/piranha`](examples/piranha).

---

## Supported Features (Jakarta Enterprise Beans 4.0 Lite)

| Area | Capabilities |
| :--- | :--- |
| **Session Beans** | `@Stateless` (single-threaded instance pooling + system-exception discard without `@PreDestroy`), `@Stateful` (`@Remove`, `@StatefulTimeout` background eviction, `@PrePassivate`/`@PostActivate`, `SessionSynchronization`), `@Singleton` (`@Startup`, `@DependsOn` forward init & reverse `@PreDestroy`, CMC `@Lock(READ\|WRITE)` with `IllegalLoopbackException`, `@AccessTimeout`). |
| **Views & JNDI** | `@Local`, `@LocalBean`, no-interface views, `@EJB` & `@Resource` injection, `java:global`, `java:app`, `java:module`, `java:comp` (with per-bean `java:comp/env` isolation). |
| **Transactions** | CMT (`REQUIRED`, `REQUIRES_NEW`, `MANDATORY`, `SUPPORTS`, `NOT_SUPPORTED`, `NEVER`), BMT (`UserTransaction`), `@ApplicationException(rollback, inherited)`, `TransactionSynchronizationRegistry`. |
| **Asynchronous & Timers** | Local `@Asynchronous` (`void` / `Future<V>` / `AsyncResult<V>`, security & view propagation, `wasCancelCalled()`), non-persistent `TimerService`, `@Timeout`, `@Schedule` / `@Schedules`. |
| **Security & Interceptors** | `@RolesAllowed`, `@PermitAll`, `@DenyAll`, `@DeclareRoles`, `@RunAs`, `<security-role-ref>`, `@Interceptors`, `@AroundInvoke`, `@AroundTimeout`, `@AroundConstruct`, `@ExcludeClassInterceptors`, `@ExcludeDefaultInterceptors`, `META-INF/ejb-jar.xml` & `WEB-INF/ejb-jar.xml`. |
| **Pluggable SPIs** | `TransactionProvider`, `SecurityContextProvider`, `StatelessPoolProvider`, `TimerStoreProvider`, `NamingProvider`, `AsyncExecutorProvider`, `DeploymentDescriptorProvider`. |

---

## Modules

- `caleb-spi`: Pluggable Service Provider Interfaces and priority-ordered `SpiLoader`.
- `caleb-core`: Core CDI `Extension` (`EjbLiteExtension`), metadata scanner, lifecycle/pooling/concurrency/TX/async/security/XML interceptors, timers, and default SPI providers.
- `caleb-servlet`: Optional thin `@WebListener` bridging Servlet `HttpServletRequest` security principal/roles and `WEB-INF/ejb-jar.xml` discovery.
- `caleb-tests`: JUnit 5 suite executed against **Weld SE** on both `--module-path` and `--class-path`.
- `caleb-tests-owb`: Shared JUnit 5 suite executed against **Apache OpenWebBeans 4.x**.
- `examples/tomcat`: Embedded Apache Tomcat 10.1 + Weld Servlet integration example & test.
- `examples/jetty`: Embedded Eclipse Jetty 12 (EE10) + Weld Servlet integration example & test.
- `examples/piranha`: Embedded Piranha 25.x + Weld integration example & test (automatically activated on **Java 21+**).
- `caleb-tck`: Official EJB 4.0 Lite TCK harness module (`-Ptck`).
- `caleb-tck-cdi`: Official CDI 4.0 TCK enterprise integration harness module (`-Ptck-cdi`).

---

## Building & Testing

```powershell
# Full build + Weld (module-path & class-path) + OpenWebBeans + Tomcat/Jetty/Piranha examples
mvn --no-transfer-progress clean verify

# CDI 4.0 TCK enterprise integration suite (99/99)
mvn --no-transfer-progress -Ptck-cdi -pl caleb-tck-cdi -am test

# Official Jakarta Enterprise Beans 4.0 Lite TCK sweep (92 suites, 563 tests)
mvn --no-transfer-progress -Ptck -pl caleb-tck -am test "-Dtest=com.sun.ts.tests.ejb30.lite.**.*EjbliteservletTest,com.sun.ts.tests.ejb32.lite.**.*EjbliteservletTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

See [AGENTS.md](AGENTS.md) for the full architecture and EJB 4.0 Lite → 4.1 Lite roadmap.
