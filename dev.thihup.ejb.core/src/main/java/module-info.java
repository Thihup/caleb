@SuppressWarnings("requires-automatic")
module dev.thihup.ejb.core {
    requires transitive dev.thihup.ejb.spi;
    requires transitive jakarta.ejb;
    requires transitive jakarta.cdi;
    requires transitive jakarta.interceptor;
    requires jakarta.annotation;
    requires jakarta.inject;
    requires transitive jakarta.transaction;
    requires transitive java.naming;
    requires java.rmi;
    requires java.xml;

    exports dev.thihup.ejb.core.cdi;
    exports dev.thihup.ejb.core.context;
    exports dev.thihup.ejb.core.descriptor;
    exports dev.thihup.ejb.core.interceptor;
    exports dev.thihup.ejb.core.metadata;
    exports dev.thihup.ejb.core.provider;
    exports dev.thihup.ejb.core.stateful;
    exports dev.thihup.ejb.core.timer;

    opens dev.thihup.ejb.core.cdi;
    opens dev.thihup.ejb.core.context;
    opens dev.thihup.ejb.core.descriptor;
    opens dev.thihup.ejb.core.interceptor;
    opens dev.thihup.ejb.core.stateful;
    opens dev.thihup.ejb.core.timer;

    uses dev.thihup.ejb.spi.TransactionProvider;
    uses dev.thihup.ejb.spi.SecurityContextProvider;
    uses dev.thihup.ejb.spi.TimerStoreProvider;
    uses dev.thihup.ejb.spi.NamingProvider;
    uses dev.thihup.ejb.spi.AsyncExecutorProvider;
    uses dev.thihup.ejb.spi.DeploymentDescriptorProvider;

    provides jakarta.enterprise.inject.spi.Extension
        with dev.thihup.ejb.core.cdi.EjbLiteExtension;
    provides dev.thihup.ejb.spi.TransactionProvider
        with dev.thihup.ejb.core.provider.LocalTransactionProvider;
    provides dev.thihup.ejb.spi.SecurityContextProvider
        with dev.thihup.ejb.core.provider.ThreadLocalSecurityContextProvider;
    provides dev.thihup.ejb.spi.NamingProvider
        with dev.thihup.ejb.core.provider.InMemoryNamingProvider;
    provides dev.thihup.ejb.spi.AsyncExecutorProvider
        with dev.thihup.ejb.core.provider.DefaultAsyncExecutorProvider;
    provides dev.thihup.ejb.spi.TimerStoreProvider
        with dev.thihup.ejb.core.provider.InMemoryTimerStoreProvider;
    provides dev.thihup.ejb.spi.DeploymentDescriptorProvider
        with dev.thihup.ejb.core.provider.MetaInfDescriptorProvider;
}
