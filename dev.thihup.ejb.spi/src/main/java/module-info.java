@SuppressWarnings("requires-automatic")
module dev.thihup.ejb.spi {
    requires transitive jakarta.ejb;
    requires transitive jakarta.transaction;
    requires transitive java.naming;

    exports dev.thihup.ejb.spi;
}
