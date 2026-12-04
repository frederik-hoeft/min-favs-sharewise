package de.hsh.favs.sharewise.shared.infra.web.internal;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/**
 * Rejects JSON input that would otherwise be reinterpreted silently: numeric and boolean tokens for
 * string fields, blank strings for integer fields and repeated properties of one object.
 */
@Configuration(proxyBeanMethods = false)
class StrictJsonConfiguration {

    @Bean
    JsonMapperBuilderCustomizer strictTextualInputTypes() {
        return builder -> builder.withCoercionConfig(LogicalType.Textual, config -> {
            config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
            config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
            config.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        });
    }

    /** The empty string is already rejected; without this, a string of whitespace would become {@code null}. */
    @Bean
    JsonMapperBuilderCustomizer strictIntegerInputTypes() {
        return builder -> builder.withCoercionConfig(LogicalType.Integer, config -> config.setAcceptBlankAsEmpty(false));
    }

    /** Otherwise the last value of a repeated property would win. */
    @Bean
    JsonMapperBuilderCustomizer uniqueJsonProperties() {
        return builder -> builder.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    }
}
