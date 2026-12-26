package de.hsh.favs.sharewise.shared.infra.web.internal;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

/**
 * Backend JSON deserialization shared by REST ingress and outbound destination HTTP.
 *
 * <p>Unknown properties, duplicate names, null primitives, numeric enum ordinals, lossy
 * numeric conversion, scalar-token coercions (including numeric-to-string) and numeric
 * {@link Instant} timestamps fail closed. {@link Instant} values must be ISO-8601 strings.
 * {@link StrictJsonConfiguration} applies this policy to the application mapper.
 */
public final class StrictJson {
    private StrictJson() {
    }

    public static JsonMapper mapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        configure(builder);
        return builder.build();
    }

    static void configure(MapperBuilder<?, ?> builder) {
        builder.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
        builder.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        builder.enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        builder.enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS);
        builder.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        builder.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        builder.withCoercionConfig(LogicalType.Textual, config -> {
            config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
            config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
            config.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        });
        builder.withCoercionConfig(LogicalType.Integer, config -> config.setAcceptBlankAsEmpty(false));
        SimpleModule instants = new SimpleModule("iso8601-instant");
        instants.addDeserializer(Instant.class, new Iso8601InstantDeserializer());
        builder.addModule(instants);
    }

    private static final class Iso8601InstantDeserializer extends StdDeserializer<Instant> {
        private Iso8601InstantDeserializer() {
            super(Instant.class);
        }

        @Override
        public Instant deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                context.reportWrongTokenException(Instant.class, JsonToken.VALUE_STRING, "ISO-8601 Instant");
                return null;
            }
            String text = parser.getString();
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException invalid) {
                context.reportInputMismatch(Instant.class, "Expected ISO-8601 Instant");
                return null;
            }
        }
    }
}
