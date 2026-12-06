package dev.thihup.caleb.example.piranha;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.EJB;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

@Stateless
public class GreetingService {

    @EJB
    AppCounterBean counter;

    @Resource
    SessionContext sessionContext;

    @PermitAll
    @TransactionAttribute(TransactionAttributeType.REQUIRED)
    public String greet(String name) {
        int visit = counter.incrementAndGet();
        boolean rollbackOnly = sessionContext.getRollbackOnly();
        String caller = sessionContext.getCallerPrincipal().getName();
        return "Hello " + name
                + " | visit=" + visit
                + " | started=" + counter.isStarted()
                + " | caller=" + caller
                + " | txActive=" + !rollbackOnly;
    }

    @RolesAllowed("ADMIN")
    public String adminSummary() {
        return "Admin " + sessionContext.getCallerPrincipal().getName()
                + " | visits=" + counter.getVisits();
    }
}
