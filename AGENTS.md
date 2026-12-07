# AGENTS.md — CalEB (Jakarta Enterprise Beans Lite, `dev.thihup.caleb`)

This file captures the architecture, invariants, build/test commands, and the full phased roadmap for **CalEB**, a self-contained, CDI-based implementation of **Jakarta Enterprise Beans 4.0 Lite** (targeting Java 17 and JPMS), designed to be dropped into any Jakarta Servlet + CDI container (or Weld SE).

---

## 1. Architecture & Module Boundaries

| Module | Artifact ID | JPMS Module Name | Responsibility |
| :--- | :--- | :--- | :--- |
| `caleb-spi` | `caleb-spi` | `dev.thihup.caleb.spi` | Pluggable SPIs (`TransactionProvider`, `SecurityContextProvider`, `StatelessPoolProvider`, `TimerStoreProvider`, `NamingProvider`, `AsyncExecutorProvider`, `DeploymentDescriptorProvider`) + priority-ordered `SpiLoader`. |
| `caleb-core` | `caleb-core` | `dev.thihup.caleb.core` | CDI `Extension` (`EjbLiteExtension`), metadata scanner, invocation context/SessionContext, stateless pooling, concurrency/TX/async/security interceptors, and self-contained default SPI providers. |
| `caleb-servlet` | `caleb-servlet` | `dev.thihup.caleb.servlet` | Optional minimal bridge (`ServletEjbBridgeListener`) ONLY for what leaks across Servlet <-> EJB boundaries: HTTP request caller `Principal` / `isCallerInRole`, and `WEB-INF/ejb-jar.xml` discovery. |
| `caleb-tests` | `caleb-tests` | *(tests)* | JUnit 5 tests executed against **Weld SE** in **both** `--module-path` (`default-test`) and `--class-path` (`class-path`) modes. |
| `caleb-tests-owb` | `caleb-tests-owb` | *(tests)* | Shared test suite executed against **Apache OpenWebBeans 4.0.x**. |
| `caleb-tck` | `caleb-tck` | *(tests, `-Ptck`)* | EJB 4.0 Lite TCK verification harness & signature checks. Excluded from Maven Central deploy. |
| `caleb-tck-cdi` | `caleb-tck-cdi` | *(tests, `-Ptck-cdi`)* | CDI 4.0 TCK enterprise integration verification harness (99/99 passing). Excluded from Maven Central deploy. |

### Key Design Principles
1. **CDI-first Runtime:** Rather than reimplementing proxying, DI, `@PostConstruct`/`@PreDestroy`, or `@Interceptor` binding, EJB Lite beans are registered and adapted as CDI beans via `EjbLiteExtension`.
2. **Official API Artifact:** Uses `jakarta.ejb:jakarta.ejb-api:4.0.1` directly (not a forked API JAR).
3. **Self-Contained & Extensible via SPI:** Default in-memory/ThreadLocal providers ship in `caleb-core`. Containers or future modules (e.g., an optional Narayana JTA adapter or EJB 4.0 Full persistent timer store) override them cleanly via `ServiceLoader` (`priority()`).
4. **Servlet Scope Boundary:** CDI already handles request/session/application scopes inside Servlet containers. `caleb-servlet` intentionally touches **only** `HttpServletRequest` security context (`getUserPrincipal` / `isUserInRole`) and `WEB-INF/ejb-jar.xml`.
5. **Dual JPMS + Classpath Compatibility:** Every `provides` / `uses` in `module-info.java` MUST also have its matching `META-INF/services/<Interface>` file in `src/main/resources`.

---

## 2. Build, Test, Coverage & Release Commands

> **Windows PowerShell note:** Use `;` instead of `&&` when chaining commands.

- **Build & Test (module-path + class-path):**
  ```powershell
  mvn --no-transfer-progress clean verify
  ```
  *(On pre-release JDKs such as JDK 26+ if preview/unsafe flags are needed: `-Dsurefire.extraArgLine=--enable-preview`)*
- **JaCoCo Coverage Report:**
  ```powershell
  mvn --no-transfer-progress test -Pcoverage ; mvn jacoco:report@report -Pcoverage -pl caleb-spi,caleb-core,caleb-servlet
  ```
- **TCK Profile (Official EJB 4.0 Lite TCK via embedded Arquillian):**
  ```powershell
  mvn --no-transfer-progress -Ptck -pl caleb-tck -am test "-Dtest=com.sun.ts.tests.ejb30.lite.**.*EjbliteservletTest,com.sun.ts.tests.ejb32.lite.**.*EjbliteservletTest" "-Dsurefire.failIfNoSpecifiedTests=false"
  ```
  - Verified initial 5-suite batch (38/38 passed): `ejb30.lite.appexception.singleton.annotated` (15), `ejb30.lite.basic.singleton` (7), `ejb30.lite.basic.stateful` (7), `ejb30.lite.basic.stateless` (7), `ejb32.lite.timer.basic.concurrency` (2).
- **Maven Central Dry-Run:**
  ```powershell
  mvn --no-transfer-progress --batch-mode verify -P release
  ```

---

## 3. Jakarta Enterprise Beans 4.0 Lite → 4.1 Lite Roadmap

Spec baseline: [Jakarta Enterprise Beans 4.0 Core Spec](https://jakarta.ee/specifications/enterprise-beans/4.0/jakarta-enterprise-beans-spec-core-4.0.html) (Chapter 22: EJB Lite).

### Phase 1: Foundation, CDI Discovery, Singletons & Concurrency *(Implemented in Bootstrap)*
- [x] Multi-module Maven build, Java 17 release target, `-Xlint:all -Werror`, JPMS `module-info.java` + `META-INF/services`.
- [x] SPI layer (`TransactionProvider`, `SecurityContextProvider`, `StatelessPoolProvider`, `TimerStoreProvider`, `NamingProvider`, `AsyncExecutorProvider`, `DeploymentDescriptorProvider`, `SpiLoader`).
- [x] `EjbLiteExtension`: detects `@Stateless`, `@Stateful`, `@Singleton`; assigns CDI scopes (`@Singleton` -> `@ApplicationScoped`, `@Stateless` pooled via `EjbStatelessPoolInterceptor` + `StatelessInstanceManager`, `@Stateful` -> `@Dependent`); adds `@EjbManaged`; rejects `@Remote` in Lite mode.
- [x] `@Startup` + `@DependsOn` topological ordering, circular dependency detection (`DeploymentException`), and reverse-order `@PreDestroy` on shutdown.
- [x] Container-Managed Concurrency for `@Singleton` (`@ConcurrencyManagement(CONTAINER)`, `@Lock(READ|WRITE)`, `IllegalLoopbackException` on `READ` -> `WRITE` upgrade, `@AccessTimeout(0|>0|-1)` -> `ConcurrentAccessException` / `ConcurrentAccessTimeoutException`) in `EjbConcurrencyInterceptor`.
- [x] `SessionContext` / `EJBContext` CDI producer (`getCallerPrincipal`, `isCallerInRole`, `getRollbackOnly`, `setRollbackOnly`, `lookup`, `getBusinessObject`, `getInvokedBusinessInterface`, `wasCancelCalled` stub).
- [x] Servlet thin bridge (`ServletEjbBridgeListener`, `ServletSecurityContextProvider`, `WebInfDescriptorProvider`).

### Phase 2: `@Stateful` Lifecycle & Concurrency (Spec Chapters 4.3, 4.6, 4.7) *(Implemented)*
- [x] Passivation callbacks (`@PrePassivate`, `@PostActivate`) and `passivationCapable` metadata/validation via `StatefulInstanceManager`.
- [x] `@Remove(retainIfException = false|true)` interceptor behavior to destroy stateful instances upon normal completion (or when `retainIfException=false` on application exception, and discard without `@PreDestroy` on system exceptions).
- [x] `@StatefulTimeout` tracking, active background eviction, and lazy expiration (`NoSuchEJBException` when expired or removed).
- [x] Per-instance serialized access for `@Stateful` with `@AccessTimeout` (throw `ConcurrentAccessException` or `ConcurrentAccessTimeoutException`).
- [x] `jakarta.ejb.SessionSynchronization` (`afterBegin`, `beforeCompletion`, `afterCompletion`) and `@AfterBegin`/`@BeforeCompletion`/`@AfterCompletion` integration with `TransactionSynchronizationRegistry` (and BMT validation).

### Phase 3: Views, `@EJB` Injection & JNDI Namespaces (Spec Chapters 4.9, 16.5) *(Implemented)*
- [x] Business interface discovery (`@Local`, `implements` rules per Spec 4.9.7, `@LocalBean` no-interface view).
- [x] CDI bean typing & `@EjbName` qualifier + `EjbViewProxy` disambiguation when a bean exposes `@Local` interfaces vs no-interface view (`getBusinessObject(Class<T>)`, `getInvokedBusinessInterface()`).
- [x] `@EJB` and `@Resource` field/setter injection support (`beanName`, `beanInterface`, `lookup`, `SessionContext`, `EJBContext`, `UserTransaction`), including missing/ambiguity checks.
- [x] Standard JNDI names registered via `NamingProvider` + `NamingReference`: `java:global/...`, `java:app/...`, `java:module/...`, `java:comp/EJBContext`, `java:comp/UserTransaction`, `java:comp/env/...`.

### Phase 4: Transactions — CMT & BMT (Spec Chapter 13) *(Implemented)*
- [x] `EjbTransactionInterceptor`: `@TransactionManagement(CONTAINER | BEAN)` and `@TransactionAttribute(REQUIRED | REQUIRES_NEW | MANDATORY | SUPPORTS | NOT_SUPPORTED | NEVER)` at class and method level.
- [x] Exception classification:
  - System exceptions (`RuntimeException`/`RemoteException` unless annotated `@ApplicationException`) -> mark TX rollback-only / rollback, wrap in `EJBException` or `EJBTransactionRolledbackException` (`@Stateful` discard handled with `EjbStatefulInterceptor`).
  - Application exceptions (checked or `@ApplicationException(rollback=...)` including `inherited`) -> honor `rollback` attribute and preserve bean instance.
- [x] BMT (`TransactionManagementType.BEAN`) enforcement: forbid `setRollbackOnly`/`getRollbackOnly` in BMT and `getUserTransaction` in CMT (`IllegalStateException`), validate stateless/singleton BMT TX completion before method exit, allow stateful BMT TX across calls.
- [ ] Optional `caleb-jta-narayana` adapter module implementing `TransactionProvider` for real XA/JTA production deployments.

### Phase 5: Local `@Asynchronous` Invocations (Spec Section 4.5) *(Implemented)*
- [x] `EjbAsyncInterceptor`: intercept `@Asynchronous` class/method invocations returning `void` or `Future<V>` (`AsyncResult<V>`), validating return types at deployment.
- [x] Execute on `AsyncExecutorProvider`, propagate security caller identity (`SecurityContextProvider.captureContext()`), do **not** propagate caller transaction, activate synthetic CDI `RequestScoped` context during execution (`RequestContextController`).
- [x] Propagate `Future.cancel(mayInterruptIfRunning)` to `SessionContext.wasCancelCalled()` (rejecting `wasCancelCalled()` outside `@Asynchronous` with `IllegalStateException`).

### Phase 6: Non-Persistent Timer Service (Spec Chapter 18) *(Implemented)*
- [x] `TimerService` & `Timer` & `TimerHandle` implementation backed by `TimerStoreProvider` (non-persistent only in EJB Lite; `isPersistent() == false`, reject persistent timer creation with `EJBException` / `IllegalStateException` per Lite rules).
- [x] `@Timeout` callback discovery and invocation (`Timer` optional parameter), `@Schedule` / `@Schedules` automatic calendar-based timer registration during startup.
- [x] Full `ScheduleExpression` parser/evaluator (ranges, lists, increments, day-of-week, `Last`, `1st Mon`, timezone).
- [x] Transaction-aware timer creation/cancellation (`TransactionSynchronization`) and automatic `@Timeout` TX semantics (`REQUIRED` / `REQUIRES_NEW` / `NOT_SUPPORTED`).

### Phase 7: Security, EJB Interceptors & Deployment Descriptor `ejb-jar.xml` (Spec Chapters 12, 17, 19) *(Implemented)*
- [x] `EjbSecurityInterceptor`: `@RolesAllowed`, `@PermitAll`, `@DenyAll`, `@DeclareRoles`, `@RunAs` (using `SecurityContextProvider.pushRunAs`).
- [x] Interceptor ordering & `@AroundTimeout`, `@ExcludeClassInterceptors`, `@ExcludeDefaultInterceptors`.
- [x] XML StAX/DOM parser for `META-INF/ejb-jar.xml` and `WEB-INF/ejb-jar.xml` (via `DeploymentDescriptorProvider`) overriding/augmenting annotations (`assembly-descriptor`, `container-transaction`, `method-permission`, `exclude-list`, `application-exception`, `interceptor-binding`).

### Phase 8: EJB 4.0 Lite TCK Certification & EJB 4.1 Upgrade *(In Progress)*
- [x] Integrate official Jakarta Enterprise Beans 4.0 TCK (`jakarta.tck:ejb30:11.0.3` / `jakarta.tck:ejb32:11.0.3`) in `caleb-tck` via embedded Arquillian (`CalebContainer` + `javatest` protocol).
- [x] Run full EJB 4.0 Lite TCK sweep (`*EjbliteservletTest`) and resolve all remaining spec edge cases (**92/92 suites, 563/563 tests passing**).
- [ ] Create EJB 4.1 Lite milestone/branch (upgrade to `jakarta.ejb:jakarta.ejb-api:4.1.x`, CDI 4.1, remove any remaining `SecurityManager` wording/assumptions, target Java 17/21 baseline per Jakarta EE 12).

---

## 4. Coding Rules & Invariants
- **Strict Compiler Checks:** Parent POM enforces `-Xlint:all -Werror` on `--release 17`. Never leave unused imports, raw types, or unchecked warnings.
- **No Reflection Leakage:** Prefer CDI metadata (`AnnotatedType`, `BeanManager`), `MethodHandles`, or `ServiceLoader`.
- **Clean Cleanup:** Any `ThreadLocal` (`EjbInvocationContext`, `ThreadLocalSecurityContextProvider`, `ServletEjbBridgeListener`) MUST use `try/finally` removal to guarantee zero leaks across pooled Servlet/executor threads.
