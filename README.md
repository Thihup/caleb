# Jakarta Beans Lite (`dev.thihup.ejb`)

Self-contained, CDI-based implementation of **Jakarta Enterprise Beans 4.0 Lite**, targeting **Java 17+**, **JPMS (Java Modules)**, and embeddable in any Jakarta Servlet + CDI container (Tomcat/Jetty/Undertow/Piranha + Weld) or standalone Weld SE.

## Modules

- `dev.thihup.ejb.spi`: Service Provider Interfaces (`TransactionProvider`, `SecurityContextProvider`, `TimerStoreProvider`, `NamingProvider`, `AsyncExecutorProvider`, `DeploymentDescriptorProvider`).
- `dev.thihup.ejb.core`: Core CDI `Extension`, metadata scanning, `@Stateless`/`@Singleton`/`@Startup`/`@DependsOn`, `@Lock`/`@AccessTimeout`, `SessionContext`, and lightweight default SPI providers.
- `dev.thihup.ejb.servlet`: Optional thin `@WebListener` bridging Servlet `HttpServletRequest` security principal/roles and `WEB-INF/ejb-jar.xml` discovery.
- `dev.thihup.ejb.tests`: Unit and Weld SE integration tests executed on both `--module-path` and `--class-path`.
- `dev.thihup.ejb.tck`: TCK harness module (activated via `-Ptck`).

## Building

```powershell
mvn --no-transfer-progress clean verify
```

See [AGENTS.md](AGENTS.md) for the full architecture and EJB 4.0 Lite → 4.1 Lite roadmap.
