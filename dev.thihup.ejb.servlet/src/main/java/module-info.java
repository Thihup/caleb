@SuppressWarnings("requires-automatic")
module dev.thihup.ejb.servlet {
    requires transitive dev.thihup.ejb.spi;
    requires transitive static jakarta.servlet;

    exports dev.thihup.ejb.servlet;

    provides dev.thihup.ejb.spi.SecurityContextProvider
        with dev.thihup.ejb.servlet.ServletSecurityContextProvider;
    provides dev.thihup.ejb.spi.DeploymentDescriptorProvider
        with dev.thihup.ejb.servlet.WebInfDescriptorProvider;
}
