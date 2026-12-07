package com.chaos.test.architecture;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

/**
 * {@link LayeredArchitectureAssertions} 单元测试：合规的四层结构通过，命名与依赖违规全部列出。
 *
 * @author Michael
 * @since 1.0.0
 */
class LayeredArchitectureAssertionsTest {

    private static final String BASE = "com/acme/crm/ticket";

    @TempDir
    Path sourceRoot;

    @Test
    void compliantModuleShouldPass() throws IOException {
        write(BASE + "/controller/TicketController.java", "import com.acme.crm.ticket.service.TicketService;");
        write(BASE + "/service/TicketService.java", "");
        write(BASE + "/service/impl/TicketServiceImpl.java", "import com.acme.crm.ticket.mapper.TicketMapper;");
        write(BASE + "/mapper/TicketMapper.java", "");
        write(BASE + "/entity/TicketEntity.java", "");
        write(BASE + "/model/dto/CreateTicketDTO.java", "");
        write(BASE + "/model/vo/TicketVO.java", "");
        write(BASE + "/model/event/TicketClosedEvent.java", "");
        write(BASE + "/listener/TicketClosedListener.java", "");

        assertThatCode(() -> LayeredArchitectureAssertions.assertFourTierStructure(sourceRoot, "com.acme.crm.ticket"))
                .doesNotThrowAnyException();
    }

    @Test
    void namingAndLayerViolationsShouldBeReported() throws IOException {
        write(BASE + "/controller/TicketApi.java", "import com.acme.crm.ticket.mapper.TicketMapper;\n"
                + "import com.acme.crm.ticket.entity.TicketEntity;");
        write(BASE + "/service/TicketManager.java", "");
        write(BASE + "/service/impl/TicketServiceImplementation.java", "");
        write(BASE + "/model/dto/CreateTicketDto.java", "");

        assertThatThrownBy(() -> LayeredArchitectureAssertions.assertFourTierStructure(sourceRoot,
                "com.acme.crm.ticket"))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining("必须以 Controller 结尾")
                .hasMessageContaining("禁止直接依赖 Entity 或 Mapper")
                .hasMessageContaining("必须以 Service 结尾")
                .hasMessageContaining("必须以 ServiceImpl 结尾")
                .hasMessageContaining("必须严格以 DTO 结尾");
    }

    @Test
    void missingModuleRootShouldFail() {
        assertThatThrownBy(() -> LayeredArchitectureAssertions.assertFourTierStructure(sourceRoot, "com.acme.none"))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining("模块根包目录不存在");
    }

    @Test
    void siblingModulesShouldOnlyBeReachedThroughServiceInterfacesAndModels() throws IOException {
        write("com/acme/crm/points/service/impl/PointsServiceImpl.java",
                "import com.acme.crm.customer.service.CustomerService;\n"
                        + "import com.acme.crm.customer.model.vo.CustomerVO;\n"
                        + "import com.acme.crm.points.mapper.PointsMapper;");

        assertThatCode(() -> LayeredArchitectureAssertions.assertSiblingModuleBoundaries(sourceRoot,
                List.of("com.acme.crm.customer"))).doesNotThrowAnyException();

        write("com/acme/crm/points/service/impl/PointsAuditServiceImpl.java",
                "import com.acme.crm.customer.service.impl.CustomerServiceImpl;\n"
                        + "import com.acme.crm.customer.mapper.CustomerMapper;");

        assertThatThrownBy(() -> LayeredArchitectureAssertions.assertSiblingModuleBoundaries(sourceRoot,
                List.of("com.acme.crm.customer")))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining("customer.service.impl.CustomerServiceImpl")
                .hasMessageContaining("customer.mapper.CustomerMapper");
    }

    private void write(String relativePath, String body) throws IOException {
        Path file = sourceRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
    }
}
