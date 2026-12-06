package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import java.util.List;

/**
 * Applies {@code ejb-jar.xml} {@code <interceptor-binding>} {@code @AroundInvoke} interceptors
 * to EJB business method invocations, honoring {@code @ExcludeDefaultInterceptors} and
 * {@code @ExcludeClassInterceptors} (Spec Chapter 12 & 19).
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 215)
@SuppressWarnings("serial")
public class EjbXmlInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final transient EjbJarDescriptor xmlDescriptor;
    private final BeanManager beanManager;

    @Inject
    public EjbXmlInterceptor(EjbRegistry registry,
                             EjbJarDescriptor xmlDescriptor,
                             BeanManager beanManager) {
        this.registry = registry;
        this.xmlDescriptor = xmlDescriptor;
        this.beanManager = beanManager;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (dev.thihup.caleb.core.context.EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || dev.thihup.caleb.core.context.EjbInvocationContext.isDirectSelfCall(ctx.getTarget())) {
            return ctx.proceed();
        }
        Class<?> targetClass = resolveBeanClass(ctx.getTarget().getClass());
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null || descriptor.isTimeoutMethod(ctx.getMethod())) {
            return ctx.proceed();
        }

        List<EjbInterceptorChain.InterceptorStep> steps = EjbInterceptorChain.resolveAroundInvokeSteps(
                descriptor, ctx.getTarget(), ctx.getMethod(), xmlDescriptor, beanManager);
        if (steps.isEmpty()) {
            return ctx.proceed();
        }

        EjbInterceptorChain.ChainedInvocationContext chained = new EjbInterceptorChain.ChainedInvocationContext(
                ctx.getTarget(),
                ctx.getMethod(),
                ctx.getTimer(),
                ctx.getParameters(),
                ctx.getContextData(),
                steps,
                ic -> {
                    ctx.setParameters(ic.getParameters());
                    return ctx.proceed();
                }
        );
        return chained.proceed();
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        Class<?> current = candidate;
        while (current != null && current.getName().contains("$")) {
            Class<?> superclass = current.getSuperclass();
            if (superclass == null || superclass == Object.class) {
                break;
            }
            current = superclass;
        }
        return current;
    }
}
