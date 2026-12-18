package de.hsh.favs.sharewise.tests.configuration;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;
import de.hsh.favs.sharewise.testsupport.operation.OperationTestHarness;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Artifact-aware source selection for the aggregate architecture and test conventions. */
public final class ReactorTestClasses {

    private static final Location TEST_SUPPORT = Location.of(
        OperationTestHarness.class.getProtectionDomain().getCodeSource().getLocation());

    private ReactorTestClasses() { }

    public static ImportOption productionOnly() {
        return location -> new ImportOption.DoNotIncludeTests().includes(location)
            && !location.asURI().toString().startsWith(TEST_SUPPORT.asURI().toString());
    }

    /** Test output from every built reactor module, including the reusable fixture JAR. */
    public static JavaClasses all() {
        Path root = Path.of(Objects.requireNonNull(System.getProperty("sharewise.reactor.root"),
            "Maven reactor directory required"));
        List<Location> locations = new ArrayList<>();
        try (Stream<Path> modules = Files.walk(root, 3)) {
            // The aggregator POM is not a test artifact.
            modules.filter(Files::isDirectory)
                .filter(directory -> !root.equals(directory))
                .filter(directory -> Files.isRegularFile(directory.resolve("pom.xml")))
                .map(directory -> directory.resolve("target/test-classes"))
                .filter(Files::isDirectory)
                .map(Location::of)
                .forEach(locations::add);
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot enumerate reactor test outputs", failure);
        }
        locations.add(TEST_SUPPORT);
        return new ClassFileImporter().importLocations(locations);
    }
}
