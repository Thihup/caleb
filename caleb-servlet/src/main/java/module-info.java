@SuppressWarnings("requires-automatic")
module dev.thihup.caleb.servlet {
    requires transitive dev.thihup.caleb.spi;
    requires transitive static jakarta.servlet;

    exports dev.thihup.caleb.servlet;

    provides dev.thihup.caleb.spi.SecurityContextProvider
        with dev.thihup.caleb.servlet.ServletSecurityContextProvider;
    provides dev.thihup.caleb.spi.DeploymentDescriptorProvider
        with dev.thihup.caleb.servlet.WebInfDescriptorProvider;
}
