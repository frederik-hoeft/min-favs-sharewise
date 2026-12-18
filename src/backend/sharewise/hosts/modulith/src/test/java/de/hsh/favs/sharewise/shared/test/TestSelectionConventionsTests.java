package de.hsh.favs.sharewise.shared.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import de.hsh.favs.sharewise.tests.configuration.ReactorTestClasses;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class TestSelectionConventionsTests {

    @Test
    void testCategoryAnnotationsDeclareExpectedJUnitTags() {
        Tag componentTag = ComponentTest.class.getAnnotation(Tag.class);
        assertNotNull(componentTag);
        assertEquals("component", componentTag.value());

        Tag integrationTag = DatabaseIntegrationTest.class.getAnnotation(Tag.class);
        assertNotNull(integrationTag);
        assertEquals("integration", integrationTag.value());
    }
    
    @Test
    void compiledTestClassesAgreeWithTheirExecutionCategories() {
        JavaClasses testClasses = ReactorTestClasses.all();
        assertTrue(testClasses.contain("de.hsh.favs.sharewise.shared.result.ResultTests"),
            "shared module test output must be inspected");
        assertTrue(testClasses.contain(getClass()), "host test output must be inspected");
        assertTrue(testClasses.contain(OperationTestHarness.class), "reusable fixture artifact must be inspected");
        for (JavaClass testClass : testClasses) {
            String name = testClass.getSimpleName();
            if (!name.endsWith("IT") && !name.endsWith("E2E") && !name.endsWith("Tests")) {
                continue;
            }
            Tag tag = testClass.tryGetAnnotationOfType(Tag.class).orElse(null);
            if (name.endsWith("IT") || name.endsWith("E2E")) {
                String source = testClass.getSource().map(origin -> origin.getUri().toString()).orElse("");
                assertTrue(source.contains("/hosts/modulith/target/test-classes/"),
                    "PostgreSQL Integration and E2E tests must live in hosts/modulith: " + testClass.getName());
            }
            if (name.endsWith("IT")) {
                assertNotNull(tag, "Integration test requires explicit @Tag: " + name);
                assertEquals("integration", tag.value(), name);
            } else if (name.endsWith("E2E")) {
                assertNotNull(tag, "E2E test requires explicit @Tag: " + name);
                assertEquals("e2e", tag.value(), name);
            } else {
                assertTrue(tag == null || (!tag.value().equals("integration") && !tag.value().equals("e2e")),
                    "Database tests cannot use Unit-test filename: " + name);
                assertTrue(!testClass.isAnnotatedWith(DatabaseIntegrationTest.class),
                    "Database integration tests must use the *IT suffix: " + name);
            }
        }
    }
}
