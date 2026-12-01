package ma.hdra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/** ADR-1: a module reaching into another module's internals fails the build. */
class ModularityTest {

    static final ApplicationModules MODULES = ApplicationModules.of(HdraApiApplication.class);

    @Test
    void modulesRespectBoundaries() {
        assertThatCode(MODULES::verify).doesNotThrowAnyException();
    }

    @Test
    void writeModuleDocs() throws Exception {
        new Documenter(MODULES).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();

        // Documenter's default output folder under Maven.
        try (var files = Files.list(Path.of("target", "spring-modulith-docs"))) {
            assertThat(files.map(Path::toString)).anyMatch(name -> name.endsWith(".puml"));
        }
    }
}
