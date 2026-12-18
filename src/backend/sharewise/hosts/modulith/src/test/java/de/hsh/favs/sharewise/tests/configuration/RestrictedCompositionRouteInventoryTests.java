package de.hsh.favs.sharewise.tests.configuration;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

class RestrictedCompositionRouteInventoryTests {

    @Test
    void unrestrictedRequestMappingAppearsAsWildcardMethod() {
        new WebApplicationContextRunner()
            .withUserConfiguration(RestrictedCompositionFixture.class, UnrestrictedMapping.class)
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertTrue(RestrictedCompositionFixture.routes(context)
                    .contains("* /restricted-composition-unrestricted"));
            });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class UnrestrictedMapping {
        @TestComponent
        @RestController
        static class Probe {
            @RequestMapping("/restricted-composition-unrestricted")
            String handle() {
                return "ok";
            }
        }
    }
}
