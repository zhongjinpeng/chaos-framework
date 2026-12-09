package com.chaos.audit.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventQuery;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.result.PageQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * 审计事件查询（登录日志、操作日志）与过期清理测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class JdbcAuditEventRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");

    private JdbcTemplate jdbcTemplate;

    private JdbcAuditEventPublisher publisher;

    private JdbcAuditEventRepository repository;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:audit_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-audit-schema-h2.sql")).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        publisher = new JdbcAuditEventPublisher(jdbcTemplate, new ObjectMapper());
        repository = new JdbcAuditEventRepository(jdbcTemplate, new ObjectMapper(), "chaos_audit_event");
        publish(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS, "u1", NOW.minus(Duration.ofDays(1)));
        publish(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE, "u1", NOW.minus(Duration.ofHours(1)));
        publish(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS, "u2", NOW.minus(Duration.ofDays(200)));
        publish("operation.order.cancel", AuditOutcome.SUCCESS, "u1", NOW);
    }

    @Test
    void shouldQueryLoginLogsByUserNewestFirst() {
        var page = repository.find(new AuditEventQuery("tenant-a", "u1", AuditAction.AUTH_LOGIN_PREFIX, null, null,
                null, new PageQuery(1, 10)));

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.records()).extracting(record -> record.event().action())
                .containsExactly(AuditAction.AUTH_LOGIN_FAILURE, AuditAction.AUTH_LOGIN_SUCCESS);
        assertThat(page.records().getFirst().event().attributes()).containsEntry("deviceId", "ios-1");
    }

    @Test
    void shouldFilterByOutcomeTimeAndOperationPrefix() {
        assertThat(repository.find(new AuditEventQuery("tenant-a", null, AuditAction.AUTH_LOGIN_PREFIX,
                AuditOutcome.FAILURE, null, null, null)).total()).isEqualTo(1);
        assertThat(repository.find(new AuditEventQuery("tenant-a", null, null, null,
                NOW.minus(Duration.ofDays(2)), NOW, null)).total()).isEqualTo(2);
        assertThat(repository.find(new AuditEventQuery("tenant-a", null, AuditAction.OPERATION_PREFIX, null, null,
                null, null)).records()).singleElement()
                .satisfies(record -> assertThat(record.event().action()).isEqualTo("operation.order.cancel"));
        assertThat(repository.find(new AuditEventQuery("tenant-a", null, "auth_login", null, null, null, null))
                .total()).isZero();
    }

    @Test
    void retentionShouldDeleteOnlyExpiredEventsInBatches() {
        AuditRetentionPurger purger = new AuditRetentionPurger(repository, Duration.ofDays(180), 1,
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(purger.purgeOnce()).isEqualTo(1);
        assertThat(repository.find(new AuditEventQuery("tenant-a", null, null, null, null, null, null)).total())
                .isEqualTo(3);
    }

    @Test
    void shouldSupportSchemaTableAndScopeFindToRequestContextTenant() {
        publisher.publish(AuditEvent.builder("operation.user.update", AuditOutcome.SUCCESS)
                .principalId("u9").tenantId("tenant-b").occurredAt(NOW).build());
        JdbcAuditEventRepository schemaRepo = new JdbcAuditEventRepository(
                jdbcTemplate, new ObjectMapper(), "PUBLIC.chaos_audit_event");

        RequestContext.setTenantId("tenant-b");
        try {
            var scoped = schemaRepo.find(new AuditEventQuery(null, null, null, null, null, null, null));
            assertThat(scoped.total()).isEqualTo(1);
            assertThat(scoped.records().getFirst().event().tenantId()).isEqualTo("tenant-b");

            var acrossTenants = schemaRepo.findAcrossTenants(
                    new AuditEventQuery(null, null, null, null, null, null, null));
            assertThat(acrossTenants.total()).isEqualTo(5);
        } finally {
            RequestContext.clear();
        }
    }

    @Test
    void shouldRejectFindForAnotherTenantWhenContextTenantIsSet() {
        RequestContext.setTenantId("tenant-b");
        try {
            assertThatThrownBy(() -> repository.find(
                    new AuditEventQuery("tenant-a", null, null, null, null, null, null)))
                    .isInstanceOf(BizException.class);
            assertThat(repository.find(new AuditEventQuery("tenant-b", null, null, null, null, null, null)).total())
                    .isZero();
        } finally {
            RequestContext.clear();
        }
    }

    private void publish(String action, AuditOutcome outcome, String principal, Instant occurredAt) {
        publisher.publish(AuditEvent.builder(action, outcome).principalId(principal).tenantId("tenant-a")
                .occurredAt(occurredAt).attributes(Map.of("deviceId", "ios-1")).build());
    }
}
