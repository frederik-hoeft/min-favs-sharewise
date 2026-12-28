package de.hsh.favs.sharewise.shared.infra.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Explicit HTTP admission requirement. Business authorization remains operation-scoped. */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface ApiAccess {
    Mode value() default Mode.AUTHENTICATED_IAM;

    /** Required with CUSTOM; references an application-registered policy by name. */
    String policy() default "";

    /**
     * Additional caller modes admitted together with {@link #value()}.
     * {@link Mode#AUTHENTICATED_IAM} remains direct-user-only. {@link Mode#SERVICE}
     * and {@link Mode#DELEGATED} require {@link #principals()} and {@link #audience()}.
     */
    Mode[] also() default {};

    /** Logical Service Principals permitted for {@link Mode#SERVICE} and {@link Mode#DELEGATED}. */
    String[] principals() default {};

    /**
     * Logical recipient audience required for {@link Mode#SERVICE} and
     * {@link Mode#DELEGATED}. Empty refuses those callers. Matched against the
     * verified Service JWT profile, not re-parsed token claims.
     */
    String audience() default "";

    enum Mode { AUTHENTICATED_IAM, ANONYMOUS, CUSTOM, SERVICE, DELEGATED }
}
