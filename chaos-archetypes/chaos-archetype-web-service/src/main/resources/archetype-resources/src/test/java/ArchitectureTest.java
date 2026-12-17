package ${package};

import com.chaos.test.architecture.DddArchitectureAssertions;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * DDD 分层与命名约束验证。
 */
class ArchitectureTest {

    @Test
    void shouldFollowDddLayeredArchitecture() {
        Path mainJava = Path.of("src/main/java");
        DddArchitectureAssertions.assertLayeredArchitecture(mainJava, "${package}");
        DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(mainJava, "${package}");
        DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(mainJava, "${package}");
        DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(mainJava, "${package}");
        DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(mainJava, "${package}");
        DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(mainJava, "${package}");
    }
}
