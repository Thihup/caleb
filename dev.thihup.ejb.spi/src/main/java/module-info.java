@SuppressWarnings("requires-automatic")
module dev.thihup.ejb.spi {
    requires transitive jakarta.ejb;
    requires transitive jakarta.transaction;
    requires transitive java.naming;

    exports dev.thihup.ejb.spi;

    uses dev.thihup.ejb.spi.AsyncExecutorProvider;
    uses dev.thihup.ejb.spi.DeploymentDescriptorProvider;
    uses dev.thihup.ejb.spi.NamingProvider;
    uses dev.thihup.ejb.spi.SecurityContextProvider;
    uses dev.thihup.ejb.spi.TimerStoreProvider;
    uses dev.thihup.ejb.spi.TransactionProvider;
}
