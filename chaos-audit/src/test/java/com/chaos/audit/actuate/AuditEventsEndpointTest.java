package com.chaos.audit.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.jdbc.JdbcAuditEventPublisher;
import com.chaos.audit.jdbc.JdbcAuditEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * 审计事件运维查询 Actuator 端点测试。
 */
class AuditEventsEndpointTest {

    private static final Instant NOW = Instant.parse("2026-12-06T08:00:00Z");

    private AuditEventsEndpoint endpoint;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:audit_ep_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-audit-schema-h2.sql")).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        ObjectMapper mapper = new ObjectMapper();
        JdbcAuditEventPublisher publisher = new JdbcAuditEventPublisher(jdbcTemplate, mapper);
        publisher.publish(AuditEvent.builder(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS)
                .tenantId("t1").principalId("u1").occurredAt(NOW).build());
        publisher.publish(AuditEvent.builder(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                .tenantId("t2").principalId("u2").occurredAt(NOW).build());
        endpoint = new AuditEventsEndpoint(new JdbcAuditEventRepository(jdbcTemplate, mapper, "chaos_audit_event"));
    }

    @Test
    void shouldQueryEventsAcrossOrWithinTenant() {
        assertThat(endpoint.query(null, null, null, null, null, null, 1, 20).total()).isEqualTo(2);
        assertThat(endpoint.query("t2", null, "auth.login.", "failure", null, null, 1, 20).total()).isEqualTo(1);
    }
}
