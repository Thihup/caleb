package dev.thihup.caleb.core.cdi;

import jakarta.interceptor.InterceptorBinding;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Internal CDI {@link InterceptorBinding} applied automatically by {@link EjbLiteExtension}
 * to every discovered Enterprise Bean so EJB container interceptors execute on business calls.
 */
@Inherited
@InterceptorBinding
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface EjbManaged {
}
