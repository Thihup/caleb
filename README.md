# CalEB (`dev.thihup.caleb`)

Self-contained, CDI-based implementation of **Jakarta Enterprise Beans 4.0 Lite**, targeting **Java 17+**, **JPMS (Java Modules)**, and embeddable in any Jakarta Servlet + CDI container (Tomcat/Jetty/Undertow/Piranha + Weld or OpenWebBeans) or standalone CDI SE.

## Modules

- `caleb-spi`: Service Provider Interfaces (`TransactionProvider`, `SecurityContextProvider`, `TimerStoreProvider`, `NamingProvider`, `AsyncExecutorProvider`, `DeploymentDescriptorProvider`).
- `caleb-core`: Core CDI `Extension`, metadata scanning, `@Stateless`/`@Singleton`/`@Startup`/`@DependsOn`, `@Lock`/`@AccessTimeout`, `SessionContext`, and lightweight default SPI providers.
- `caleb-servlet`: Optional thin `@WebListener` bridging Servlet `HttpServletRequest` security principal/roles and `WEB-INF/ejb-jar.xml` discovery.
- `caleb-tests`: Unit and Weld SE integration tests executed on both `--module-path` and `--class-path`.
- `caleb-tests-owb`: Full test suite validated against **Apache OpenWebBeans 4.x** SE.
- `examples/tomcat`: Embedded Apache Tomcat 10.1 + Weld Servlet integration example & test.
- `examples/jetty`: Embedded Eclipse Jetty 12 (EE10) + Weld Servlet integration example & test.
- `examples/piranha`: Embedded Piranha 25.x + Weld integration example & test (automatically activated on **Java 21+**).
- `caleb-tck`: EJB 4.0 Lite TCK harness module (activated via `-Ptck`).
- `caleb-tck-cdi`: CDI 4.0 TCK enterprise integration harness module (activated via `-Ptck-cdi`).

## Integration Guide

See [INTEGRATION.md](INTEGRATION.md) for how to integrate CalEB into Servlet + CDI applications, Weld SE, JPMS modules, and custom JTA/JPA/Security/JNDI environments.

## Building & Testing

```powershell
mvn --no-transfer-progress clean verify
```

### TCK Compliance

Verified against **100% of the official Jakarta Enterprise Beans 4.0 Lite TCK** (all 16 categories of `ejb30.lite.*` + `ejb32.lite.timer`) and **99/99 CDI 4.0 TCK enterprise integration tests**.

See [AGENTS.md](AGENTS.md) for the full architecture and EJB 4.0 Lite → 4.1 Lite roadmap.
