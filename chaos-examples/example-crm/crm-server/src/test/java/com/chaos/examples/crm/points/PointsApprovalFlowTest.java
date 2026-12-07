package com.chaos.examples.crm.points;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.core.number.BusinessNumberRule;
import com.chaos.core.number.InMemorySequenceStore;
import com.chaos.core.result.PageQuery;
import com.chaos.examples.crm.points.config.PointsApprovalProcess;
import com.chaos.examples.crm.points.entity.PointsGrantRequestEntity;
import com.chaos.examples.crm.points.listener.PointsApprovalListener;
import com.chaos.examples.crm.points.mapper.PointsGrantRequestMapper;
import com.chaos.examples.crm.points.model.dto.PointsApprovalDTO;
import com.chaos.examples.crm.points.model.dto.PointsGrantRequestDTO;
import com.chaos.examples.crm.points.model.vo.PointsApprovalTaskVO;
import com.chaos.examples.crm.points.model.vo.PointsGrantRequestVO;
import com.chaos.examples.crm.points.service.PointsApprovalService;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.crm.points.service.impl.PointsApprovalServiceImpl;
import com.chaos.examples.crm.points.service.impl.PointsServiceImpl;
import com.chaos.process.DefaultProcessEngine;
import com.chaos.process.ProcessActivity;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessEngine;
import com.chaos.process.ProcessException;
import com.chaos.process.ProcessInstanceOperation;
import com.chaos.process.support.InMemoryProcessStore;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 大额积分发放审批示例的端到端测试：分流、会签、领取办理、结果写回积分流水。
 *
 * @author Michael
 * @since 1.0.0
 */
class PointsApprovalFlowTest {

    private static final AtomicReference<LoginUser> CURRENT_USER = new AtomicReference<>();

    private AnnotationConfigApplicationContext context;

    private PointsApprovalService pointsApprovalService;

    private PointsService pointsService;

    private PointsGrantRequestMapper pointsGrantRequestMapper;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(TestConfig.class);
        context.getBean(ProcessEngine.class).register(context.getBean(ProcessDefinition.class));
        pointsApprovalService = context.getBean(PointsApprovalService.class);
        pointsService = context.getBean(PointsService.class);
        pointsGrantRequestMapper = context.getBean(PointsGrantRequestMapper.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void normalGrantShouldGoThroughManagerReviewAndGrantPointsOnApproval() {
        login("9001", "crm-operator");
        PointsGrantRequestVO request = pointsApprovalService.submit(
                new PointsGrantRequestDTO(1L, 3000, "活动补偿", "ACT-1", null));
        assertThat(request.requestNo()).isEqualTo("PG202612050001");
        assertThat(pointsService.getTotalPoints(1L)).isZero();

        login("9101", PointsApprovalProcess.MANAGER_ROLE);
        PointsApprovalTaskVO todo = pointsApprovalService.todo(new PageQuery(1, 10)).records().get(0);
        assertThat(todo.nodeKey()).isEqualTo("managerReview");
        PointsApprovalTaskVO claimed = pointsApprovalService.claim(
                new PointsApprovalDTO(todo.taskId(), todo.version(), null, null));
        pointsApprovalService.complete(new PointsApprovalDTO(claimed.taskId(), claimed.version(),
                PointsApprovalProcess.APPROVE, "同意"));

        assertThat(pointsService.getTotalPoints(1L)).isEqualTo(3000);
        assertThat(statusOf(request)).isEqualTo("APPROVED");
        assertThat(pointsApprovalService.history(request.requestId())).extracting(ProcessActivity::type)
                .contains(ProcessActivity.Type.BRANCH_SELECTED, ProcessActivity.Type.COMPLETED, ProcessActivity.Type.ENDED);
    }

    @Test
    void largeGrantShouldRequireEveryDirectorAndRejectOnFirstRejection() {
        login("9001", "crm-operator");
        PointsGrantRequestVO request = pointsApprovalService.submit(
                new PointsGrantRequestDTO(2L, 8000, "大客户回馈", "VIP-1", List.of("9201", "9202")));

        login("9201", "crm-director");
        PointsApprovalTaskVO first = pointsApprovalService.todo(new PageQuery(1, 10)).records().get(0);
        assertThat(first.nodeKey()).isEqualTo("directorCountersign");
        pointsApprovalService.complete(new PointsApprovalDTO(first.taskId(), first.version(),
                PointsApprovalProcess.APPROVE, null));
        assertThat(statusOf(request)).isEqualTo("PENDING");

        login("9202", "crm-director");
        PointsApprovalTaskVO second = pointsApprovalService.todo(new PageQuery(1, 10)).records().get(0);
        pointsApprovalService.complete(new PointsApprovalDTO(second.taskId(), second.version(),
                PointsApprovalProcess.REJECT, "预算不足"));

        assertThat(statusOf(request)).isEqualTo("REJECTED");
        assertThat(pointsService.getTotalPoints(2L)).isZero();
    }

    @Test
    void largeGrantWithoutDirectorsShouldBeRejectedAndNothingPersisted() {
        login("9001", "crm-operator");

        assertThatThrownBy(() -> pointsApprovalService.submit(
                new PointsGrantRequestDTO(3L, 9000, "大客户回馈", "VIP-2", List.of())))
                .isInstanceOf(ProcessException.class).hasMessageContaining("会签节点没有审批人");
        assertThat(pointsGrantRequestMapper.selectList(null)).isEmpty();
    }

    private String statusOf(PointsGrantRequestVO request) {
        PointsGrantRequestEntity entity = pointsGrantRequestMapper.selectById(request.requestId());
        return entity.getStatus();
    }

    @Test
    void withdrawnRequestShouldBeMarkedCancelledWithoutGrantingPoints() {
        login("9001", "crm-operator");
        PointsGrantRequestVO request = pointsApprovalService.submit(
                new PointsGrantRequestDTO(4L, 1000, "误提交", "ACT-4", null));

        context.getBean(ProcessEngine.class).withdraw(new ProcessInstanceOperation("tenant-crm",
                request.processInstanceId(), "9001", "提交错误"));

        assertThat(statusOf(request)).isEqualTo("CANCELLED");
        assertThat(pointsService.getTotalPoints(4L)).isZero();
    }

    private static void login(String userId, String role) {
        CURRENT_USER.set(new LoginUser(userId, userId, "tenant-crm", Set.of(role), Set.of()));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @MapperScan("com.chaos.examples.crm.points.mapper")
    @Import({PointsServiceImpl.class, PointsApprovalServiceImpl.class, PointsApprovalListener.class,
            PointsApprovalProcess.class})
    static class TestConfig {

        @Bean
        DataSource dataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:crm_approval_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUser("sa");
            DatabasePopulatorUtils.execute(new ResourceDatabasePopulator(new ClassPathResource("schema.sql")), dataSource);
            return dataSource;
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
            factoryBean.setDataSource(dataSource);
            factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:/mapper/**/*.xml"));
            return factoryBean.getObject();
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        ProcessEngine processEngine(ApplicationEventPublisher applicationEventPublisher) {
            return new DefaultProcessEngine(new InMemoryProcessStore(), Clock.systemUTC(), null,
                    List.of(applicationEventPublisher::publishEvent), List.of());
        }

        @Bean
        BusinessNumberGenerator businessNumberGenerator() {
            return new BusinessNumberGenerator(List.of(new BusinessNumberRule("points-grant", "PG", "yyyyMMdd", 4,
                    BusinessNumberRule.ResetPeriod.DAILY, true)), new InMemorySequenceStore(),
                    Clock.fixed(Instant.parse("2026-12-05T02:00:00Z"), ZoneOffset.UTC), ZoneOffset.UTC);
        }

        @Bean
        LoginUserProvider loginUserProvider() {
            return () -> Optional.ofNullable(CURRENT_USER.get());
        }
    }
}
