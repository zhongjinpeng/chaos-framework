package com.chaos.audit.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventQuery;
import com.chaos.audit.AuditOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * MySQL 上的审计查询：JSON 列、LIKE 转义（'!'）、按时间分批删除。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcAuditMySqlIT {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("chaos_it");

    @Test
    void queryAndRetentionShouldWorkOnMySql() {
        DataSource dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("db/mysql/chaos-audit-schema.sql")).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        JdbcAuditEventPublisher publisher = new JdbcAuditEventPublisher(jdbcTemplate, new ObjectMapper());
        JdbcAuditEventRepository repository = new JdbcAuditEventRepository(jdbcTemplate, new ObjectMapper(),
                "chaos_audit_event");
        Instant now = Instant.parse("2026-12-05T08:00:00Z");
        publisher.publish(event(AuditAction.AUTH_LOGIN_SUCCESS, now.minus(Duration.ofDays(1))));
        publisher.publish(event("auth_loginXfake", now));
        publisher.publish(event(AuditAction.AUTH_LOGIN_FAILURE, now.minus(Duration.ofDays(400))));

        var logins = repository.find(new AuditEventQuery("t1", "u1", AuditAction.AUTH_LOGIN_PREFIX, null, null, null,
                null));
        assertThat(logins.total()).isEqualTo(2);
        assertThat(logins.records().getFirst().event().attributes()).containsEntry("deviceId", "ios-1");
        assertThat(repository.find(new AuditEventQuery("t1", null, "auth_login", null, null, null, null)).total())
                .isEqualTo(1);

        assertThat(repository.deleteBefore(now.minus(Duration.ofDays(180)), 100)).isEqualTo(1);
    }

    private static AuditEvent event(String action, Instant at) {
        return AuditEvent.builder(action, AuditOutcome.SUCCESS).principalId("u1").tenantId("t1").occurredAt(at)
                .attributes(Map.of("deviceId", "ios-1")).build();
    }
}
