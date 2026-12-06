package dev.thihup.caleb.tck.cdi;

import jakarta.el.ELContext;
import jakarta.enterprise.inject.spi.BeanManager;
import org.jboss.cdi.tck.spi.EL;

public class CdiTckElImpl implements EL {

    @Override
    public <T> T evaluateValueExpression(BeanManager beanManager, String expression, Class<T> expectedType) {
        throw new UnsupportedOperationException("EL evaluation not configured in EJB Lite CDI TCK harness");
    }

    @Override
    public <T> T evaluateMethodExpression(BeanManager beanManager, String expression, Class<T> expectedType,
                                          Class<?>[] expectedParamTypes, Object[] expectedParams) {
        throw new UnsupportedOperationException("EL evaluation not configured in EJB Lite CDI TCK harness");
    }

    @Override
    public ELContext createELContext(BeanManager beanManager) {
        throw new UnsupportedOperationException("EL evaluation not configured in EJB Lite CDI TCK harness");
    }
}
