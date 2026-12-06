package dev.thihup.caleb.tck.cdi;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.spi.Context;
import jakarta.enterprise.inject.spi.CDI;
import org.jboss.cdi.tck.spi.Contexts;
import org.jboss.weld.context.ManagedContext;
import org.jboss.weld.context.bound.BoundRequestContext;

import java.util.HashMap;
import java.util.Map;

public class CdiTckContextsImpl implements Contexts<Context> {

    private static final ThreadLocal<Map<String, Object>> REQUEST_STORE = ThreadLocal.withInitial(HashMap::new);

    @Override
    public void setActive(Context context) {
        if (context instanceof BoundRequestContext bound) {
            bound.associate(REQUEST_STORE.get());
            bound.activate();
        } else if (context instanceof ManagedContext managed) {
            managed.activate();
        }
    }

    @Override
    public void setInactive(Context context) {
        if (context instanceof BoundRequestContext bound) {
            bound.deactivate();
            bound.dissociate(REQUEST_STORE.get());
        } else if (context instanceof ManagedContext managed) {
            managed.deactivate();
        }
    }

    @Override
    public Context getRequestContext() {
        return CDI.current().getBeanManager().getContext(RequestScoped.class);
    }

    @Override
    public Context getDependentContext() {
        return CDI.current().getBeanManager().getContext(Dependent.class);
    }

    @Override
    public void destroyContext(Context context) {
        if (context instanceof ManagedContext managed) {
            managed.invalidate();
            managed.deactivate();
        }
        REQUEST_STORE.remove();
    }
}
