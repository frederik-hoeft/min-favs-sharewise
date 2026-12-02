package de.hsh.favs.sharewise.shared.infra.identifiers.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class UuidV7ConfigurationTests {

    @Test
    void publishesOneSingletonWithoutPublishingAnUnqualifiedClock() {
        new ApplicationContextRunner().withUserConfiguration(UuidV7Configuration.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(1, context.getBeansOfType(UuidV7Generator.class).size());
                    UuidV7Generator generator = context.getBean(UuidV7Generator.class);
                    assertSame(generator, context.getBean(UuidV7Generator.class));
                    assertEquals(7, generator.generate().version());
                    assertEquals(0, context.getBeansOfType(Clock.class).size());
                });
    }
}
