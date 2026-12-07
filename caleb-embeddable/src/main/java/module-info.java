@SuppressWarnings("requires-automatic")
module dev.thihup.caleb.embeddable {
    requires transitive dev.thihup.caleb.core;
    requires transitive jakarta.ejb;
    requires transitive jakarta.cdi;
    requires transitive java.naming;

    exports dev.thihup.caleb.embeddable;

    provides jakarta.ejb.spi.EJBContainerProvider
        with dev.thihup.caleb.embeddable.CalebEjbContainerProvider;
}
