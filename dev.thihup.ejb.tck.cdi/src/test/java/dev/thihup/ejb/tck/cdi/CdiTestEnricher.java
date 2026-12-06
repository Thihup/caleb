package dev.thihup.ejb.tck.cdi;

import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.InjectionTarget;
import jakarta.inject.Qualifier;
import org.jboss.arquillian.test.spi.TestEnricher;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class CdiTestEnricher implements TestEnricher {

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void enrich(Object testCase) {
        BeanManager bm = JakartaBeansLiteCdiContainer.activeBeanManager();
        if (bm == null || testCase == null) {
            return;
        }
        AnnotatedType type = bm.createAnnotatedType(testCase.getClass());
        InjectionTarget it = bm.getInjectionTargetFactory(type).createInjectionTarget(null);
        CreationalContext ctx = bm.createCreationalContext(null);
        it.inject(testCase, ctx);
    }

    @Override
    public Object[] resolve(Method method) {
        Parameter[] params = method.getParameters();
        Object[] resolved = new Object[params.length];
        BeanManager bm = JakartaBeansLiteCdiContainer.activeBeanManager();
        if (bm == null) {
            return resolved;
        }
        for (int i = 0; i < params.length; i++) {
            Parameter param = params[i];
            List<Annotation> qualifiers = new ArrayList<>();
            for (Annotation ann : param.getAnnotations()) {
                if (ann.annotationType().isAnnotationPresent(Qualifier.class)) {
                    qualifiers.add(ann);
                }
            }
            Set<Bean<?>> beans = bm.getBeans(param.getParameterizedType(), qualifiers.toArray(Annotation[]::new));
            Bean<?> bean = bm.resolve(beans);
            if (bean != null) {
                resolved[i] = bm.getReference(bean, param.getParameterizedType(), bm.createCreationalContext(bean));
            }
        }
        return resolved;
    }
}
