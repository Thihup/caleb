package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.sql.DataSourceDefinition;
import jakarta.annotation.sql.DataSourceDefinitions;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.NoResultException;
import jakarta.persistence.NonUniqueResultException;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.PersistenceUnit;
import jakarta.persistence.QueryTimeoutException;
import jakarta.persistence.SharedCacheMode;
import jakarta.persistence.TransactionRequiredException;
import jakarta.persistence.ValidationMode;
import jakarta.persistence.spi.ClassTransformer;
import jakarta.persistence.spi.PersistenceUnitInfo;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.UserTransaction;
import org.hibernate.engine.transaction.jta.platform.internal.AbstractJtaPlatform;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.naming.NamingException;
import javax.sql.DataSource;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.io.Serial;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Manages Hibernate ORM + H2 {@link EntityManagerFactory} instances, container-managed
 * transaction-scoped {@link EntityManager} proxies, and {@code @DataSourceDefinition} / XML
 * {@code <data-source>} JNDI bindings for TCK deployments.
 */
final class TckPersistenceManager {

    private static final Set<String> TX_REQUIRED_EM_METHODS = Set.of(
            "persist", "merge", "remove", "flush", "refresh", "lock", "joinTransaction"
    );

    record PersistenceUnitSpec(
            String name,
            boolean jta,
            String jtaDataSource,
            String nonJtaDataSource,
            List<String> managedClasses
    ) {
    }

    private final List<PersistenceUnitSpec> persistenceUnits;
    private final Set<Class<?>> archiveClasses;
    private final EjbJarDescriptor xmlDescriptor;
    private final ClassLoader classLoader;
    private final String deploymentDbSuffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);

    private volatile TransactionProvider transactionProvider;
    private volatile NamingProvider namingProvider;
    private final Map<String, EntityManagerFactory> emfs = new LinkedHashMap<>();
    private final Map<String, EntityManager> emProxies = new LinkedHashMap<>();
    private final Set<String> boundDataSources = new LinkedHashSet<>();
    private volatile boolean initialized;

    TckPersistenceManager(List<PersistenceUnitSpec> persistenceUnits,
                          Set<Class<?>> archiveClasses,
                          EjbJarDescriptor xmlDescriptor,
                          ClassLoader classLoader) {
        this.persistenceUnits = List.copyOf(persistenceUnits);
        this.archiveClasses = Set.copyOf(archiveClasses);
        this.xmlDescriptor = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
        this.classLoader = classLoader;
    }

    static List<PersistenceUnitSpec> parsePersistenceXml(InputStream stream) {
        List<PersistenceUnitSpec> result = new ArrayList<>();
        try (InputStream in = stream) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder().parse(in);
            Element root = doc.getDocumentElement();
            if (root == null) {
                return result;
            }
            for (Element puEl : childElements(root, "persistence-unit")) {
                String name = puEl.getAttribute("name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                String txTypeRaw = puEl.getAttribute("transaction-type");
                boolean isJta = !"RESOURCE_LOCAL".equalsIgnoreCase(txTypeRaw);
                String jtaDs = childText(puEl, "jta-data-source");
                String nonJtaDs = childText(puEl, "non-jta-data-source");
                List<String> classes = new ArrayList<>();
                for (Element clsEl : childElements(puEl, "class")) {
                    String txt = clsEl.getTextContent();
                    if (txt != null && !txt.isBlank()) {
                        classes.add(txt.trim());
                    }
                }
                result.add(new PersistenceUnitSpec(name.trim(), isJta, jtaDs, nonJtaDs, classes));
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse persistence.xml", ex);
        }
        return result;
    }

    synchronized void initialize(NamingProvider namingProvider, TransactionProvider transactionProvider) {
        if (initialized) {
            return;
        }
        this.namingProvider = namingProvider;
        this.transactionProvider = transactionProvider;
        bindDataSources(archiveClasses);
        initializePersistenceUnits();
        this.initialized = true;
    }

    synchronized void bindDataSourcesFromClass(Class<?> extraClass) {
        if (extraClass == null || namingProvider == null) {
            return;
        }
        bindDataSources(Set.of(extraClass));
    }

    private void bindDataSources(Set<Class<?>> classesToScan) {
        Map<String, DsConfig> definitions = new LinkedHashMap<>();

        for (Class<?> cls : classesToScan) {
            collectDataSourceAnnotations(cls, definitions);
        }
        // XML <data-source> overrides annotation definitions with the same normalized JNDI name
        for (EjbJarDescriptor.DataSourceXml xmlDs : xmlDescriptor.webDataSources()) {
            mergeXmlDataSource(xmlDs, definitions);
        }
        for (EjbJarDescriptor.SessionBeanXml sb : xmlDescriptor.sessionBeans()) {
            for (EjbJarDescriptor.DataSourceXml xmlDs : sb.dataSources()) {
                mergeXmlDataSource(xmlDs, definitions);
            }
        }

        for (DsConfig cfg : definitions.values()) {
            if (!boundDataSources.add(cfg.jndiName)) {
                continue;
            }
            if (isUnoverriddenInvalidClassName(cfg.className)) {
                continue;
            }
            DataSource ds = new TckJtaDataSource(
                    cfg.jndiName,
                    "ds_" + deploymentDbSuffix + "_" + cfg.jndiName,
                    transactionProvider,
                    cfg.transactional
            );
            try {
                namingProvider.bind(cfg.jndiName, ds);
            } catch (NamingException ex) {
                throw new IllegalStateException("Failed to bind DataSource " + cfg.jndiName, ex);
            }
        }
    }

    private static void collectDataSourceAnnotations(Class<?> cls, Map<String, DsConfig> definitions) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            DataSourceDefinitions plural = c.getDeclaredAnnotation(DataSourceDefinitions.class);
            if (plural != null) {
                for (DataSourceDefinition dsd : plural.value()) {
                    putAnnotationDataSource(dsd, definitions);
                }
            }
            DataSourceDefinition single = c.getDeclaredAnnotation(DataSourceDefinition.class);
            if (single != null) {
                putAnnotationDataSource(single, definitions);
            }
        }
    }

    private static void putAnnotationDataSource(DataSourceDefinition dsd, Map<String, DsConfig> definitions) {
        String jndiName = normalizeJndiName(dsd.name());
        definitions.putIfAbsent(jndiName, new DsConfig(jndiName, dsd.className(), dsd.transactional()));
    }

    private static void mergeXmlDataSource(EjbJarDescriptor.DataSourceXml xml, Map<String, DsConfig> definitions) {
        String jndiName = normalizeJndiName(xml.name());
        DsConfig prev = definitions.get(jndiName);
        String className = xml.className() != null ? xml.className() : (prev != null ? prev.className : null);
        boolean transactional = xml.transactional() != null
                ? xml.transactional()
                : (prev == null || prev.transactional);
        definitions.put(jndiName, new DsConfig(jndiName, className, transactional));
    }

    private static String normalizeJndiName(String name) {
        String trimmed = name.trim();
        return trimmed.startsWith("java:") ? trimmed : "java:comp/env/" + trimmed;
    }

    private static boolean isUnoverriddenInvalidClassName(String className) {
        return className != null && !className.isBlank() && className.equals("jdbc.ClientDataSource");
    }

    private void initializePersistenceUnits() {
        if (persistenceUnits.isEmpty()) {
            return;
        }
        Set<String> discoveredEntities = new LinkedHashSet<>();
        for (Class<?> cls : archiveClasses) {
            if (cls.isAnnotationPresent(Entity.class)) {
                discoveredEntities.add(cls.getName());
            }
        }

        HibernatePersistenceProvider provider = new HibernatePersistenceProvider();
        for (PersistenceUnitSpec spec : persistenceUnits) {
            Set<String> managed = new LinkedHashSet<>(spec.managedClasses());
            managed.addAll(discoveredEntities);

            String dsJndi = spec.jtaDataSource() != null ? spec.jtaDataSource() : spec.nonJtaDataSource();
            boolean isJta = spec.jta();
            TckJtaDataSource dataSource = new TckJtaDataSource(
                    dsJndi != null ? dsJndi : spec.name(),
                    "pu_" + deploymentDbSuffix + "_" + spec.name(),
                    transactionProvider,
                    isJta
            );
            if (dsJndi != null && !dsJndi.isBlank() && namingProvider != null) {
                try {
                    namingProvider.bind(dsJndi, dataSource);
                } catch (NamingException ignored) {
                    // Best-effort JNDI binding of persistence DataSource
                }
            }

            PersistenceUnitInfo pui = new SimplePersistenceUnitInfo(
                    spec.name(),
                    isJta,
                    isJta ? dataSource : null,
                    isJta ? null : dataSource,
                    List.copyOf(managed),
                    classLoader
            );

            Map<String, Object> props = new HashMap<>();
            props.put("hibernate.hbm2ddl.auto", "create-drop");
            props.put("hibernate.cache.use_second_level_cache", "false");
            props.put("hibernate.show_sql", "false");
            props.put("hibernate.format_sql", "false");
            if (isJta) {
                props.put("hibernate.transaction.coordinator_class", "jta");
                props.put("hibernate.transaction.jta.platform", new TckJtaPlatform(transactionProvider));
            }

            EntityManagerFactory emf = provider.createContainerEntityManagerFactory(pui, props);
            emfs.put(spec.name(), emf);
            emProxies.put(spec.name(), createTransactionScopedEntityManager(spec.name(), emf));
        }
    }

    EntityManagerFactory resolveEmf(String unitName) {
        if (emfs.isEmpty()) {
            return null;
        }
        if (unitName != null && !unitName.isBlank()) {
            EntityManagerFactory emf = emfs.get(unitName.trim());
            if (emf != null) {
                return emf;
            }
        }
        return emfs.values().iterator().next();
    }

    EntityManager resolveEntityManager(String unitName) {
        if (emProxies.isEmpty()) {
            return null;
        }
        if (unitName != null && !unitName.isBlank()) {
            EntityManager em = emProxies.get(unitName.trim());
            if (em != null) {
                return em;
            }
        }
        return emProxies.values().iterator().next();
    }

    static boolean hasPersistenceAnnotations(Class<?> targetClass) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.isAnnotationPresent(PersistenceContext.class) || f.isAnnotationPresent(PersistenceUnit.class)) {
                    return true;
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == 1
                        && (m.isAnnotationPresent(PersistenceContext.class) || m.isAnnotationPresent(PersistenceUnit.class))) {
                    return true;
                }
            }
        }
        return false;
    }

    void injectPersistence(Object instance) {
        if (instance == null || emfs.isEmpty()) {
            return;
        }
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (!c.getName().contains("$Proxy$")) {
                hierarchy.add(0, c);
            }
        }
        for (Class<?> c : hierarchy) {
            for (Field f : c.getDeclaredFields()) {
                PersistenceContext pc = f.getAnnotation(PersistenceContext.class);
                if (pc != null && EntityManager.class.isAssignableFrom(f.getType())) {
                    EntityManager em = resolveEntityManager(pc.unitName());
                    if (em != null) {
                        setField(instance, f, em);
                    }
                }
                PersistenceUnit pu = f.getAnnotation(PersistenceUnit.class);
                if (pu != null && EntityManagerFactory.class.isAssignableFrom(f.getType())) {
                    EntityManagerFactory emf = resolveEmf(pu.unitName());
                    if (emf != null) {
                        setField(instance, f, emf);
                    }
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() != 1) {
                    continue;
                }
                PersistenceContext pc = m.getAnnotation(PersistenceContext.class);
                if (pc != null && EntityManager.class.isAssignableFrom(m.getParameterTypes()[0])) {
                    EntityManager em = resolveEntityManager(pc.unitName());
                    if (em != null) {
                        invokeSetter(instance, m, em);
                    }
                }
                PersistenceUnit pu = m.getAnnotation(PersistenceUnit.class);
                if (pu != null && EntityManagerFactory.class.isAssignableFrom(m.getParameterTypes()[0])) {
                    EntityManagerFactory emf = resolveEmf(pu.unitName());
                    if (emf != null) {
                        invokeSetter(instance, m, emf);
                    }
                }
            }
        }
    }

    synchronized void close() {
        for (EntityManagerFactory emf : emfs.values()) {
            try {
                if (emf.isOpen()) {
                    emf.close();
                }
            } catch (RuntimeException ignored) {
                // Best-effort EMF shutdown
            }
        }
        emfs.clear();
        emProxies.clear();
        boundDataSources.clear();
    }

    private EntityManager createTransactionScopedEntityManager(String unitName, EntityManagerFactory emf) {
        String emTxKey = "tck.jpa.em." + unitName + "." + UUID.randomUUID();
        return (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("toString".equals(name) && method.getParameterCount() == 0) {
                        return "TckTransactionScopedEntityManager[" + unitName + "]";
                    }
                    if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name) && method.getParameterCount() == 1) {
                        return proxy == args[0];
                    }
                    if ("getEntityManagerFactory".equals(name) && method.getParameterCount() == 0) {
                        return emf;
                    }
                    if ("getCriteriaBuilder".equals(name) && method.getParameterCount() == 0) {
                        return emf.getCriteriaBuilder();
                    }
                    if ("getMetamodel".equals(name) && method.getParameterCount() == 0) {
                        return emf.getMetamodel();
                    }
                    if ("isOpen".equals(name) && method.getParameterCount() == 0) {
                        return emf.isOpen();
                    }
                    if ("close".equals(name) && method.getParameterCount() == 0) {
                        throw new IllegalStateException("Cannot close container-managed EntityManager");
                    }

                    TransactionManager tm = transactionProvider.getTransactionManager();
                    TransactionSynchronizationRegistry tsr = transactionProvider.getTransactionSynchronizationRegistry();
                    boolean inTx = tm != null && tsr != null && isTransactionActive(tm);

                    if (inTx) {
                        EntityManager txEm = (EntityManager) tsr.getResource(emTxKey);
                        if (txEm == null || !txEm.isOpen()) {
                            txEm = emf.createEntityManager();
                            txEm.joinTransaction();
                            tsr.putResource(emTxKey, txEm);
                            EntityManager finalEm = txEm;
                            tsr.registerInterposedSynchronization(new Synchronization() {
                                @Override
                                public void beforeCompletion() {
                                    try {
                                        if (finalEm.isOpen() && finalEm.isJoinedToTransaction()
                                                && tm.getStatus() == Status.STATUS_ACTIVE) {
                                            finalEm.flush();
                                        }
                                    } catch (RuntimeException ex) {
                                        throw ex;
                                    } catch (Exception ignored) {
                                        // Best-effort status check
                                    }
                                }

                                @Override
                                public void afterCompletion(int status) {
                                    try {
                                        if (finalEm.isOpen()) {
                                            finalEm.close();
                                        }
                                    } catch (RuntimeException ignored) {
                                        // Best-effort close
                                    }
                                }
                            });
                        }
                        try {
                            return method.invoke(txEm, args);
                        } catch (InvocationTargetException ex) {
                            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                            if (shouldMarkRollbackForPersistenceException(cause)) {
                                try {
                                    tm.setRollbackOnly();
                                } catch (Exception ignored) {
                                    // Best-effort rollback-only marking
                                }
                            }
                            throw cause;
                        }
                    }

                    if (TX_REQUIRED_EM_METHODS.contains(name)) {
                        throw new TransactionRequiredException(
                                "Method " + name + " requires an active JTA transaction on container-managed EntityManager");
                    }
                    EntityManager nonTxEm = emf.createEntityManager();
                    try {
                        return method.invoke(nonTxEm, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause() != null ? ex.getCause() : ex;
                    } finally {
                        try {
                            if (nonTxEm.isOpen()) {
                                nonTxEm.close();
                            }
                        } catch (RuntimeException ignored) {
                            // Best-effort close
                        }
                    }
                }
        );
    }

    private static boolean shouldMarkRollbackForPersistenceException(Throwable cause) {
        return cause instanceof PersistenceException
                && !(cause instanceof NoResultException)
                && !(cause instanceof NonUniqueResultException)
                && !(cause instanceof LockTimeoutException)
                && !(cause instanceof QueryTimeoutException);
    }

    private static boolean isTransactionActive(TransactionManager tm) {
        try {
            int status = tm.getStatus();
            return status == Status.STATUS_ACTIVE || status == Status.STATUS_MARKED_ROLLBACK;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void setField(Object instance, Field field, Object value) {
        try {
            field.setAccessible(true);
            field.set(instance, value);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Failed to inject " + field.getName(), ex);
        }
    }

    private static void invokeSetter(Object instance, Method setter, Object value) {
        try {
            setter.setAccessible(true);
            setter.invoke(instance, value);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            throw new IllegalStateException("Setter " + setter.getName() + " failed", cause);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot access setter " + setter.getName(), ex);
        }
    }

    private static List<Element> childElements(Element parent, String localName) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element el) {
                String name = el.getLocalName() != null ? el.getLocalName() : el.getNodeName();
                if (localName.equals(name)) {
                    result.add(el);
                }
            }
        }
        return result;
    }

    private static String childText(Element parent, String localName) {
        List<Element> els = childElements(parent, localName);
        if (els.isEmpty()) {
            return null;
        }
        String text = els.get(0).getTextContent();
        return text == null || text.isBlank() ? null : text.trim();
    }

    private record DsConfig(String jndiName, String className, boolean transactional) {
    }

    private static final class TckJtaPlatform extends AbstractJtaPlatform {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient TransactionProvider provider;

        private TckJtaPlatform(TransactionProvider provider) {
            this.provider = provider;
        }

        @Override
        protected TransactionManager locateTransactionManager() {
            return provider.getTransactionManager();
        }

        @Override
        protected UserTransaction locateUserTransaction() {
            return provider.getUserTransaction();
        }
    }

    private static final class SimplePersistenceUnitInfo implements PersistenceUnitInfo {
        private final String unitName;
        private final boolean jta;
        private final DataSource jtaDataSource;
        private final DataSource nonJtaDataSource;
        private final List<String> managedClassNames;
        private final ClassLoader classLoader;

        private SimplePersistenceUnitInfo(String unitName,
                                          boolean jta,
                                          DataSource jtaDataSource,
                                          DataSource nonJtaDataSource,
                                          List<String> managedClassNames,
                                          ClassLoader classLoader) {
            this.unitName = unitName;
            this.jta = jta;
            this.jtaDataSource = jtaDataSource;
            this.nonJtaDataSource = nonJtaDataSource;
            this.managedClassNames = managedClassNames;
            this.classLoader = classLoader;
        }

        @Override
        public String getPersistenceUnitName() {
            return unitName;
        }

        @Override
        public String getPersistenceProviderClassName() {
            return HibernatePersistenceProvider.class.getName();
        }

        @Override
        public String getScopeAnnotationName() {
            return null;
        }

        @Override
        public List<String> getQualifierAnnotationNames() {
            return List.of();
        }

        @Override
        @SuppressWarnings("removal")
        public jakarta.persistence.spi.PersistenceUnitTransactionType getTransactionType() {
            return jta
                    ? jakarta.persistence.spi.PersistenceUnitTransactionType.JTA
                    : jakarta.persistence.spi.PersistenceUnitTransactionType.RESOURCE_LOCAL;
        }

        @Override
        public DataSource getJtaDataSource() {
            return jtaDataSource;
        }

        @Override
        public DataSource getNonJtaDataSource() {
            return nonJtaDataSource;
        }

        @Override
        public List<String> getMappingFileNames() {
            return List.of();
        }

        @Override
        public List<URL> getJarFileUrls() {
            return List.of();
        }

        @Override
        public URL getPersistenceUnitRootUrl() {
            return null;
        }

        @Override
        public List<String> getManagedClassNames() {
            return managedClassNames;
        }

        @Override
        public boolean excludeUnlistedClasses() {
            return true;
        }

        @Override
        public SharedCacheMode getSharedCacheMode() {
            return SharedCacheMode.NONE;
        }

        @Override
        public ValidationMode getValidationMode() {
            return ValidationMode.NONE;
        }

        @Override
        public Properties getProperties() {
            return new Properties();
        }

        @Override
        public String getPersistenceXMLSchemaVersion() {
            return "3.0";
        }

        @Override
        public ClassLoader getClassLoader() {
            return classLoader;
        }

        @Override
        public void addTransformer(ClassTransformer transformer) {
            // No bytecode transformer needed
        }

        @Override
        public ClassLoader getNewTempClassLoader() {
            return classLoader;
        }
    }
}
