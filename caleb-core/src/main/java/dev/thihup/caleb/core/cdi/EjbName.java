package dev.thihup.caleb.core.cdi;

import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Qualifier;

import java.io.Serial;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Internal CDI {@link Qualifier} carrying the EJB component name ({@code ejbName}) so multiple
 * Enterprise Beans sharing a {@code @Local} business interface can be resolved unambiguously.
 */
@Qualifier
@Target({ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface EjbName {

    String value();

    final class Literal extends AnnotationLiteral<EjbName> implements EjbName {
        @Serial
        private static final long serialVersionUID = 1L;

        private final String value;

        private Literal(String value) {
            this.value = value;
        }

        public static Literal of(String ejbName) {
            return new Literal(ejbName);
        }

        @Override
        public String value() {
            return value;
        }
    }
}
