@SuppressWarnings("requires-automatic")
module dev.thihup.caleb.spi {
    requires transitive jakarta.ejb;
    requires transitive jakarta.transaction;
    requires transitive java.naming;

    exports dev.thihup.caleb.spi;

    uses dev.thihup.caleb.spi.AsyncExecutorProvider;
    uses dev.thihup.caleb.spi.DeploymentDescriptorProvider;
    uses dev.thihup.caleb.spi.NamingProvider;
    uses dev.thihup.caleb.spi.SecurityContextProvider;
    uses dev.thihup.caleb.spi.StatelessPoolProvider;
    uses dev.thihup.caleb.spi.TimerStoreProvider;
    uses dev.thihup.caleb.spi.TransactionProvider;
}
