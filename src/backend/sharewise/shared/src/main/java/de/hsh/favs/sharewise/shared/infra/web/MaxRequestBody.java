package de.hsh.favs.sharewise.shared.infra.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Limits the size of one {@code @RequestBody} argument below the limit of the public ingress. At most
 * one byte beyond the limit is read, with or without a declared length, and nothing is decoded before
 * the whole body is known to fit. A larger body raises Spring's {@code ContentTooLargeException}, which
 * answers {@code 413} unless the controller maps it to its own contract. Parameters without this
 * annotation are unaffected.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface MaxRequestBody {

    /** The largest accepted body in bytes. */
    int value();
}
