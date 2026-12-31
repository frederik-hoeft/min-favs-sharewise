package de.hsh.favs.sharewise.shared.infra.http;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.beans.factory.annotation.Qualifier;

/**
 * Qualifier for one named {@link InterServiceHttpClient} bean.
 *
 * <p>IAM and Groups remote ports inject {@link InterServiceClientName#AUTHORITY}.
 */
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Qualifier
public @interface InterServiceClient {
    String value();
}
