@SuppressWarnings("requires-automatic")
module dev.thihup.caleb.core {
    requires transitive dev.thihup.caleb.spi;
    requires transitive jakarta.ejb;
    requires transitive jakarta.cdi;
    requires transitive jakarta.interceptor;
    requires jakarta.annotation;
    requires jakarta.inject;
    requires transitive jakarta.transaction;
    requires transitive java.naming;
    requires java.rmi;
    requires java.xml;

    exports dev.thihup.caleb.core.cdi;
    exports dev.thihup.caleb.core.context;
    exports dev.thihup.caleb.core.descriptor;
    exports dev.thihup.caleb.core.interceptor;
    exports dev.thihup.caleb.core.metadata;
    exports dev.thihup.caleb.core.provider;
    exports dev.thihup.caleb.core.stateful;
    exports dev.thihup.caleb.core.stateless;
    exports dev.thihup.caleb.core.timer;

    opens dev.thihup.caleb.core.cdi;
    opens dev.thihup.caleb.core.context;
    opens dev.thihup.caleb.core.descriptor;
    opens dev.thihup.caleb.core.interceptor;
    opens dev.thihup.caleb.core.stateful;
    opens dev.thihup.caleb.core.stateless;
    opens dev.thihup.caleb.core.timer;

    uses dev.thihup.caleb.spi.TransactionProvider;
    uses dev.thihup.caleb.spi.SecurityContextProvider;
    uses dev.thihup.caleb.spi.StatelessPoolProvider;
    uses dev.thihup.caleb.spi.TimerStoreProvider;
    uses dev.thihup.caleb.spi.NamingProvider;
    uses dev.thihup.caleb.spi.AsyncExecutorProvider;
    uses dev.thihup.caleb.spi.DeploymentDescriptorProvider;

    provides jakarta.enterprise.inject.spi.Extension
        with dev.thihup.caleb.core.cdi.EjbLiteExtension;
    provides dev.thihup.caleb.spi.TransactionProvider
        with dev.thihup.caleb.core.provider.LocalTransactionProvider;
    provides dev.thihup.caleb.spi.SecurityContextProvider
        with dev.thihup.caleb.core.provider.ThreadLocalSecurityContextProvider;
    provides dev.thihup.caleb.spi.StatelessPoolProvider
        with dev.thihup.caleb.core.provider.DefaultStatelessPoolProvider;
    provides dev.thihup.caleb.spi.NamingProvider
        with dev.thihup.caleb.core.provider.InMemoryNamingProvider;
    provides dev.thihup.caleb.spi.AsyncExecutorProvider
        with dev.thihup.caleb.core.provider.DefaultAsyncExecutorProvider;
    provides dev.thihup.caleb.spi.TimerStoreProvider
        with dev.thihup.caleb.core.provider.InMemoryTimerStoreProvider;
    provides dev.thihup.caleb.spi.DeploymentDescriptorProvider
        with dev.thihup.caleb.core.provider.MetaInfDescriptorProvider;
}
