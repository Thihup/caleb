package dev.thihup.ejb.core.metadata;

import jakarta.ejb.AccessTimeout;
import jakarta.ejb.ConcurrencyManagement;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.DependsOn;
import jakarta.ejb.EJBException;
import jakarta.ejb.Local;
import jakarta.ejb.LocalBean;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.Remote;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagement;
import jakarta.ejb.TransactionManagementType;

import java.io.Externalizable;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Extracts Jakarta Enterprise Beans 4.0 Lite metadata from bean classes and validates Lite constraints.
 */
public final class EjbMetadataScanner {

    private EjbMetadataScanner() {
    }

    public static Optional<EjbBeanDescriptor> scan(Class<?> beanClass) {
        Stateless stateless = beanClass.getAnnotation(Stateless.class);
        Stateful stateful = beanClass.getAnnotation(Stateful.class);
        Singleton singleton = beanClass.getAnnotation(Singleton.class);

        int kindCount = (stateless != null ? 1 : 0)
                + (stateful != null ? 1 : 0)
                + (singleton != null ? 1 : 0);
        if (kindCount == 0) {
            return Optional.empty();
        }
        if (kindCount > 1) {
            throw new EJBException("Bean class " + beanClass.getName()
                    + " must declare only one of @Stateless, @Stateful, or @Singleton");
        }

        validateLiteConstraints(beanClass);

        SessionBeanType type;
        String rawName;
        if (stateless != null) {
            type = SessionBeanType.STATELESS;
            rawName = stateless.name();
        } else if (stateful != null) {
            type = SessionBeanType.STATEFUL;
            rawName = stateful.name();
        } else {
            type = SessionBeanType.SINGLETON;
            rawName = singleton.name();
        }

        String ejbName = (rawName == null || rawName.isBlank()) ? beanClass.getSimpleName() : rawName;
        boolean startup = beanClass.isAnnotationPresent(Startup.class);

        DependsOn dependsOnAnn = beanClass.getAnnotation(DependsOn.class);
        List<String> dependsOn = dependsOnAnn != null ? List.of(dependsOnAnn.value()) : List.of();

        ConcurrencyManagement cmAnn = beanClass.getAnnotation(ConcurrencyManagement.class);
        ConcurrencyManagementType cmType = cmAnn != null ? cmAnn.value() : ConcurrencyManagementType.CONTAINER;

        Lock lockAnn = beanClass.getAnnotation(Lock.class);
        LockType defaultLock = lockAnn != null ? lockAnn.value() : LockType.WRITE;

        AccessTimeout timeoutAnn = beanClass.getAnnotation(AccessTimeout.class);
        long timeoutVal = timeoutAnn != null ? timeoutAnn.value() : -1L;
        TimeUnit timeoutUnit = timeoutAnn != null ? timeoutAnn.unit() : TimeUnit.MILLISECONDS;

        TransactionManagement tmAnn = beanClass.getAnnotation(TransactionManagement.class);
        TransactionManagementType tmType = tmAnn != null ? tmAnn.value() : TransactionManagementType.CONTAINER;

        TransactionAttribute taAnn = beanClass.getAnnotation(TransactionAttribute.class);
        TransactionAttributeType defaultTa = taAnn != null ? taAnn.value() : TransactionAttributeType.REQUIRED;

        List<Class<?>> localInterfaces = discoverLocalInterfaces(beanClass);
        boolean noInterfaceView = beanClass.isAnnotationPresent(LocalBean.class) || localInterfaces.isEmpty();

        return Optional.of(new EjbBeanDescriptor(
                beanClass,
                ejbName,
                type,
                startup,
                dependsOn,
                cmType,
                defaultLock,
                timeoutVal,
                timeoutUnit,
                tmType,
                defaultTa,
                List.copyOf(localInterfaces),
                noInterfaceView
        ));
    }

    private static void validateLiteConstraints(Class<?> beanClass) {
        if (beanClass.isAnnotationPresent(Remote.class)) {
            throw new EJBException("@Remote is not supported in Jakarta Enterprise Beans Lite: " + beanClass.getName());
        }
        for (Class<?> iface : beanClass.getInterfaces()) {
            if (iface.isAnnotationPresent(Remote.class)) {
                throw new EJBException("@Remote interface " + iface.getName()
                        + " is not supported in Jakarta Enterprise Beans Lite on bean " + beanClass.getName());
            }
        }
    }

    private static List<Class<?>> discoverLocalInterfaces(Class<?> beanClass) {
        List<Class<?>> result = new ArrayList<>();
        Local beanLocal = beanClass.getAnnotation(Local.class);
        if (beanLocal != null && beanLocal.value().length > 0) {
            for (Class<?> localIface : beanLocal.value()) {
                result.add(localIface);
            }
            return result;
        }
        List<Class<?>> candidates = new ArrayList<>();
        for (Class<?> iface : beanClass.getInterfaces()) {
            if (iface == Serializable.class || iface == Externalizable.class
                    || iface.getName().startsWith("jakarta.ejb.")) {
                continue;
            }
            if (iface.isAnnotationPresent(Local.class)) {
                result.add(iface);
            } else {
                candidates.add(iface);
            }
        }
        if (result.isEmpty() && candidates.size() == 1) {
            result.add(candidates.get(0));
        }
        return result;
    }
}
